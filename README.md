# HyperIosNavBar

适用于 **HyperOS 4（Android 17）** 的轻量级 LSPosed 模块（`libxposed` API 101–102，推荐作用域 `system` + `com.android.systemui`），将系统手势指示条（小白条）改造为类似 iOS 的交互、配色与沉浸体验：

- **小白条跟随 App 窗口（含并行切换转移）**：上滑返回桌面、进入多任务悬停、缩放、回弹以及**刚滑出旧 App 就立刻点开新 App 的并行启动（`isParallel=true`）**过程中，小白条紧贴当前 App 卡片同步缩放与位移，不再固定钉死在屏幕底边，也不会粘留在已退出的旧 App 上。
- **启动瞬间准确配色 + 消除“白 → 黑 → 白”与“黑 → 白 → 黑”闪变（v1.8.0）**：在 `com.android.systemui` 侧以按“包名 + 日/夜间模式”独立缓存的真实硬件采样结果为最高优先级，单次启动仅执行一次预着色并彻底移除 `LIGHT_STATUS_BARS` 盲猜，既避免深色桌面开浅色 App 的“白底白条”，也根治白色小白条 App 启动时被 `LIGHT_NAVIGATION_BARS` 瞬间刷黑又弹白的问题；同时将手势模式变色动画从 400ms 缩短至 100ms，并拦截过渡期 `MODE_OPAQUE`/`MODE_SEMI_TRANSPARENT` 触发的无动画刷白。
- **桌面隐藏且无闪烁**：回到桌面后隐藏小白条；上滑离开 App 中途（未完全落地前）小白条仍贴在卡片上保持可见，完全回到桌面时原子切回隐藏，移除原生 266ms 淡入残留。
- **方案 B + C 融合：零压字 `32px` 微缩同色安全区 + 原生 View 树动态真透明 + iOS 低底距悬浮小白条（v1.12.0，零第三方 App 注入）**：
  - **方案 B：竖屏 `32px` 微缩安全区（比原生 `65px` 薄一半，0% 压字）+ 横屏/白名单 `0px` 真透明**：在 `system_server` 的 `InsetsPolicy` 层将竖屏默认 `TYPE_NAVIGATION_BARS` 从原生臃肿的 `65px`（`20dp`）缩窄至 **`32px`（`9.8dp`）** 并完整保留原生 `FORCE_CONSUMING` 标志：未适配应用底栏安全区高度砍半且物理隔离绝不压字，本来已适配 Edge-to-Edge 的应用继续保持真透明到底且底部留白更紧凑；横屏全局与内置白名单（Chrome 全页、NGA 所有二级页）直接剥离至 `0px` 真透明（NGA 首页 `MainActivity` 自动保持 `32px` 微缩安全区防压字）；输入法弹出、分屏/小窗或三键导航时自动退避。
  - **方案 C：唤醒小米原生 View 树动态分流（`sf_sampling_mode: -1`）**：对官方未收录或 `enable=false` 的第三方应用下发 `sf_sampling_mode=-1`，由框架自动分析当前页面底部视图：存在底部 Tab 菜单栏（`bottomTabMenuView`）时保留 `32px` 微缩安全区并同色填充；底部无 Tab 栏且为大面积 WebView/网页（`largeWebViewAtBottom`）时自动触发 `setNavigationBarForceImmersive()` 单页面动态吃掉安全区变 **`0px` 真透明**；其余页面自动回退 `SurfaceFlinger` 实时采样 `32px` 上方 `2px` 填色。
  - **iOS 比例 + `4dp` 低底距小白条（SystemUI 实时热调）**：接管 `NavigationHandle` 与 `QuickswitchOrientedNavHandle`，默认竖屏长 `134dp`、横屏长 `178dp`、粗细 `4.0dp`、底距 `4.0dp`（小白条顶边仅 `8dp`/`26px`，刚好嵌在 `32px` 微缩安全区内并留出 `6px` 顶边缓冲），支持 `Settings.Global`（`hyper_ios_navbar_handle_style`）免重启实时微调或 `stock` 无损还原。
  - **SystemUI 横竖屏去背景黑底 / 半透明遮罩（v1.10.0）**：手势模式下对 `NavigationBarView` 的 `BarTransitions$BarBackgroundDrawable.draw(Canvas)` 执行 `clipRect(0,0,0,0)` 无副作用裁剪，彻底消除小窗悬浮、全屏上滑临时呼出小白条及横屏旋转下 SystemUI 自绘的黑底与半透明遮罩。
