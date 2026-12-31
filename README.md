# 抖音不裁剪（完整显示）

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

免费开源的抖音不裁剪 LSPosed 模块，基于 **libxposed API 102**。修复抖音视频与图文/多图画面放大、边缘被切、字幕显示不全：左右贴齐等比缩放、上下留黑边，完整显示防裁切。无界面即装即用、免配置，自动纠错防失效，适配最新版抖音，旧的不裁剪模块失效后可用这个替代。

## 功能

- **视频完整显示**：渲染 View 按视频宽高比内接收缩，左右贴齐、上下留黑边，画面不裁切；横屏全屏自动切换为 fit-height，保住底部字幕；v1.2.0 接入公开 `TTVideoEngine` 尺寸信号与 `TextureView` 矩阵兜底，并修复视图复用导致的久用失效问题。
- **多图/图文帖与实况图完整显示**：支持标准 `ImageView`、`PhotoView` 及 Fresco/Lighten（`SmartImageView` / `SimpleDraweeView`），修复实况图（Live Photo）误拦与预布局闪烁，左右贴齐完整显示。
- **无界面**：没有任何 UI 与 Activity，安装后在 LSPosed 中启用、勾选抖音作用域，强停抖音后直接生效；想停用在 LSPosed 里关掉即可。
- **只动本地显示**：只调整本机渲染布局，不碰账号、会员、支付与任何自动化。

## 自动纠错与性能

- **不硬编码混淆类名**：通过通用入口（渲染 View 布局、图片 `setScaleType` 等）与特征匹配定位 Hook 点，抖音更新后自动重新探测。
- **自愈看门狗**：连续未命中或布局未收敛时自动切换备选路径；版本指纹缓存，升级后自动重探测。
- **场景门控**：直播、评论区、搜索双列、拍摄页、头像等场景硬排除，避免误伤。
- **多进程/插件化免疫**：v1.2.0 新增主宿主 `Application` 幂等安装锁与按运行期 `Class<?>` 懒注册，兼容抖音 Mira 多 `ClassLoader` 与插件化加载。
- **性能**：探测只在启动与切换视频时进行，播放热路径零开销；日志默认关闭。

## 兼容性（诚实标注）

- 视频与多图完整显示已在**抖音 41.4.0** 真机验证（Android 14）。
- 已用抖音官网 **41.7.0** 安装包对照 Hook 特征（含 `TTVideoEngine`、Fresco/Lighten、`LivePhoto` 与 Mira 多 `Application`），41.7.0 真机效果待更多验证。
- 需要支持 libxposed **API 102** 的框架（如新版 LSPosed）。其他抖音版本与机型未逐一测试，不保证可用。

## 安装

1. 从 [Releases](https://github.com/x0wlx/DouyinFit/releases) 下载 `DouyinFit-v1.2.0.apk` 并安装。
2. 在 LSPosed 中启用「抖音不裁剪（完整显示）」，作用域勾选抖音（`com.ss.android.ugc.aweme`）。
3. 强行停止并重新打开抖音。

> 注意：正式版使用固定签名。装过此前测试版的，签名不同，需先卸载旧版再安装，并重新勾选作用域。

调试日志（默认关闭）：

```bash
adb shell setprop debug.douyinfit.log 1
adb logcat -s DouyinFit
# 关闭：adb shell setprop debug.douyinfit.log 0
```

## 构建

```bash
gradle test assembleRelease
```

## 协议

本项目基于 **GPL-3.0** 协议开源，协议全文见 [LICENSE](LICENSE)。

源码：https://github.com/x0wlx/DouyinFit
