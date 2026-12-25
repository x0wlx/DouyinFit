# DouyinFit 实施计划 (plan.md)

## 1. 工程结构
```text
/home/antigravity/douyinfit/
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
├── research.md
├── design.md
├── plan.md
├── README.md
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── resources/META-INF/xposed/
        │   │   ├── module.prop
        │   │   ├── java_init.list
        │   │   └── scope.list
        │   └── java/io/github/x0wlx/douyinfit/
        │       ├── DouyinFitModule.java
        │       ├── FitMath.java
        │       ├── SceneGate.java
        │       ├── ViewStateStore.java
        │       ├── FitLogger.java
        │       ├── healing/
        │       │   ├── FingerprintCache.java
        │       │   ├── RuntimeWatchdog.java
        │       │   └── StructureMatcher.java
        │       └── hooks/
        │           ├── LayoutExecutionHook.java
        │           └── SizeSourceHook.java
        └── test/java/io/github/x0wlx/douyinfit/
            ├── FitMathTest.java
            └── HealingTest.java
```

## 2. 验证清单
1. **单元测试**：
   - `FitMathTest`：覆盖竖屏 fit-width、横屏竖持 fit-width、横屏全屏 fit-height 保字幕、1.5% 微差吸附、90°/270° 旋转、非 1.0 SAR、幂等收敛判断、S1 超宽反推计算。
   - `HealingTest`：覆盖 `RuntimeWatchdog` 连续 3 次零命中切换尺寸源、连续 2 次未收敛激活 L2、成功命中重置计数；`FingerprintCache` 版本指纹读写与升级自动失效；`StructureMatcher` 方法与字段拓扑匹配。
2. **构建与产物校验**：
   - 执行 `gradle test assembleRelease`。
   - 校验 APK 包名为 `io.github.x0wlx.douyinfit`。
   - 校验 APK 无任何 Activity 声明。
   - 校验 APK 内 `META-INF/xposed/module.prop`、`java_init.list`、`scope.list` 符合 libxposed API 102 规范。
   - 输出 APK 路径、文件大小及 SHA-256 校验和。