- **轻量、安全、支持热重载**：默认仅作用于 `system_server` 与 `com.android.systemui`，无需勾选桌面（`com.miui.home`）；声明 `autoHotReload=true`，后续更新模块无需重启手机（适合临时 Root 环境）。

## 已实测环境

- 机型：Xiaomi 15（`dada`）
- 系统：HyperOS 4（`OS4.0.5.0.XOCCNXM`，Android 17 / API 37）
- 框架：KernelSU + Zygisk + LSPosed `2.2.2`（`libxposed` API 102）

> 其他 HyperOS / Android 15–17 机型若存在同名 `WindowManager` / `SystemUI` 内部方法也可兼容，反射失败的 Hook 会按单点降级处理，不会引起系统崩溃。

## 工作原理（v1.12.0，8 个系统框架 Hook + 8 个系统界面 Hook + 2 个按需应用侧 Hook）

### 1. 系统框架侧（`system_server`，默认必选，8 个 Hook）

1. `DisplayPolicy.shouldAttachNavBarToAppDuringTransition`  
   覆盖系统内置 Overlay 关闭的 `config_attachNavBarToAppDuringTransition` 开关，使手势导航栏窗口在过渡动画期间附着到应用窗口。
2. `Transition.handleLegacyRecentsStartBehavior`  
   - 在桌面/最近任务启动 App（包括 `TRANSIT_FLAG_IS_RECENTS`、普通 `flags=0x0` 的 `TransitionStub.isHomeLaunchApp()` 过渡，以及旧 App 退出未结束时立刻打开新 App 的并行启动 `isParallel=true`）就绪时，立即将 `NavigationBar0` 直接附着（或从旧退出任务转移）到目标打开任务 `openingWC`，置 `alpha=1.0f` 并暂停过渡期亮度采样。
   - 取消 `v1.6.0` 在 `PreStartupAnimation.start`（`ACTION_DOWN`）时提前把小白条亮在桌面底部的逻辑，避免放大过程中穿帮停在桌面底边。
3. `DisplayPolicyStubImpl.getExtraNavigationBarAppearance`  
   直接通过 `SurfaceControl.Transaction.setAlpha` 控制 `NavigationBar0` `WindowToken` 的透明度：仅在未附着于动画卡片且当前为桌面时设为 `0.0f`，避免 SystemUI 提前隐藏或 200ms Folme 淡入。
4. `Transition.legacyRestoreNavigationBarFromApp`  
   过渡结束时跳过原生 266ms 淡入 Leash，按是否存在可见标准应用任务 / 是否返回桌面原子设置 `alpha`（`0.0f` / `1.0f`）并直接 Reparent 还原，同时通过 `mAttachedOwner` 防止旧退出过渡（如并发切换时的旧任务）误拆新启动任务的小白条归属。
