# DouyinFit 架构设计文档 (design.md)

## 1. 总体架构
模块采用无界面（Headless）设计，入口为 `io.github.x0wlx.douyinfit.DouyinFitModule`，分为三大层次：
1. **核心层 (`io.github.x0wlx.douyinfit`)**
   - `DouyinFitModule`：libxposed API 102 入口，进程过滤（非主进程 `detach()`）、冷启动初始化、协调 Hooks 与 Healing。
   - `FitMath`：纯数学几何计算引擎（无 Android 强依赖，支持纯 JVM 单元测试）。
   - `SceneGate`：五维场景门控，精准隔离非主 Feed 场景。
   - `ViewStateStore`：基于 `WeakHashMap<View, ViewState>` 的视图状态隔离存储，防止 ViewPager 复用串台与内存泄漏。
   - `FitLogger`：默认静默日志，仅当系统属性 `debug.douyinfit.log=1` 时输出。
2. **自愈层 (`io.github.x0wlx.douyinfit.healing`)**
   - `StructureMatcher`：基于方法名族与字段类型拓扑的无混淆类名匹配器。
   - `RuntimeWatchdog`：运行时看门狗，监控尺寸命中率与布局收敛状态（连续 3 次命中 0 切换尺寸源；连续 2 次未收敛激活 L2）。
   - `FingerprintCache`：基于 `context.getCodeCacheDir()` 的宿主版本指纹缓存，宿主升级（`versionCode` / `lastUpdateTime` 变化）自动失效并重探测。
3. **Hook 执行层 (`io.github.x0wlx.douyinfit.hooks`)**
   - `SizeSourceHook`：实现 S1 / S2 / S3 三级尺寸源采集与 `deoptimize()`。
   - `LayoutExecutionHook`：实现 L1（`setLayoutParams` + 父容器监听 + `TextureView` 矩阵归零）与 L2（动态叶子子类 `layout` 末端修正）。

## 2. 几何计算规范 (`FitMath`)
设容器尺寸为 `(containerW, containerH)`，视频原始尺寸为 `(videoW, videoH)`，旋转角度 `rotationDegrees`（0/90/180/270），像素宽高比 `sar`（Sample Aspect Ratio，默认 `1.0f`）：
1. **旋转与 SAR 校正**：
   - 先应用 SAR：`effectiveW = videoW * sar`, `effectiveH = videoH`。
   - 若 `rotationDegrees % 180 != 0`，交换宽高：`displayW = effectiveH`, `displayH = effectiveW`。
   - 视频展示宽高比 `videoAspect = displayW / displayH`，容器宽高比 `containerAspect = containerW / containerH`。
2. **1.5% 微差吸附**：
   - 若 `|videoAspect - containerAspect| / containerAspect <= 0.015`，直接吸附为容器满屏尺寸 `(containerW, containerH)`，避免出现极细黑边。
3. **竖屏与横屏策略**：
   - **竖屏视频（`videoAspect <= 1.0f`）**：优先 **左右贴齐（fit-width）**，即 `targetW = containerW`，`targetH = round(containerW / videoAspect)`；若 `targetH > containerH`，则按高度内收（`targetH = containerH`, `targetW = round(containerH * videoAspect)`）确保零裁剪，上下留黑边。
   - **横屏视频（`videoAspect > 1.0f`）**：
     - 在竖屏容器中（`containerW < containerH`）：左右贴齐（fit-width），`targetW = containerW`，`targetH = round(containerW / videoAspect)`，上下留黑边完整显示。
     - 在横屏全屏容器中（`containerW >= containerH`）：采用 **fit-height 保字幕** 策略，优先贴齐高度（`targetH = containerH`, `targetW = round(containerH * videoAspect)`），若超出容器宽度再按宽度内收（`targetW = containerW`, `targetH = round(containerW / videoAspect)`），保证全屏横屏观看时底部字幕不被裁切。
4. **幂等性保证**：
   - 当当前 View 尺寸与目标尺寸偏差在 `<= 2px` 内时判定已收敛，不重复触发 `setLayoutParams`，杜绝死循环与抖动。

