# HyperIosNavBar

适用于 **HyperOS 4（Android 17）** 的轻量级 LSPosed 模块（`libxposed` API 101–102，仅作用域 `system` / 系统框架），将系统手势指示条（小白条）改造为类似 iOS 的交互与沉浸体验：

- **小白条跟随 App 窗口**：上滑返回桌面、进入多任务悬停、缩放和回弹过程中，小白条紧贴 App 卡片底部同步缩放与位移，不再固定钉死在屏幕底边。
- **启动瞬间即附着与显示**：从桌面打开 App 的第 0 帧即把小白条挂到目标 App 窗口并恢复可见，消除“打开 App 后延迟约 0.2s 才淡入”以及“刚点开立刻上滑时小白条不跟随”的问题。
- **桌面隐藏且无闪烁**：回到桌面后隐藏小白条；上滑离开 App 中途（未完全落地前）小白条仍贴在卡片上保持可见，完全回到桌面时原子切回隐藏，移除原生 266ms 淡入残留。
- **不识别 App 的全局默认沉浸（v1.2.0）**：在 `system_server` 的 `InsetsPolicy` 层统一对所有普通应用窗口清零手势导航栏占位，不依赖包名白名单或视图树启发式规则，所有 App（含半透明侧滑、旧版应用、`targetSdk >= 35` 应用、WebView、弹窗）默认全屏延伸至小白条下方。
- **轻量、安全、支持热重载**：仅 Hook `system_server`，无需勾选桌面（`com.miui.home`）或 SystemUI；声明 `autoHotReload=true`，后续更新模块无需重启手机（适合临时 Root 环境）。

## 已实测环境

- 机型：Xiaomi 15（`dada`）
- 系统：HyperOS 4（`OS4.0.5.0.XOCCNXM`，Android 17 / API 37）
- 框架：KernelSU + Zygisk + LSPosed `2.2.2`（`libxposed` API 102）

> 其他 HyperOS / Android 15–17 机型若存在同名 `WindowManager` 内部方法也可兼容，反射失败的 Hook 会按单点降级处理，不会引起系统崩溃。

## 工作原理（v1.2.0，6 个 Hook）

模块在 `system_server` 内通过反射安装以下 6 个 Hook（[MainHook.java](src/com/bo/hyperiosnavbar/MainHook.java)）：

1. `DisplayPolicy.shouldAttachNavBarToAppDuringTransition`  
   覆盖系统内置 Overlay 关闭的 `config_attachNavBarToAppDuringTransition` 开关，使手势导航栏窗口在过渡动画期间附着到应用窗口。
2. `Transition.handleLegacyRecentsStartBehavior`  
   在从桌面/最近任务启动 App（`TRANSIT_OPEN` / `TRANSIT_TO_FRONT`）的过渡开始第 0 帧，即把 `NavigationBar0` 挂接到目标任务并设 `alpha=1.0f`，消除快速打断上滑脱手与启动延迟淡入。
3. `DisplayPolicyStubImpl.getExtraNavigationBarAppearance`  
   直接通过 `SurfaceControl.Transaction.setAlpha` 控制 `NavigationBar0` `WindowToken` 的透明度：仅在未附着于动画卡片且当前为桌面时设为 `0.0f`，避免 SystemUI 提前隐藏或 200ms Folme 淡入。
4. `Transition.legacyRestoreNavigationBarFromApp`  
   过渡结束时跳过原生 266ms 淡入 Leash，按是否返回桌面/最近任务原子设置 `alpha`（`0.0f` / `1.0f`）并直接 Reparent 还原，同时防止旧过渡误拆新过渡的小白条归属。
5. `InsetsPolicy.adjustInsetsForWindow(WindowState, InsetsState, boolean)`  
   主屏全面屏手势模式下，对所有普通应用窗口及子窗口（`type 1..1999`，排除桌面/最近任务、输入法窗口及 `>=2000` 系统窗口）克隆 `InsetsState` / `InsetsSource` 并清零 `TYPE_NAVIGATION_BARS` 的 `frame`、`visibleFrame`、Android 17 新增 `mAttachedInsets` 与 `boundingRects`，设置 `FLAG_SUPPRESS_SCRIM`、清除 `FLAG_FORCE_CONSUMING`。