5. `MiuiNBIController.getSystemNBIRules(String)`  
   - **官方 `enable=true` 已适配应用原样放行**：直接读取 `MiuiNBIController.mNBIRules` 中对应 `MiuiNBIRule.mEnableNavigationBarImmersive`，官方显式启用的包名（含特调 Activity 规则与官方 `disableVersionCode`）原样返回，不做篡改。
   - **官方未收录或 `enable=false` 的第三方应用启用 View 树动态分流 + SF 取色（方案 C）**：对不在官方表中或被官方云控表设为 `enable=false` 的第三方应用（`uid % 100000 >= 10000 && !FLAG_SYSTEM`，兼容双开分身 `u999`）统一兜底下发 `enable=true` 及通配符规则 `{"*":{"mode":-1,"sf_sampling_mode":-1,"dialogMode":1,"popupMode":1,"appNavColorDisabled":1}}`：有 `bottomTabMenuView` 时提取底栏背景色同色填充微缩安全区（零压字）；底部无 Tab 栏且为 `largeWebViewAtBottom` 时自动调用 `setNavigationBarForceImmersive()` 动态变 `0px` 真透明；其余页面自动回退 `SurfaceFlinger` 实时采样微缩安全区上方 `2px` 填色。
6. `MiuiNBIController.isEnableNavigationBarImmersive(String)`  
   同步返回官方未收录及官方 `enable=false` 第三方应用的 NBI 启用状态，与 `getSystemNBIRules` 保持一致且互不重入污染。
7. `InsetsPolicy.adjustInsetsForWindow` & `InsetsPolicy.getInsetsForWindowMetrics`（v1.9.0–v1.12.0，2 个 Hook）  
   - 仅在默认屏幕手势模式下，对处于全屏（非分屏/小窗）、非输入法弹出状态（同时校验 `ImeContainer.isVisible()` 与 `InsetsState` 内 `IME` 源可见性）的目标应用窗口：
     - **竖屏默认 `32px` 微缩安全区（方案 B，`port=32px`）**：将 `TYPE_NAVIGATION_BARS` 贴底收缩为 `32px`（保留系统原生 `INSETS_FLAG_FORCE_CONSUMING` 标志），未适配应用自动留出极窄的 `32px` 同色安全区容纳 `26px` 高的低底距小白条，100% 防压字；已适配 Edge-to-Edge 应用依然真透明到底并获得紧凑的 `32px` 底部留白。
     - **横屏全局与精准白名单 `0px`/`1px` 真透明（`land=0px` + Chrome 全页 + NGA 二级页）**：对横屏窗口及命中 `0px`/`1px` 白名单的窗口剥离底栏占位并置上 `SUPPRESS_SCRIM`、清除 `FORCE_CONSUMING`；NGA 首页 `MainActivity` 通过 `compact:` 规则自动跟随竖屏 `32px` 微缩安全区。
     - **排除与回退**：命中 `!pkg` 或 `!pkg/Activity` 的窗口返回 `-1`，原封不动保留系统原生 `65px` 安全区。
   - 通过后台 `HandlerThread` 监听 `Settings.Global` 键 `hyper_ios_navbar_transparent_rules`，支持免重编、免重启实时热更新。

### 2. 系统界面侧（`com.android.systemui`，默认必选，8 个 Hook）

1. `NavigationBarTransitions.getTintAnimationDuration`  
   将旗舰机手势模式下的小白条黑白变色动画时长从 `400ms` 缩短为 `100ms`，保留三键导航原时长。
2. `NavigationBarTransitions.onTransition`  
   手势模式下拦截过渡/输入法切换期间短暂的 `MODE_OPAQUE (4)` / `MODE_SEMI_TRANSPARENT (1)` 触发的 `RegionSamplingHelper.stop()` 与 `setIconsDark(false, false, false)` 硬重置刷白，且在 `system_server` 暂停亮度采样期间阻止提前重启采样，消除“放大后黑 → 白 → 黑”。
3. `NavigationBarControllerImpl$1.setNavigationBarLumaSamplingEnabled`（含 `CommandQueue` 回退）  
   实时跟踪 `system_server` 下发的亮度采样暂停/恢复状态，并附带 `2500ms` 安全超时兜底。
