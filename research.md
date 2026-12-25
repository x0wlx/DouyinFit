# DouyinFit 技术调研报告 (research.md)

## 1. 背景与问题定义
抖音（`com.ss.android.ugc.aweme`）在全面屏手机（如 19.5:9、20:9、21:9）上播放常规 16:9 或 9:16 视频时，默认采用 **Center-Crop（Cover）** 策略：将渲染视图（`SurfaceView` 或 `TextureView`）等比放大至填满容器高度或宽度，导致视频左右或上下边缘被裁剪。

本模块目标：**只做完整显示不裁剪、左右对齐（fit-width）**，免费开源，无界面无 Activity，不硬编码任何抖音混淆类名，做到版本无关的通用入口。

## 2. 渲染机制与路线 A（LayoutParams 幂等内接收缩）
相比直接 Hook 底层 Native 播放器缩放模式（高度依赖混淆类与 SO 符号），**路线 A** 选择在 Android View 层进行几何约束：
- 当 `SurfaceView` / `TextureView` 的布局宽高比等于视频真实展示宽高比时，宿主 Native 层的 Cover 缩放算法计算出的缩放因子为 `1.0`，从而自然实现 **零裁剪（Zero-Crop）**。
- 对 `TextureView`，宿主可能额外施加 `setTransform(Matrix)` 居中裁剪矩阵，因此需要同步将变换矩阵归零（`Matrix.reset()`）。

## 3. 尺寸源三级探测（S1 / S2 / S3）
为避免硬编码混淆类名，采用三级尺寸源探测与运行时降级：
1. **S1（宿主超宽 Cover LayoutParams 几何自反推）**：抖音在 Cover 模式下常将渲染 View 的 `LayoutParams` 设为超出父容器尺寸的等比宽高（例如父容器 1080×2400，View 被设为 1350×2400）。当检测到 View 尺寸超过父容器且比例合理时，直接反推出视频原始宽高比，零反射、零混淆依赖。
2. **S2（未混淆 `onVideoSizeChanged` 方法族 + 字段类型拓扑绑定）**：Hook Android 框架或常见播放器回调中未混淆的 `onVideoSizeChanged(int, int)` / `onVideoSizeChanged(MediaPlayer, int, int)` / `onVideoSizeChanged(Object, int, int, int, int)` 等方法族，并通过字段类型拓扑（如包含 `SurfaceView`/`TextureView` 或 `Surface` 字段的宿主对象）将尺寸绑定到对应渲染 View。
3. **S3（播放器控制器结构兜底）**：当 S1/S2 均未命中时，通过 `StructureMatcher` 扫描已挂载渲染 View 关联的父容器或控制器对象，匹配具备视频宽高 getter 或成对 int 尺寸字段的结构体作为兜底尺寸源。

## 4. 布局执行两级策略（L1 / L2）
- **L1（常规层）**：Hook `View.setLayoutParams`（仅针对 `SurfaceView` / `TextureView` 实例）+ 父容器 `OnLayoutChangeListener` 监听 + `TextureView.setTransform` 矩阵归零。计算目标内收尺寸后幂等写回 `LayoutParams` 并居中对齐。
- **L2（末端兜底层）**：当宿主在自定义 `View.layout(l, t, r, b)` 中绕过 `LayoutParams` 直接强改坐标时，由 `RuntimeWatchdog` 检测到连续 2 次未收敛后动态激活 L2，仅对当前命中的**动态叶子子类** Hook `layout(int, int, int, int)` 进行末端坐标修正，严禁全局 Hook `View.layout`。

## 5. libxposed API 102 关键能力
- `compileOnly("io.github.libxposed:api:102.0.0")`
- `META-INF/xposed/module.prop` 声明 `minApiVersion=102`, `targetApiVersion=102`, `staticScope=true`, `exceptionMode=protective`。
- **非主进程立即 `detach()`**：仅在主进程 `com.ss.android.ugc.aweme` 生效，推送/小程序/WebView 等子进程直接调用 `detach()` 释放资源。
- **`deoptimize()` 防 ART 内联**：对关键 Hook 目标方法调用 `deoptimize()`，防止 ART 编译器内联导致 Hook 失效。

## 6. 风险与未验证假设
- 本工程在无真机环境中构建，所有抖音运行时行为均基于 Android View 体系与常见短视频播放器架构推导，需在真机上通过 `debug.douyinfit.log=1` 实测验证。