6. `InsetsPolicy.getInsetsForWindowMetrics(WindowToken, InsetsState)`  
   同步处理应用通过 `WindowMetrics` 查询导航栏 Insets 的路径，保持布局测量与窗口 Insets 一致。

原始 `InsetsStateController` 与 `InsetsSource.mVisible` 不做原地修改，因此全屏视频/游戏主动隐藏小白条、输入法底部高度、桌面 Dock、手势热区、小白条自动反色以及切回三键导航均不受影响。

## 安装与使用

1. 从 [Releases](../../releases) 下载对应版本的 `HyperIosNavBar-v*.apk` 并安装。
2. 在 **LSPosed Manager** 中启用 `HyperIosNavBar`，确认作用域已勾选 **系统框架（`system`）**（模块已配置 `staticScope=true`，会自动锁定）。
3. 首次启用后执行一次 **软重启**（例如 KernelSU `ksud soft-reboot`）或重启系统使 `system_server` 加载模块；之后升级新版 APK 借助 `autoHotReload=true` 可直接热重载生效。
4. 升级至 v1.2.0 后，已经在后台常驻的 App 划掉重开一次即可按新的全局沉浸 Insets 重新布局。

## 本地编译（Windows PowerShell）

环境要求：
- JDK 11+（推荐 JDK 17+，已配置 `JAVA_HOME` 或 `javac` 在 `PATH` 中）
- Android SDK（含 `build-tools` 与 `platforms/android-35` 或更高版本，已配置 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 或位于默认 `%LOCALAPPDATA%\Android\Sdk`）

项目采用纯 `javac` + `d8` + `aapt2` + `zipalign` + `apksigner` 零 Gradle 轻量化构建脚本，自带 compile-only 的 `libxposed` API 102 Stub：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

产物输出在 `build\HyperIosNavBar.apk`（首次运行会自动在本地 `keystore\hyperiosnavbar.jks` 生成签名密钥，该目录已被 `.gitignore` 忽略；也可通过环境变量 `HYPER_KEYSTORE` / `HYPER_STORE_PASS` / `HYPER_KEY_PASS` / `HYPER_KEY_ALIAS` 指定自定义密钥）。

## 版本记录

### v1.2.0（`versionCode 3`）
- **通用无识别沉浸**：移除按包名/视图树生效的 `MiuiNBIController` 与 `CompatChange` Hook，改为 `InsetsPolicy` 层双入口统一清零 `TYPE_NAVIGATION_BARS`（含 Android 17 `mAttachedInsets`），所有应用默认全屏沉浸，不再出现黑条/遮罩。
- 完整保留输入法、桌面/最近任务、系统窗口以及传统三键导航兼容。

### v1.1.0（`versionCode 2`）
- **修复上滑中途小白条提前消失**：改为通过 `WindowToken` `SurfaceControl.setAlpha` 控制桌面隐藏，并在 `mNavigationBarAttachedToApp == true` 期间保持 `alpha=1.0f`。
- **修复启动 App 后 0.2s 延迟淡入**：启动过渡第 0 帧即恢复 `alpha=1.0f` 并挂接至目标窗口，返回桌面时原子置 `0.0f`。
- 增加 `CompatChange.isEnabled` Hook（尝试关闭第三方应用强制 Edge-to-Edge `309578419` 以配合小米 NBI）。

### v1.0.0（`versionCode 1`）
- 首个可用版本（`5/5` Hook）：
  - 强制开启过渡动画小白条附着（`DisplayPolicy.shouldAttachNavBarToAppDuringTransition`）。
  - 启动过渡第 0 帧预附着小白条，解决桌面进入 App 立刻上滑打断时小白条不跟随。
  - 基于 `DisplayPolicyStubImpl.getExtraNavigationBarAppearance` 实现桌面隐藏小白条。
  - 直接还原 Reparent（`Transition.legacyRestoreNavigationBarFromApp`）移除返回桌面 266ms 淡入残留。
  - Hook `MiuiNBIController` 尝试开启第三方应用默认 NBI 沉浸。

## License

[MIT](LICENSE)