4. `NavigationBar$9.onRegionDarknessChanged`  
   过渡暂停期间丢弃滞后到达的暗色壁纸采样回调；稳定停留应用内时按包名缓存真实硬件采样得到的黑白结果。
5. `NavigationBar.onSystemBarAttributesChanged`  
   打开非桌面 App 时，以按“包名 + 日/夜间模式”独立缓存的真实硬件采样结果作为最高优先级，单次启动加锁仅执行一次 0ms 预着色（仅在无缓存且日间模式下才参考 `APPEARANCE_LIGHT_NAVIGATION_BARS`，移除 `APPEARANCE_LIGHT_STATUS_BARS` 盲猜，并跳过已是目标色的重复调用），同时消除浅色 App“白底白条”与深色/白条 App“白 → 黑 → 白”闪变。
6. `BarTransitions$BarBackgroundDrawable.draw(Canvas)`（v1.10.0，独立反射隔离）  
   当 `Drawable.getCallback()` 为 `NavigationBarView` 根背景、处于手势导航模式（`mNavBarMode == 2`）且未强制显示三键按钮（`!EdgeBackGestureHandler.mIsButtonForcedVisible`）时，在横屏与竖屏下统一执行 `canvas.clipRect(0, 0, 0, 0)` 后放行 `proceed()`：既隐藏 SystemUI 在 `MODE_OPAQUE` / `MODE_SEMI_TRANSPARENT` 下绘制的黑底与半透明黑遮罩，又让 `BarBackgroundDrawable` 正常推进内部动画状态，且不影响状态栏或导航栏子 View；同时联动 `NavigationBarTransitions.onTransition` 在稳态 `MODE_OPAQUE` / `MODE_SEMI_TRANSPARENT`（如小窗悬浮或临时上滑呼出小白条）下保持 `RegionSamplingHelper` 持续采样。
7. `NavigationHandle.updateHandleWidth` & `QuickswitchOrientedNavHandle.setDeltaRotation`（v1.11.0，2 个 Hook，独立反射隔离）  
   - 接管手势指示条长度（`mHandleWidth` / `mWidth`）、圆角半径与半高（`mRadius = height / 2`）及底边间距（`mBottom`），并在首次触达 `NavigationBarView` 时即时扫描刷新存量 Handle 实例（热重载即刻生效，零 `onDraw` 逐帧开销）。
   - 默认参数 `width=134dp, landWidth=178dp, height=4.0dp, bottom=4.0dp`（顶边高度仅 `8dp`，避开未适配 App 底部 Tab 文字），按需自动扩容固定像素 `LayoutParams.width` 防止 Folme 按压放大（`1.08x`）裁切，并支持通过 `Settings.Global` 键 `hyper_ios_navbar_handle_style` 实时调参或 `stock` 无损还原（含热重载前同步还原原值防跨代污染）。

### 3. 按需应用侧（仅对你在 LSPosed 中手动多勾的个别 `targetSdk >= 35` 应用生效，2 个 Hook）

默认无需勾选任何第三方应用；仅针对少数因 `targetSdk >= 35` 触发强制 Edge-to-Edge 仍留黑边的应用（例如 NGA），在 LSPosed 中手动多勾选该应用并重启该应用后生效：

1. `PhoneWindow.isEdgeToEdgeEnforced` → 返回 `false`  
   避免窗口初始化时置上 `mEdgeToEdgeEnforced=true` 与 `mDecorFitsSystemWindows=false`（否则 `DecorViewImmersiveImpl` 与 `isNavBarHidden()` 会直接跳过原生 NBI 且禁止绘制底栏颜色）。
2. `DecorViewImmersiveImpl.onAttachedToWindow`  
   二次确保 `mEdgeToEdgeEnforced=false`，并兜底触发 `MiuiNBIManagerStub.init`、启用 `mIsNBIEnable` 与补齐通配符 `"*"` 硬件取色规则。

> 绝不注入桌面（`com.miui.home`）、银行、支付或游戏进程；未勾选的第三方应用保持零进程注入。