## 3. 五维场景门控 (`SceneGate`)
仅对主视频播放渲染 View 生效，通过五个维度联合拦截非目标场景：
1. **尺寸与占比维度**：排除极小缩略图、评论动图、贴纸（例如宽高 `< 240px` 或占屏幕面积比例过低）。
2. **容器宽度维度（搜索双列/瀑布流隔离）**：若父容器宽度显著小于屏幕宽度（如 `< 0.72 * screenWidth`），判定为双列/多列卡片，直接放行不干预。
3. **视图层级与类名关键词维度（直播/拍摄页/评论隔离）**：沿父链向上检查有限深度（最多 10 层）的类名/资源名，命中直播（`live`）、拍摄/相机（`camera`/`record`/`shoot`）、评论（`comment`）、双列（`stagger`/`grid`）等特征时直接隔离。
4. **生命周期与可见性维度**：未附着窗口（`!isAttachedToWindow`）或不可见（`visibility != VISIBLE`）的视图不处理。
5. **Activity 上下文维度**：若宿主 Context 对应明显的拍摄/直播/编辑页，直接跳过。

## 4. 自愈与性能约束
- **性能红线**：
  - 严禁 Hook `onDraw`、`Choreographer.doFrame`、`View.layout`（全局）。
  - 结构探测仅在冷启动或新渲染视图首次挂载时触发，结果写入 `FingerprintCache`。
  - 默认关闭日志，零字符串拼接开销。
- **看门狗状态机 (`RuntimeWatchdog`)**：
  - 维护当前活跃尺寸源（`S1 -> S2 -> S3`）。
  - 连续 3 次观测到有效渲染 View 但尺寸命中为 0（`consecutiveZeroHits >= 3`），自动降级切换到下一尺寸源。
  - 连续 2 次应用 L1 后实际布局仍未收敛（`consecutiveNonConvergence >= 2`），自动激活 L2 动态叶子子类 `layout` 修正。

## v1.1 设计补充：多图 / 图文帖完整显示 (`ImageFitHook` + `ImageGate`)

### 目标
在全屏 Feed 图文帖/多图轮播场景下，将 `CENTER_CROP` 改为 `FIT_CENTER`，保证图片左右贴齐、完整显示、不裁切；其余 `ScaleType`（如 `FIT_CENTER`、`FIT_XY`）保持不动。

### 关键特征依据（抖音官网包 41.7.0 dex 轻量探针）
- `onVideoSizeChanged`: 64
- `CENTER_CROP`: 65 / `FIT_CENTER`: 57 / `centerCrop`: 3
- `setScaleType`: 54 / `ScaleType`: 407
- `ViewPager`: 1214 / `SimpleDraweeView`: 74 / `Fresco`: 597 / `PhotoView`: 48
- `album`: 4211 / `carousel`: 285 / `image_album`: 51 / `multi_image`: 51

### Hook 与热路径设计
1. **主入口**：`ImageView.setScaleType(ImageView.ScaleType)`。`SimpleDraweeView`、`PhotoView` 均为 `ImageView` 子类，无需硬编码混淆类名即可覆盖。
2. **热路径零开销**：入口首行判断 `arg0 != ImageView.ScaleType.CENTER_CROP` 直接放行。
3. **预布局处理**：`setScaleType` 常在首次 layout 前触发（`width/height == 0`），此时通过 `LayoutParams`（如 `MATCH_PARENT`）和父容器尺寸推断；若仍未知则返回 `DEFER`，挂载 `OnLayoutChangeListener` 与 `OnAttachStateChangeListener` 在尺寸就绪后复查纠偏。
4. **辅助复查**：`setImageDrawable` / `setImageBitmap` 仅在 `WeakHashMap` 已跟踪且当前 `scaleType == CENTER_CROP` 时复查，避免无关图片开销。
5. **防重入 / 防抖**：每视图状态维护 `applying` 重入锁与 `originalScaleType`，通过 `WeakHashMap` 自动释放已销毁视图引用。

### 门控策略 (`ImageGate`)
- 硬排除：上下文或祖先命中 `blocked` 关键词（直播、评论、拍摄/编辑、瀑布流/双列）、头像关键词、绝对尺寸 `< 240px`、宽 `< 0.72` 屏宽。
- 放行：宽 `>= 0.85` 屏宽且高占比 `>= 0.25`、面积占比 `>= 0.20`；或宽在 `[0.72, 0.85)` 且祖先命中轮播特征（`ViewPager` / `RecyclerView` / `album` / `carousel` 等）。
- 延迟复查：尺寸尚未确定时返回 `DEFER`，不提前否决。
- 日志：默认关闭，沿用 `FitLogger` (`debug.douyinfit.log=1`)。

### 验证声明
- 视频防裁切（v1）：真机基本可用。
- 多图 / 图文帖完整显示（v1.1）：尚未真机验证。
