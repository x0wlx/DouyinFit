package io.github.x0wlx.douyinfit;

import android.content.Context;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DiagLog {
    public static final boolean DIAG_BUILD_ENABLED = false;

    private static final class Holder {
        static volatile Core core = new Core(DiagLog::mirror);
    }

    private DiagLog() {}

    public static boolean isEnabled() {
        return FitLogger.isEnabled();
    }

    public static void setEnabledForTest(boolean enabled) {
        FitLogger.setEnabledForTest(enabled);
    }

    public static void init(Context context, String versionName, long hostVersionCode, String processName) {
        init(context, hostVersionCode, processName, () -> versionName);
    }

    static void init(Context context, long hostVersionCode, String processName, Supplier<String> versionName) {
        if (context == null || !isEnabled()) return;
        Core writer = Holder.core;
        writer.start(() -> {
            DisplayMetrics screen = context.getResources().getDisplayMetrics();
            File directory = directory(() -> context.getExternalFilesDir(null), context::getCacheDir);
            if (directory == null) throw new IOException();
            writer.open(directory, versionName.get(), hostVersionCode, Build.VERSION.SDK_INT,
                    screen.widthPixels, screen.heightPixels, processName);
        });
    }

    static void initLogcatOnly() {
        if (isEnabled()) Holder.core.start(() -> {});
    }

    static File directory(Supplier<File> external, Supplier<File> cache) {
        File base;
        try {
            base = external.get();
        } catch (RuntimeException ignored) {
            base = null;
        }
        if (base == null) base = cache.get();
        return base == null ? null : new File(base, "douyinfit");
    }

    private static void mirror(char level, String line) {
        switch (level) {
            case 'D' -> Log.d(FitLogger.TAG, line);
            case 'W' -> Log.w(FitLogger.TAG, line);
            case 'E' -> Log.e(FitLogger.TAG, line);
            default -> Log.i(FitLogger.TAG, line);
        }
    }

    public static void event(String category, String fields) {
        log('-', category, fields);
    }

    public static void milestone(String category, String detail) {
        log('I', category, detail);
    }

    static void log(char level, String category, String fields) {
        if (isEnabled()) Holder.core.offer(level, category, fields);
    }

    public static void eventThrottled(String category, String key, String signature, long windowMs, String fields) {
        eventThrottled(category, category, key, signature, windowMs, fields);
    }

    public static void eventThrottled(String category, String group, String key, String signature,
                                      long windowMs, String fields) {
        if (!isEnabled()) return;
        Core writer = Holder.core;
        if (writer.throttle.allow(group, key, signature, windowMs, System.nanoTime() / 1_000_000L)) {
            writer.offer('-', category, fields);
        }
    }

    public static String viewId(Object view) {
        return "v@" + Integer.toHexString(System.identityHashCode(view));
    }

    public static String shortClass(Class<?> type) {
        if (type == null) return "unknown";
        String name = type.getName();
        return sanitizeToken(name.substring(name.lastIndexOf('.') + 1));
    }

    public static String sanitizeToken(String value) {
        if (value == null) return "";
        StringBuilder safe = new StringBuilder(32);
        int digits = 0;
        for (int index = 0; index < value.length(); index++) {
            char next = value.charAt(index);
            if (next >= '0' && next <= '9') {
                if (++digits <= 6) safe.append(next);
                if (digits == 7) safe.replace(safe.length() - 6, safe.length(), "#");
            } else if ((next >= 'A' && next <= 'Z') || (next >= 'a' && next <= 'z')
                    || "_.$:-".indexOf(next) >= 0) {
                digits = 0;
                safe.append(next);
            }
            if (safe.length() >= 32 && (digits == 0 || digits >= 7)) break;
        }
        return safe.substring(0, Math.min(safe.length(), 32));
    }

    static final class Throttle {
        private final AtomicReferenceArray<Stamp> slots = new AtomicReferenceArray<>(1024);

        boolean allow(String category, String key, String signature, long windowMs, long nowMs) {
            if (windowMs <= 0 || category == null || key == null || signature == null
                    || category.length() > 32 || key.length() > 128 || signature.length() > 512) return true;
            int hash = 31 * category.hashCode() + key.hashCode();
            int offset = 0;
            while (true) {
                int index = (hash + offset) & (slots.length() - 1);
                Stamp last = slots.get(index);
                if (last != null) {
                    if (last.category.equals(category) && last.key.equals(key)) {
                        if (last.signature.equals(signature) && nowMs - last.timeMs < windowMs) return false;
                    } else if (offset < 3) {
                        offset++;
                        continue;
                    }
                }
                if (slots.compareAndSet(index, last, new Stamp(category, key, signature, nowMs))) return true;
            }
        }

        private static final class Stamp {
            final String category;
            final String key;
            final String signature;
            final long timeMs;

            Stamp(String category, String key, String signature, long timeMs) {
                this.category = category;
                this.key = key;
                this.signature = signature;
                this.timeMs = timeMs;
            }
        }
    }

    interface Mirror {
        void log(char level, String line);
    }

    interface Startup {
        void open() throws IOException;
    }

    static Core replaceForTest(Core replacement) {
        Core previous = Holder.core;
        Holder.core = replacement;
        return previous;
    }

    static final class Core implements Closeable {
        private static final int BATCH_SIZE = 64;
        private static final Pattern CATEGORY = Pattern.compile("[A-Za-z][A-Za-z0-9_.:-]{0,31}");
        private static final Pattern LONG_DIGITS = Pattern.compile("[0-9]{7,}");
        private static final String SCALE = "-?[0-9]{1,4}(?:\\.[0-9]{1,3})?";
        private static final Pattern FIELD = Pattern.compile("(?:^| )(" +
                "(?:(?:view|parent|owner|oldP|newP|p)=)?v@[0-9a-f]{1,8}" +
                "|(?:w|h|width|height|count|generation|gen|fails|ageMs|depth|rotation)=-?[0-9]{1,6}" +
                "|(?:size|target|container|screen|spec|lp|inLp|cont|prev|actual|view|parent|eff)=-?[0-9]{1,6}x-?[0-9]{1,6}" +
                "|(?:class|cls|leaf|owner|method|error)=[A-Za-z_$][A-Za-z0-9_$#-]{0,31}" +
                "|detail=[A-Za-z0-9_$#.-]{1,32}" +
                "|scale=" + SCALE + "/" + SCALE +
                "|kind=(?:std|fresco)" +
                "|dec=(?:ALLOW|DENY|DEFER)" +
                "|src=(?:S1|S1_TX|S2|S2_GLOBAL|S3|NONE)" +
                "|declared=(?:MATCH|MISMATCH|ABSENT)" +
                "|(?:source|state|status|reason|decision|scale|result|hook)=[A-Za-z_][A-Za-z0-9_]{0,31}" +
                "|(?:attached|visible|pending|active|ok|changed|snapped|hadOverride|hostReq|carousel)=(?:true|false)" +
                ")(?= |$)");
        private static final Pattern STATUS = Pattern.compile("ready|installed|started|ok|failed|disabled", Pattern.CASE_INSENSITIVE);

        private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(1024);
        private final AtomicLong droppedCount = new AtomicLong();
        private final ArrayList<String> batch = new ArrayList<>(BATCH_SIZE);
        private final Throttle throttle = new Throttle();
        private final Mirror mirror;
        private boolean started;
        private LogFile file;

        Core(Mirror mirror) {
            this.mirror = mirror;
        }

        synchronized Thread start(Startup startup) {
            if (started) return null;
            try {
                Thread thread = new Thread(() -> run(startup), "DouyinFit-diag");
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY);
                thread.start();
                started = true;
                return thread;
            } catch (RuntimeException ignored) {
                return null;
            }
        }

        void open(File directory, String versionName, long hostVersionCode, int sdk, int width, int height,
                  String processName) throws IOException {
            file = new LogFile(directory);
            String path = file.current.getAbsolutePath();
            file.write(System.currentTimeMillis() + " SESSION versionName=" + sanitizeToken(versionName)
                    + " hostVersionCode=" + hostVersionCode + " sdk=" + sdk + " screen=" + width + "x" + height
                    + " process=" + sanitizeToken(processName) + " path=" + path);
            file.flush();
            emit('I', "Diagnostic log: " + path);
        }

        void offer(char level, String category, String fields) {
            if (category == null || category.length() > 32 || category.indexOf('\t') >= 0) return;
            if (fields == null || fields.length() > 512) fields = "";
            if (!queue.offer(level + Long.toString(System.currentTimeMillis()) + " " + category + "\t" + fields)) {
                droppedCount.incrementAndGet();
            }
        }

        private static String format(String record) {
            int start = record.indexOf(' ') + 1;
            int separator = record.indexOf('\t');
            String category = record.substring(start, separator);
            if (!CATEGORY.matcher(category).matches()) return null;
            StringBuilder line = new StringBuilder(record.length());
            line.append(record, 1, start);
            if (record.charAt(0) != '-') line.append(record.charAt(0)).append(' ');
            line.append(sanitizeToken(category));
            String fields = record.substring(separator + 1);
            if (STATUS.matcher(fields).matches()) return line.append(' ').append(fields).toString();
            Matcher matcher = FIELD.matcher(fields);
            while (matcher.find()) {
                String field = matcher.group(1);
                line.append(' ').append(field.indexOf('@') >= 0 ? field : LONG_DIGITS.matcher(field).replaceAll("#"));
            }
            return line.toString();
        }

        private void run(Startup startup) {
            try {
                startup.open();
            } catch (IOException | RuntimeException ignored) {
                fileUnavailable();
            }
            try {
                while (!Thread.currentThread().isInterrupted()) writeBatch(queue.take());
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                closeQuietly();
            }
        }

        void flushForTest() {
            String first;
            while ((first = queue.poll()) != null) writeBatch(first);
        }

        private void writeBatch(String first) {
            batch.add(first);
            queue.drainTo(batch, BATCH_SIZE - 1);
            for (String record : batch) {
                String line = format(record);
                if (line == null) continue;
                char level = record.charAt(0);
                if (level != '-') emit(level, line);
                write(line);
            }
            batch.clear();
            long dropped = droppedCount.getAndSet(0);
            if (dropped > 0) write(System.currentTimeMillis() + " DROPPED count=" + dropped);
            if (file != null) {
                try {
                    file.flush();
                } catch (IOException | RuntimeException ignored) {
                    fileUnavailable();
                }
            }
        }

        private void emit(char level, String line) {
            try {
                mirror.log(level, line);
            } catch (RuntimeException ignored) {
            }
        }

        private void write(String line) {
            if (file == null) return;
            try {
                file.write(line);
            } catch (IOException | RuntimeException ignored) {
                fileUnavailable();
            }
        }

        private void fileUnavailable() {
            closeQuietly();
            emit('I', "Diagnostic file unavailable");
        }

        private void closeQuietly() {
            try {
                close();
            } catch (IOException | RuntimeException ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            LogFile previous = file;
            file = null;
            if (previous != null) previous.close();
        }
    }

    private static final class LogFile implements Closeable {
        private static final long LIMIT = 2L * 1024 * 1024;
        private final File current;
        private final File previous;
        private BufferedOutputStream stream;
        private long size;

        LogFile(File directory) throws IOException {
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException();
            current = new File(directory, "diag.log");
            previous = new File(directory, "diag.prev.log");
            size = current.length();
        }

        void write(String line) throws IOException {
            byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (bytes.length > LIMIT) return;
            if (size + bytes.length > LIMIT) {
                close();
                Files.move(current.toPath(), previous.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                size = 0;
            }
            if (stream == null) stream = new BufferedOutputStream(new FileOutputStream(current, true));
            stream.write(bytes);
            size += bytes.length;
        }

        void flush() throws IOException {
            if (stream != null) stream.flush();
        }

        @Override
        public void close() throws IOException {
            if (stream != null) stream.close();
            stream = null;
        }
    }
}