## 安装与使用

1. 从 [Releases](../../releases) 下载对应版本的 `HyperIosNavBar-v*.apk` 并安装。
2. 在 **LSPosed Manager** 中启用 `HyperIosNavBar`，确认作用域已勾选 **系统框架（`system`）** 和 **系统界面（`com.android.systemui`）**（均为默认推荐项）；如遇到极少数 `targetSdk >= 35` 仍留底部黑边的 App（如 NGA），可在作用域里**单独多勾选该 App**，其余应用保持不勾选即可。
3. 首次启用后执行一次 **软重启**（例如 KernelSU `ksud soft-reboot`）使 `system_server` 与 `com.android.systemui` 加载模块；若之前已加载 `system_server`、仅新增勾选 `com.android.systemui`，只需重启 `com.android.systemui` 进程（无需重启手机，不掉临时 Root）；之后升级新版 APK 借助 `autoHotReload=true` 可在双端直接热重载生效。

## 自定义透明规则与小白条几何样式（可选，免重编实时生效）

后台 `ContentObserver` 实时监听以下两个 `Settings.Global` 键，直接执行 `adb shell settings` 即可立即生效（无需重编 APK 或重启）：

### 1. 底部微缩安全区与透明规则（`hyper_ios_navbar_transparent_rules`）

默认内置方案 B + C 融合规则（竖屏全局 `32px` 微缩安全区、横屏全局 `0px` 真透明、Chrome 全页与 NGA 二级页竖屏 `0px` 真透明、NGA 首页 `MainActivity` 跟随竖屏 `32px` 微缩安全区）：

```bash
# 实时微调竖屏微缩安全区像素高度（默认 32px；26px 为 4dp 底距小白条顶边，建议范围 28px~40px）
adb shell settings put global hyper_ios_navbar_transparent_rules "+30px"

# 将其他无贴底压字但自带黑下巴的应用追加进竖屏 0px 真透明白名单（或 1px:包名 启用 1px 兼容透明）
adb shell settings put global hyper_ios_navbar_transparent_rules "+com.twitter.android,org.mozilla.firefox"

# 让指定应用完全不受微缩影响，恢复小米系统原生 65px 安全区高度
adb shell settings put global hyper_ios_navbar_transparent_rules "+!com.example.stock65app"

# 仅关闭竖屏全局 32px 微缩（切回 v1.10.0“竖屏原生 65px + Chrome/NGA 二级页 0px + 横屏全局 0px”）
adb shell settings put global hyper_ios_navbar_transparent_rules "whitelist"

# 激进开启横竖屏全部应用 0px 零安全区（v1.11.0 方案 A）
adb shell settings put global hyper_ios_navbar_transparent_rules "all,0px"

# 完全关闭所有 Insets 修改
adb shell settings put global hyper_ios_navbar_transparent_rules "none"

# 恢复默认方案 B + C 融合规则（port=32px,land=0px + Chrome/NGA 二级页 0px）
adb shell settings delete global hyper_ios_navbar_transparent_rules
```

### 2. 小白条长度 / 粗细 / 底距实时调节（`hyper_ios_navbar_handle_style`）

默认内置 `width=134,landWidth=178,height=4.0,bottom=4.0`（单位 `dp`；`width=0` 可保留小米原生屏幕比例 `0.32`/`0.21`）：

```bash
# 微调底距与长度（未指定的项自动继承 iOS 默认值，支持简写 w / lw / h / b）
adb shell settings put global hyper_ios_navbar_handle_style "w=138,lw=180,h=4.0,b=3.5"

# 保留小米原生横竖屏宽度比例，仅下沉底距至 4dp
adb shell settings put global hyper_ios_navbar_handle_style "w=0,lw=0,h=4.0,b=4.0"

# 一键无损恢复小米系统原生小白条尺寸与底距
adb shell settings put global hyper_ios_navbar_handle_style "stock"

# 恢复模块默认 iOS 比例 + 4dp 低底距
adb shell settings delete global hyper_ios_navbar_handle_style
```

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

### v1.12.0（`versionCode 13`）
- **方案 B + 方案 C 融合：零压字 `32px` 微缩同色安全区 + 原生 View 树动态真透明（`system_server` `8/8` + `com.android.systemui` `8/8`）**：
  - **方案 B（`32px` 微缩安全区 + 完整保留 `FORCE_CONSUMING` 标志）**：竖屏默认将 `TYPE_NAVIGATION_BARS` 从原生 `65px` 缩窄一半至 `32px`（在 `keepPx >= 2` 时保留原生 `InsetsSource` flags 不清除 `FORCE_CONSUMING`，确保未适配应用 `DecorView` 留出 `32px` 同色底距绝不压字，已适配 Edge-to-Edge 应用保持真透明且底部更紧凑），同时保持横屏全局、Chrome 全页与 NGA 二级页 `0px` 真透明（NGA 首页 `MainActivity` 走 `compact:` 自动跟随 `32px` 微缩安全区）；支持 `port=<N>px` / `+<N>px` 实时微调高度。
  - **方案 C（唤醒 HyperOS 4 原生 View 树动态分流 `sf_sampling_mode: -1`）**：将兜底 NBI 通配符规则从 `sf_sampling_mode=1` 升级为 `sf_sampling_mode=-1`，使系统在存在底部 Tab 菜单栏时同色填充 `32px` 微缩安全区，在无底栏且底部为大面积 WebView 时自动触发 `setNavigationBarForceImmersive()` 动态变 `0px` 真透明，其余页面自动回退 `SurfaceFlinger` 实时采样 `32px` 上方 `2px` 填色。

### v1.11.0（`versionCode 12`）
- **方案 A：横竖屏全局底部真透明 + iOS 比例低底距悬浮小白条（`system_server` `8/8` + `com.android.systemui` `8/8`，零第三方 App 注入）**：
  - **全局竖屏/横屏 `0px`/`1px` 透明模式**：`TransparentRuleSet` 默认升级为 `all,0px`（竖屏与横屏默认剥离 `65px` `TYPE_NAVIGATION_BARS` 占位），新增 `resolveTargetInsetPx` 与 `InsetsPolicy.stripNavBarInsets` 贴边 `1px` 兼容收缩（`1px` 全局或 `1px:pkg` / `1px:pkg/Activity` 定点）、`whitelist` 保守预设（一键回退 `v1.10.0` 名单制）及 `!pkg` / `!pkg/Activity` 黑名单自动回退 `65px` `SurfaceFlinger` 硬件取色；完整保留输入法弹出、分屏/小窗与三键导航自动退避。
  - **SystemUI 小白条 iOS 比例与低底距定制**：新增 `HandleStyleConfig` 与独立隔离的 `NavigationHandle.updateHandleWidth`、`QuickswitchOrientedNavHandle.setDeltaRotation` Hook（配合首次 `NavigationBarView` 存量扫描实现热重载即刻生效且零 `onDraw` 开销），默认设为 `width=134dp, landWidth=178dp, height=4.0dp, bottom=4.0dp` 以避开未适配应用底部 Tab 文字，并支持通过 `Settings.Global` 键 `hyper_ios_navbar_handle_style` 免重启实时调参或 `stock` 无损还原。

### v1.10.0（`versionCode 11`）
- **横屏与竖屏全场景去黑底（双端协同：`system_server` `8/8` + `com.android.systemui` `6/6`）**：
  - **SystemUI 横竖屏去背景黑底 / 半透明遮罩**：新增独立隔离的 `BarTransitions$BarBackgroundDrawable.draw(Canvas)` Hook，在手势模式（且 `!mIsButtonForcedVisible`）下对横屏与竖屏 `NavigationBarView` 统一通过 `clipRect(0, 0, 0, 0)` 隐藏背景绘制，并联动 `NavigationBarTransitions.onTransition` 在稳态 `MODE_OPAQUE` / `MODE_SEMI_TRANSPARENT`（如悬浮小窗、横屏全屏上滑临时呼出小白条）下保持 `RegionSamplingHelper` 持续采样。
  - **横屏默认剥离 `65px` 底部占位黑边**：扩展 `TransparentRuleSet` 与 `InsetsPolicy` Hook，通过 `WindowContainer.getConfiguration()`（兼容 Fixed Rotation 第 0 帧）在横屏非输入法、非分屏/小窗态下默认清零 `TYPE_NAVIGATION_BARS` 占位，同时支持 `!pkg` / `!pkg/Activity` 排除以及 `landscape` / `!landscape` 热更新开关；竖屏保持 `v1.9.0` 名单制防压字策略。
  - **官方云控 `enable=false` 第三方应用兜底 SF 取色**：在 `MiuiNBIController` 中通过直接读取 `mNBIRules` 内 `MiuiNBIRule.mEnableNavigationBarImmersive` 精准区分官方 `enable=true` 与 `enable=false`，保持官方 `enable=true` 特调规则原样放行的同时，为官方表显式 `enable=false` 的第三方应用兜底开启 `65px` 安全区 + `SurfaceFlinger` 硬件取色，消除竖屏 `65px` 纯黑底。

### v1.9.0（`versionCode 10`）
- **新增「精准原生透明模式」（方案 A，纯 `system_server`，零第三方 App 注入）**：
  - 新增 `TransparentRuleSet` 规则引擎（支持包名匹配、`pkg/Activity` 精确匹配、`!pkg` / `!pkg/Activity` 排除规则及 `Settings.Global` 热更新）。
  - 在 `system_server` 侧新增 `InsetsPolicy.adjustInsetsForWindow` 与 `InsetsPolicy.getInsetsForWindowMetrics` 双入口 Hook（`system_server` 总计 `8/8` Hook），默认内置 **Chrome（`com.android.chrome`）** 及 **NGA 所有二级页面（`gov.pianzong.androidnga` 并排除首页 `com.donews.nga.activitys.MainActivity`）**。
  - 自动在输入法弹出（`ImeContainer` / `IME` Inset 可见）、分屏/小窗（`inMultiWindowMode`）及三键导航模式下退避，完整保留键盘底栏抬高与手势兼容性；其余所有应用继续遵循 `v1.8.0` 的“官方适配优先 + 未适配安全区上方取色”策略。

### v1.8.0（`versionCode 9`）
- **根治白色小白条 App 启动“白 → 瞬间变黑 → 又瞬间变白”**：
  - 调整 `NavigationBar.onSystemBarAttributesChanged` 预着色优先级，将按“包名 + 日/夜间模式”独立缓存的真实硬件采样结果置于最高优先级，杜绝窗口遗留的 `APPEARANCE_LIGHT_NAVIGATION_BARS` 覆写已确认的白色小白条。
  - 彻底移除 `APPEARANCE_LIGHT_STATUS_BARS` 状态栏颜色盲猜，改为单次应用启动仅执行一次预着色决策并加双向锁，跳过当前已是目标色的重复调用。
- **NBI 策略回归「官方适配优先 + 未适配安全区上方取色」**：
  - `MiuiNBIController.getSystemNBIRules` 对小米官方云控规则表已配置的包名直接原样放行（不再清空官方 `versionCode` 或强行追加 `"*"`），仅对官方未适配的第三方应用启用保留 `65px` 安全区 + `SurfaceFlinger` 安全区上方 `2px` 硬件取色（App 自身已适配沉浸的页面继续由原生 `isNavBarHidden()` 自动放行）。
- **去重同一次启动过渡的重复附着**：新增 `mAttachedTarget` 检查，避免同一 `syncId` 在短时间内重复执行 `immediateTx.apply()` 与重复下发采样暂停 IPC。

### v1.7.0（`versionCode 8`）
- **双端协同修复三大问题（`system_server` + `com.android.systemui`）**：
  - **修复并行启动（`isParallel=true`）放大完才出条**：在 `handleNonRecentsHomeLaunch` 中接入 `TransitionStub.isHomeLaunchApp()` 与 `TRANSIT_CHANGE` 检测，不再因旧退出任务仍持有 `mNavigationBarAttachedToApp` 而跳过，直接将 `NavigationBar0` 转移附着到新打开的 App 任务，并强化 `legacyRestoreNavigationBarFromApp` 的 `mAttachedOwner` 与可见任务判断。
  - **修复放大过程中穿帮停在桌面底部**：移除 `v1.6.0` 在 `PreStartupAnimation.start`（`ACTION_DOWN`）时于桌面底部提前显现的逻辑，恢复直接附着至打开中的 App `Task`。
  - **修复停桌面后首次开浅色 App“白底白条”与“黑 → 白 → 黑”闪变**：新增 `com.android.systemui` 作用域的 5 个 Hook，实现 `400ms -> 100ms` 变色提速、拦截手势模式 `MODE_OPAQUE`/`MODE_SEMI_TRANSPARENT` 无动画硬刷白、过渡暂停期亮度采样拦截，以及基于 `LIGHT_NAVIGATION_BARS` + 按包名硬件采样缓存的 0ms 启动预着色。
  - 完善多进程 `onHotReloading`/`onHotReloaded` 类加载器保存，支持 `system_server` 与 `com.android.systemui` 双端无重启热重载。

### v1.6.0（`versionCode 7`）
- 尝试通过延迟附着并在 `BarFollowAnimationImpl.updateBarState` 捕获中途上滑中断时即时提升附着来绕开 `windowCrop` 裁剪（实验性迭代，已由 `v1.7.0` 双端方案替代）。

### v1.5.0（`versionCode 6`）
- 新增 `PreStartupAnimation` 生命周期 Hook 以尝试提前在桌面展开阶段显现小白条（实验性迭代，已整合重构至 `v1.7.0`）。

### v1.4.0（`versionCode 5`）
- **优化 1（规则注入增强，纯 `system_server`）**：对小米云控表中已启用的第三方应用清空官方 `versionCode` 版本阈值，并在完整保留官方单 Activity 规则的前提下，自动为缺少 `"*"` 的规则表补入 `"*"` 硬件取色兜底。
- **优化 2（按需解锁 `targetSdk >= 35` 黑边）**：放开 `staticScope=false`，新增仅对用户手动勾选的第三方应用生效的 2 个轻量 Hook（`PhoneWindow.isEdgeToEdgeEnforced -> false` 与 `DecorViewImmersiveImpl.onAttachedToWindow` 兜底初始化），可在不注入银行/游戏进程的前提下让 NGA 等 `targetSdk >= 35` 应用也启用系统原生 `SurfaceFlinger` 硬件取色且绝不压字。

### v1.3.0（`versionCode 4`）
- **路线 1A（零压字 + 原生硬件取色沉浸）**：移除 v1.2.0 的 `InsetsPolicy` 清零 Hook，完整恢复 `65px` 底部安全区，彻底消除小白条遮挡底栏文字的问题。
- 新增 `MiuiNBIController.getSystemNBIRules` 与 `isEnableNavigationBarImmersive` Hook：对未配置的第三方应用自动下发 `enable=true` 与通配符 `*` 规则（`sf_sampling_mode=1`、`dialogMode=1`、`popupMode=1`、`appNavColorDisabled=1`），在纯 `system_server` 作用域下唤醒 HyperOS 4 原生 `SurfaceFlinger` 实时底边取色。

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
