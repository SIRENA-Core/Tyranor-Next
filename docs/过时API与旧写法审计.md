# Tyranor Next 过时 API 与旧写法审计

> **迁移提示（2026-12-19）**：本审计生成于 krkrwgpu3 原生单库迁移前；`org/libsdl3/app/**` 与 `org/tvp/krkrwgpu3/KRKRActivity.java` 等条目对应的源码已从当前工作树删除，仅保留为历史审计记录。当前 native host 入口为 `org.tvp.nativehost.NativeEngineActivity` 与 `org.tvp.krkrwgpu3.RendererArgs`。


2026-12-18 · 初审 `cce149cb` · 复核基线 `d47d3e38` · 仅记录现状和迁移建议，未改变运行行为。

## 结论与处理顺序

过时用法集中在 Android 平台接口和引擎适配代码。引擎 Java 主源码的独立编译产生 **289 条弃用警告，涉及 50 个文件、262 个不同源码行**。其中 SDL 三套适配占 177 条（61.2%）。同一行可以引用多个过时常量，一个接口还可能有多个实现和转发点。警告数量不能直接代表缺陷数量或修复优先级。

**建议优先处理两件事**。先恢复新版 Node 上的 Web 回归检查，再核实 API 26/27 选择 krkrwgpu3 时能否安全停止启动。Tyrano 存档编码和 System35 标题回写分别涉及持久化数据和游戏身份，宜独立验证。暂不按警告数量批量替换 SDL 代码。

## 风险与验收条件

下表按潜在后果和恢复难度分级。高风险涉及数据丢失、错误覆盖、无法启动或意外退出。中风险影响局部功能、资源占用或验证可靠性。低风险仅限已确认逻辑等价的改动。没有线上发生率数据，等级不表示故障频率。

| 范围 | 当前行为与证据 | 迁移风险 | 建议验收条件 |
| --- | --- | --- | --- |
| Tyrano 存档 | 合成样本可通过旧桥往返。超限写入没有成功回执，替换失败后的直接覆盖存在截断窗口 | **高**。直接换编码可能报错、静默改字或超过 8 MiB | 旧档内容逐项一致，失败后原档仍可读，旧版可以回退。单独验证 MV/MZ 的 `.bin` |
| krkrwgpu3 启动 | **高，静态可达**。App 支持 API 26，原生单库运行最低 API 29，窗口字段在加载库前写入 | **高**。只保护字段仍可能加载失败，自动改内核又可能切换存档目录 | 在 26/27/28 明确回退 Kirikiroid2，不修改原有存档；29+ 验证 wgpu/SoftwareOutput 与回退 |
| System35 标题 | **中**。已验证哈希碰撞；跨进程旧值和并发覆盖仍需设备验证 | **高**。错误关联可把另一游戏的标题写入游戏库，或覆盖用户改名 | 同哈希双目录、路径复用、并发改名及引擎重识别后，不错误导入；重复回库不重复改名 |
| 返回、窗口和遮罩 | 各宿主分开处理按键、原生请求及系统回调。现有差异可由源码确认 | **高**。一次操作被计为两次可能退出游戏，边距变化可能遮住确认按钮 | 一次返回只消费一次，手势取消不退出；测试加载、编辑、弹窗、视频、后台恢复和关闭动画 |
| WebView 与输入 | 两项文件跨来源开关显式关闭，旧按键字段仍有消费者 | **高**。放开访问范围、主框架识别错误或按键无法释放 | 禁止访问的资源仍被拒绝，外链与本地资源按原策略处理；按下、抬起、失焦后无残留 |
| SDL 音频、手柄与 IJK | 有旧轨道引用检查和显式释放。并发关闭与路由切换仍有交错窗口 | **高**。可能后台误播放、手柄断连后卡住或重复释放原生资源 | 真实外设切换时同步暂停、退出和重连；无后台误恢复、重复回调或资源长期增长 |
| 应用锁、外置宿主和任务判断 | 现有低版本分支承担凭据、最低版本校验和任务识别 | **高**。错误合并分支可能拒绝有效凭据、放过不兼容宿主或重复启动 | 仅 PIN、仅生物识别、无凭据分别验证；外置版本低于、等于门槛及已有任务分别测试 |
| 自定义背景图 | **中**。API 34+ 旧通知不再触发此回收入口，实际内存影响未测 | **中**。将所有回收都绑定到立即重载可能增加内存峰值 | 横竖屏大图在退后台、解码中换图和恢复时无闪烁、旧图回填或循环解码，记录前后内存峰值 |
| 绘制、图片、无障碍和局部 API | 软件画布、解码器和低版本无障碍分支各有明确用途 | **中**。可能出现封面命中偏移、裁剪方向错误、焦点或范围值丢失 | 逐项比对导出与触摸坐标、方向元数据、低版设备和大字体读屏结果 |
| 本地 Web 测试工具 | **中，已复现**。Node 26 在测试清理阶段中断，见第 4 节 | **低**。仅替换测试宿主的三个递归清理调用，不改游戏脚本 | 在新旧 Node 上运行相同测试集，保留空目录与非空目录的语义测试 |
| 恒定版本判断、KTX 建议 | 部分版本判断恒定，KTX 提示未证明存在缺陷 | **低，限等价简化**。若改变权限、混合内容策略或写盘时机，应重新评级 | 每次只移除冗余子条件，检查有效分支和副作用。上游移植代码另评估维护成本 |

**建议分批验收**。先保存未改动版本的行为及测试结果，再按测试工具、低版本启动、持久化、宿主、局部清理分别提交。出现旧档无法读取、手改名被覆盖、错误进入另一个存档目录或单次返回退出等情况时，暂停该批迁移。对已经写入新格式的数据，仅回退程序可能无法恢复，切换前应单独保留旧副本并验证读回。

快速定位可看[引擎 Java 逐项清单](#附录-a-引擎-java-逐项清单)和[旧版本判断清单](#附录-b-旧版本判断清单)。正文中 App 路径相对 `app/src/main/java/com/tyranor/next/`，引擎路径相对 `engine/src/main/java/`，脚本路径相对 `engine/src/main/assets/`。行号均为快照，后续可搜索方法名。

## 范围与证据

- 项目配置见 [版本目录](../gradle/libs.versions.toml)、[App 构建](../app/build.gradle.kts) 和 [Engine 构建](../engine/build.gradle)。两模块 minSdk 26，App targetSdk 36，编译平台 android-37.2，Kotlin 2.3.20。平台是否标记弃用、替代接口从哪一版可用、当前最低版本能否直接调用，是三个独立问题。
- **编译器证据**。JDK 17.0.20 对 `engine/src/main/java` 下 314 个 Java 文件连同生成的图形目录类执行独立 `javac -proc:none -Xlint:deprecation -Xmaxwarns 3000`。使用 37.2 的 android.jar、已有 Debug R.jar 和 Kotlin 类、本地缓存依赖，优先使用 AppCompat 1.7.0、Activity 1.13.0、Core 1.18.0。复核时重新独立编译成功，按文件、行号、声明及出现次数逐条对比，结果与初审及附录 A 一致。手动类路径未通过 Gradle 重新解析，AndroidX 告警可能随实际依赖图变化。
- **源码与签名证据**。撤回 LiveMaker 合并后，App 主目录的 Kotlin 文件从 521 个减至 517 个，Engine 仍为 82 个。正文位置已按复核基线更新。检索抑制注解、旧重载、常量和版本分支，用已有 Debug 字节码辅助定位，按当前源码及 SDK `android.jar`、`data/api-versions.xml`、缓存 AndroidX 的实际声明核对。旧产物可能有行号偏移，常量内联、重写声明、反射与编译器生成的方法也会影响匹配。Kotlin 未重编，不给出全量警告总数。
- **历史 lint**。2026-12-17 的两份 `build/reports/lint-results-debug.txt` 仅提供线索。复核时用同批 XML 报告逐项比对附录 B 的 75 条记录及对应源码。初审时 Wrapper 无法写用户缓存锁，改用独立缓存和本机 Gradle 9.9.3 后，文件锁服务创建套接字被拒绝。没有取得新的 lint 或 Gradle 弃用报告。
- **其他范围**。人工核对项目注入脚本和部分设备测试。对构建脚本、Python、C/C++、Rust 只做典型旧写法检索。第三方压缩脚本、补丁历史、预编译库内部和外置 APK 未逐项审计。未运行真机、游戏兼容性验收或完整测试套件。

## 1. App 与 Kotlin

### 1.1 System35 标题回写

[读取方 Xs35TitleFeedback.kt](../app/src/main/java/com/tyranor/next/core/game/scan/Xs35TitleFeedback.kt#L24) 第 24–29 行的注释将 `MODE_MULTI_PROCESS` 描述为强制重载。该标志自 API 23 起弃用，平台不保证可靠刷新，也没有提供并发修改合并机制。[Android Context 说明](https://developer.android.com/reference/android/content/Context#MODE_MULTI_PROCESS)

1. [Xs35Activity.java](../engine/src/main/java/com/core/xsys35/Xs35Activity.java#L483) 第 483–488 行在引擎子进程以私有模式打开同一个首选项文件，仅在目标键尚不存在时才用 `apply()` 写标题。复用已有的键可能不会触发写入。
2. [MainLibraryViewModel.kt](../app/src/main/java/com/tyranor/next/ui/main/MainLibraryViewModel.kt#L221) 第 221、239 行触发导入。导入方按路径哈希找 URI，再核对引擎、默认名和当前标题。`Xs35TitleFeedback.kt:44–48` 的手改名保护只在登记的默认名非空时生效，需单独覆盖默认名缺失的情况。
3. 主进程已有缓存时可能读到旧值。直接改为 `MODE_PRIVATE` 只会去掉标志，无法保证可见性。建议由单一进程负责持久化，通过应用内明确的跨进程接口交付标题。保持引擎不依赖 Room，写入前再次检查手改名，处理重复提交、进程退出和旧记录。当前未复现实际丢失。

还有两条与旧缓存相互独立的风险。只替换 SharedPreferences 读取方式无法消除它们。

- **游戏身份冲突**。[EngineLauncher.kt:1821–1837](../app/src/main/java/com/tyranor/next/core/game/launch/EngineLauncher.kt#L1821) 用路径的 32 位 `hashCode()` 关联 URI、默认名和回写标题。本机 Java 验证 `/games/Aa` 与 `/games/BB` 均得到 `cf2a637d`。若第一款已写标题，第二款更新了同键的 URI 和默认名，宿主又因标题键存在而跳过写入，旧标题就可能被导入第二款游戏。已复现键碰撞，未实机复现错误改名。迁移时要校验完整身份；无法明确归属的旧反馈不宜直接套用。
- **检查和写入之间发生变化**。读取方先在旧列表判断标题和引擎，再通过 [GameLibraryFacade.kt:189–198](../app/src/main/java/com/tyranor/next/core/game/storage/GameLibraryFacade.kt#L189) 在锁内获取最新列表。此时 `Xs35TitleFeedback.kt:56–59` 只按 URI 取待更新值。若用户在两步之间改名或条目被重新识别，前面的判断已经过期。测试应在两步之间插入修改，确认提交时重新核对当前引擎、游戏身份及标题。

### 1.2 可局部迁移的接口和应保留的分支

| 位置 | 现状 | 建议与验证 |
| --- | --- | --- |
| `core/privacy/CredentialAvailability.kt:22–25` | AndroidX Biometric 1.1.0 的无参 `canAuthenticate()` 已弃用。低版本分支还检查设备凭据 | 可显式传 `BIOMETRIC_WEAK`，与该版本无参委托一致。保留 `isDeviceSecure` 和 API 30+ 组合查询，测仅设 PIN、无录入和无锁屏 |
| `core/game/shortcut/GameShortcutImageProcessor.kt:217–229` | 所有版本调用 `BitmapRegionDecoder.newInstance(stream, false)`，API 31 弃用 | 31+ 用单参数重载，26–30 留旧重载。保持流关闭、图像方向映射、局部解码失败时的预览回退 |
| `ui/game/NotesCardKit.kt:428–431` | `Canvas.getMatrix()` 自 API 16 弃用，用于求逆变换 | 第 220–228、427–432 行确认使用位图软件画布，逆矩阵用于封面命中区域。显式传矩阵时需保留渲染缩放和模板旋转。比较缩放、裁剪、导出图和不可逆矩阵，不能直接用单位矩阵 |
| `core/engine/external/ExternalEngineLauncher.kt:55–56`、`core/engine/runtime/RuntimeModuleDiscovery.kt:123–127` | API 28 之前读取 `PackageInfo.versionCode` | 新版本已走长整型路径。保留低版本回退或统一使用兼容入口，验证外置宿主最低版本判定 |
| `core/game/launch/EngineLauncher.kt:1212` | API 29 前使用 `RecentTaskInfo.id`，之后使用 `taskId` | 保留。验证同一游戏重复启动、任务失效和其他游戏任务识别 |
| `ui/common/glass/EnhancedLiquidGlassNavigation.kt:145–152` | 31+ 使用 `VibratorManager`，低版本取 `VIBRATOR_SERVICE` | 已按版本分流。不能删除低版本路径，需覆盖无振动器设备 |
| `ui/common/motion/PageTransitions.kt:167–175` | API 34+ 预注册关闭动画，旧系统才执行 `overridePendingTransition` | 符合[窗口与返回规范](standards/ui-motion.md)。和 Artemis 无条件调用分开处理 |
| `app/src/androidTest/.../ui/tablet/MotionTabletSecondaryDeviceTest.kt:371–379` | 通过已弃用的 `ConnectivityManager.allNetworks` 判断模拟器是否断网 | 只影响测试前置条件。默认网络为空与所有网络为空语义不同，替换前明确断网要求并处理回调注销 |

### 1.3 缓存回收通知

[`TyranorNextApplication.kt:216–219`](../app/src/main/java/com/tyranor/next/TyranorNextApplication.kt#L216) 转发系统内存通知。两个缓存合计引用 **3 个已弃用常量，共 4 处**。[Android ComponentCallbacks2 说明](https://developer.android.com/reference/android/content/ComponentCallbacks2) 指出，系统从 API 34 起不再派发这三个等级，API 35 将其标记为弃用。

- [CustomBackgroundImage.kt:194–205](../app/src/main/java/com/tyranor/next/theme/CustomBackgroundImage.kt#L194) 的背景图缓存只处理退到后台时的 `TRIM_MEMORY_RUNNING_LOW`，以及 `TRIM_MEMORY_RUNNING_CRITICAL` 和 `TRIM_MEMORY_COMPLETE`。后两者还会触发重载信号。API 34+ 无法依靠这些通知从此入口回收大图，其他释放路径需另行判断。
- [SharedVectorRaster.kt:128–131](../app/src/main/java/com/tyranor/next/ui/common/SharedVectorRaster.kt#L128) 使用 `TRIM_MEMORY_RUNNING_CRITICAL`，同时保留了有效的 `TRIM_MEMORY_BACKGROUND` 条件。

旧版系统可保留原分支。对新系统应按缓存用途评估在 UI 隐藏或进入后台时释放哪些资源，避免把普通退后台当成紧急重载。验证前后台切换、延迟回收、重载次数和画面连续性。当前未据此认定存在内存泄漏。

**恢复时序**。`CustomBackgroundImage.kt:146–160,423–440` 在解码完成后检查 URI 是否仍被选中。若清缓存时解码尚未完成，同一 URI 的结果仍可能回填。重载信号会请求所有方向的图片，`ON_START` 仅请求当前方向。建议在解码中途退后台，再分别测试原方向恢复、旋转和换图，区分正常重载与后台重复解码。

### 1.4 导航、Compose 与误报

[MainActivity.kt:115–123](../app/src/main/java/com/tyranor/next/MainActivity.kt#L115) 和 [AppScreen.kt:139–147](../app/src/main/java/com/tyranor/next/ui/common/AppScreen.kt#L139) 重写 AndroidX `ComponentActivity.startActivityForResult(Intent, int, Bundle?)`。两处负责在启动子页前记账，异常时回滚。普通结果接收可以迁到 Activity Result API，但删掉重写前要证明普通启动、带结果启动、启动失败、热启动和快速返回都能正确更新守卫。平台 Activity 与 AndroidX 同名方法的注解不同。

以下命中不计入已确认的业务弃用项。

- `ui/game/GameShelfMotion.kt:3401,3533` 的 `ShelfRubberBand` 已实现 `OverscrollEffect.node`。字节码中出现旧 `effectModifier`，源码没有直接读取它。无需因此重写书架回弹。
- `AppLockController.kt:131`、`GamePlaytimeRuntime.kt:79` 的双参数 `registerReceiver`，以及 `ExternalEmulatorLauncher.kt:45`、`ExternalEngineLauncher.kt:36`、`RuntimeModuleDiscovery.kt:67,121`、`SaveSyncRuntime.kt:1028`、`GitHubUpdateChecker.kt:136` 的整数 flags 重载，在本机 37.2 桩中没有相应弃用标记。仍须保留必要的接收器导出规则、包可见性与版本判断。引擎的 `NativePluginManager.kt:121,214,414` 和 `NativeRuntimePack.kt:154` 同理。
- `Environment.getExternalStorageDirectory()` 在 App 主源码 7 个文件中有 9 处，涉及 RPG Maker、Ruffle、Ren'Py、运行时路径解析和存档根目录。`NotesImageSaver.kt:168` 的公共图片目录和引擎 `ScreenCapture.kt:335` 的 `MediaColumns.DATA` 也需按实际读写语义核对。当前 SDK 桩未标记这些声明弃用。外置宿主能否读取、分区存储限制和 URI 授权需独立验证，不能统一改成私有目录。
- 旧 lint 报告给出 App 261 条、Engine 32 条 `UseKtx`。这些是扩展函数建议。例如把首选项编辑改为 KTX 时还要核对是否要求同步提交。依赖有新版、固定方向受限和旧 target 提示也不属于方法弃用。

## 2. 引擎宿主

### 2.1 返回与窗口

[App Manifest](../app/src/main/AndroidManifest.xml#L59) 在应用级关闭 `enableOnBackInvokedCallback`，第 207–209 行为主界面单独开启。平台 `Activity.onBackPressed()` 自 API 33 弃用。在当前默认配置下，系统会忽略平台 `OnBackInvokedCallback`，AndroidX `OnBackPressedCallback` 仍可工作。迁移到平台回调时需为对应宿主单独开启，避免一次调整所有引擎。[Android 预测性返回指南](https://developer.android.com/guide/navigation/custom-back/predictive-back-gesture)

| 场景 | 代表位置 | 迁移时保留的行为 |
| --- | --- | --- |
| Web 宿主和原生窗口 | `com/core/tyrano/TyranoActivity.kt:783`、`com/core/rpgmaker/RpgMakerActivity.kt:1102`、`com/core/cmvs/CmvsActivity.kt:184–187` | CMVS 继承 NativeActivity。两套 Web 宿主的返回键与旧回调共用 `handleBackRequest()`。Tyrano 第 706–707 行还有 `tyranoplayer-back://` 主动调用旧方法。迁移时让每次请求只处理一次，低版保留原路径。覆盖启动遮罩、弹窗、游戏内返回、双返回退出和手势取消 |
| AndroidX 宿主 | `org/libsdl3/app/SDLActivity.java:737,811,1962` | 可参考 `com/core/fvp/FvpActivity.java:215` 的 dispatcher。第 737–751 行的 `onBackPressed()` 先检查 trapBack 和双返回，第 792–811 行的 JNI `manualBackButton` 绕过两项检查。第 815–868 行另有按键分支，符合来源条件且原生线程存在时首按转 ESC，双按才经 `exitFromBack()` 检查 trapBack。文件选择结果只交付一次 |
| 全屏与系统栏 | `com/ies_net/artemis/ArtemisActivity.kt:58,129`、`VideoViewActivity.kt:42,187`、`KrkrWgpu3Activity.kt:222–259`、`TyranoActivity.kt:867–875`、`RpgMakerActivity.kt:1243–1251` | 旧 `systemUiVisibility` 和监听器自 API 30 弃用，系统栏颜色相关接口有 API 35 弃用项。分开处理内容布局、图标明暗、临时唤出和背景绘制。Artemis 的 `overridePendingTransition(0,0)` 还需保留视频切换无动画效果 |
| AndroidX 控制器 | `SiglusActivity.java:382`、`FramebufferGameActivity.java:646`、`FvpActivity.java:200` | 从 `ViewCompat.getWindowInsetsController(view)` 迁至 `WindowCompat.getInsetsController(window, view)`，可参考 `EthornellActivity.java:683`。验证窗口归属、焦点恢复和横竖屏 |
| 遮罩和内容边距 | `EngineStartupOverlay.java:78–79`、SystemNNN `PlayerActivity.java:161–162` | 将四个旧 system window inset 读取改为按类型取值。明确系统栏、挖孔和 IME 的边距策略，避免重复应用。保留[启动就绪及失败规则](../SPEC.md#内置引擎宿主启动加载) |
| 显示尺寸 | `EnginePlayerOrientation.kt:288–301` 及 SDL、ONS、Cocos 的 Display 调用 | 前者在 API 26–29 直接走旧路径，30+ 优先读 maximumWindowMetrics，异常或空尺寸时也会回退。当前窗口、物理方向、Surface 缓冲尺寸用途不同，分别测试分屏、旋转、外接屏和输入坐标 |

**返回误触发**。[DoubleBackExit.java](../engine/src/main/java/com/core/engine/DoubleBackExit.java#L10) 的间隔是 500 ms。Web 宿主先尝试取消按键编辑，再按条件异步关闭修改器，最后才判定双返回。测试同一次返回是否被按键、系统回调或 JS 重复处理，并检查异步回调晚于宿主销毁的情况。SDL3 另测鼠标来源、长按和 JNI 主动返回，避免将 ESC 透传一并吞掉。

**单独处理 API 可用性**。旧 lint 的 3 条 `NewApi` 对应两处代码，其中两条指向同一行。[`KrkrWgpu3Activity.kt:235–242`](../engine/src/main/java/com/core/krkrwgpu3/KrkrWgpu3Activity.kt#L235) 虽然按系统选择挖孔模式，但对 API 28 新增字段 `layoutInDisplayCutoutMode` 的写入仍在条件外。第 46 行在检查运行库和调用父类加载逻辑之前就设置了窗口。[启动编排](../app/src/main/java/com/tyranor/next/core/game/launch/EngineLauncher.kt#L1994) 第 1994–1999 行按所选内核创建 Intent。按[发布库规格](../SPEC.md#L305)，该组库本身要求 API 28+。建议在进入宿主前明确处理不支持的版本，同时给字段写入加保护。单独保护字段无法让发布库支持 API 26/27。本次未在低版本设备上复现；当前迁移已增加 API 29 门禁、API 28 cutout 守卫，并让设置解析在低版本回退 Kirikiroid2。

**低版本入口与存档**。[EffectiveEngineSettings.kt:55–64](../app/src/main/java/com/tyranor/next/core/settings/EffectiveEngineSettings.kt#L55) 在可移动存储上调整内核。非可移动存储选中 krkrwgpu3 时，若启动准备和运行库包解压成功，`EngineLauncher.kt:675–705` 可继续派发 Intent。解压成功不证明 native 库能在该系统加载。现有 `EngineOrientationDeviceTest.java:46–64` 检查安装清单，未实际进入低版宿主。

独立存档开启时，[启动目录](../app/src/main/java/com/tyranor/next/core/game/launch/EngineLauncher.kt#L2123) 和[存档管理](../app/src/main/java/com/tyranor/next/core/game/save/GameSaveManager.kt#L297) 均按内核区分路径。直接切换至 Kirikiroid2 可能让用户看到空存档列表。另需验证外部私有目录不可用的场景，启动侧对 krkrwgpu3 有 `filesDir` 回退，存档管理侧则返回不可用。建议先阻止不支持的启动并保留设置，若要改内核，先确认已有存档的归属和可见性。

另一个位置是 SDL3 `SDLControllerManager.java:992` 的 `InputDevice.isExternal()`。检查 [SDLActivity.java:232–234](../engine/src/main/java/org/libsdl3/app/SDLActivity.java#L232) 可见 API 29+ 才创建该监听器。后者已有工厂保护，可补充准确的版本注解，不能仅据报告断言会崩溃。

### 2.2 输入、音频、绘制和资源释放

| 接口组 | 项目现状与建议 |
| --- | --- |
| 蓝牙手柄 | 三套 `HIDDeviceBLESteamController.java` 同时涉及连接、值缓存、写入和读回调。API 33+ 优先直接传值和读取回调字节，注意新写入返回状态码。API 37+ 再考虑 [连接设置与 Executor 重载](https://developer.android.com/reference/android/bluetooth/BluetoothDevice)。低版保留旧接口，验证通知订阅、断线重连、队列推进和销毁后回调 |
| USB 与 Parcelable | 三套 `HIDDeviceManager.java` 各有 5 处旧 `getParcelableExtra(String)`。可用 `IntentCompat.getParcelableExtra` 指定 UsbDevice 或 BluetoothDevice。处理缺失和类型错误。IJK 的 `getParcelableArrayList` 另核对元素类型 |
| 振动与键盘 | API 26 起可用 `VibrationEffect.createOneShot`，先处理零时长、取消及默认强度。API 31+ 区分手机与输入设备振动器。`SiglusActivity.java:847–848` 的 `ACTION_MULTIPLE/getCharacters` 属旧输入兼容，需先测输入法提交、组合文本、实体按键及重复输入 |
| Handler | `Cocos2dxHandler.java:25` 和三套 SDL 的 `SDLCommandHandler` 依赖隐式无参构造。明确消息接收线程后传 Looper，UI 消息绑定主线程，工作队列沿用所属线程。验证退出时取消待执行消息 |
| 音频 | `org/libsdl/app/SDLAudioManager.java:288`、`app32/SDLAudioManager.java:253` 和 `app/AudioRouteWatcher.java:180` 使用六参 AudioTrack 构造。用 Builder 统一指定 AudioAttributes、格式、声道、缓冲字节和流式模式。同步测试蓝牙切换、暂停后重建、并发关闭。Cocos 的 SoundPool 和 AndroidMediaPlayer 的音频流类型各自迁移 |
| IJK | `IjkMediaPlayer.java:138,141` 的旧静态枚举可改用 MediaCodecList 实例，保留编解码器筛选。第 428–430 行 `finalize()` 调用 native_finalize，第 642–646 行已有显式 release。先核实正常结束、异常、切后台和重复销毁时 JNI 的所有权。接口自行标记的四个旧方法还涉及代理转发，按接口兼容性单独处理 |
| 绘制与无障碍 | `GraphicsAnalyzerPanel.java:65` 可用 `TypedValue.applyDimension` 做 sp 转换，测大字体。`ValueBar.java:57` 的 RangeInfo 构造器需 API 30+，保留低版路径。局部 invalidate 需确认是否还承担内部脏区计算。IJK 的 `SurfaceHolder.setType(3)` 可单独评估删除 |
| 其他上游接口 | `KR2Activity.java:359` 的旧 PreferenceManager 迁移需保留文件名和用户配置。Cocos 证书主题可用 `getSubjectX500Principal()`，避免在生产日志输出证书详情。SDL3 `SDLActivity.java:2058–2063` 只在 API 26/27 使用 `hasText()`，28+ 已用 `hasPrimaryClip()`。两者判断范围不同，测试非文本内容 |

### 2.3 三套 SDL 音频路径需要分别验证

- [SDL app 的路由重建](../engine/src/main/java/org/libsdl/app/AudioRouteWatcher.java#L163) 会保留播放状态，并在发布新轨道前核对旧引用。但第 192 行检查与第 204 行赋值之间，[audioClose](../engine/src/main/java/org/libsdl/app/SDLAudioManager.java#L19) 仍可能释放并清空轨道。`volatile` 不保证这几步一起完成。建议在替换前同时触发关闭，检查退出后是否仍有活动轨道。尚未实机复现。
- [SDL app32](../engine/src/main/java/org/libsdl/app32/SDLAudioManager.java#L241) 在非零设备 ID 下，录音调用输出设备查询，播放调用输入设备查询，见第 241、268、285–300 行。方向疑似相反，默认设备测试会跳过。需用真实输入和输出设备核对选中的路由，该问题与构造器弃用分开记录。
- [SDL3](../engine/src/main/java/org/libsdl3/app/SDLActivity.java#L447) 注册原生暂停与延迟 150 ms 恢复的回调。销毁时清除已注册的恢复动作，仍需验证已经排队的延时任务。在路由切换后立即退后台或销毁，确认不会恢复已暂停的会话。只改六参 AudioTrack 构造器无法覆盖这条路径。

## 3. WebView 和 JavaScript

### 3.1 两个 Web 宿主的重复模式

| 行为 | TyranoActivity.kt | RpgMakerActivity.kt | 处理方式 |
| --- | --- | --- | --- |
| URL 导航 | 398–404 | 672–678 | 已有 WebResourceRequest 重载。旧字符串重载默认按主框架处理，移除前验证主框架、子框架和外部链接 |
| 资源拦截 | 485–494 | 766–775 | 新旧重载共存。对照本地资源、缺失资源、授权目录和网络策略后再收敛 |
| 文件访问 | 515–516 | 796–797 | 两个旧 file URL 跨来源开关显式设为 false。须保留拒绝访问的效果，不能为消除警告将其打开 |
| 数据库存储 | 518 | 799 | `databaseEnabled` 自 API 35 弃用，针对 WebSQL。与 DOM Storage、项目存档桥分开验证，勿顺带禁用其他存储 |

[WebSettings 官方说明](https://developer.android.com/reference/android/webkit/WebSettings) 将 WebSQL 的可用性与 Chromium 实现关联。检查样本实际使用的存储方式，再决定是否保留此设置。两套宿主还要验证首次加载失败、重定向、返回和 WebView 销毁后的迟到回调。

### 3.2 可复现的旧存档编码差异

`TyranoActivity.kt:218–222,324` 只在 TYRANO 类型选择该脚本并注册对应的 `appJsInterface`。下面的旧档分析限定在这条路径。

[`__tyrano__.js:101–117`](../engine/src/main/assets/__tyrano__.js#L101) 在原生桥路径用 `escape(JSON.stringify(val))` 和 `unescape`。旁边的另一条路径使用 URI 编码。经 `TyranoActivity.kt:963–966` 进入 `TyranoStorage.kt:11,55–60`，保存的是编码后的字符串，受 8 MiB 字节限制。[MDN 对 escape 的说明](https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Global_Objects/escape)

本次用 Node 执行以下最小样例，最后一行抛出 `URIError`。

```js
const old = escape(JSON.stringify("汉😀%é"))
console.log(old) // %22%u6C49%uD83D%uDE00%25%E9%22
decodeURIComponent(old)
```

另一组 Node 样例中，`escape(JSON.stringify("Ã©"))` 生成 `%22%C3%A9%22`。旧解码器还原两个字符 `Ã©`，而 `decodeURIComponent` 得到单个字符 `é`，全程没有抛错。因此只在捕获 `URIError` 后回退会漏掉静默改写。

旧格式包含 UTF-16 码元形式的 `%uXXXX`，部分字符也可能只有单字节转义。建议旧档继续使用原解码器。若引入新格式，应显式标记版本，先验证双读，再考虑改变写入。测试中日文、emoji、字面百分号、损坏转义、读写往返和接近 8 MiB 的样本。这个实验只说明替换解码器的后果，未发现当前版本已损坏旧档。

**大小与写入失败**。本次使用 Node 加载仓库的 `__tyrano__.js`，用内存对象模拟原生桥。把 100 万个“汉”作为一个 JSON 字符串，现有桥写出 **6,000,006 字节**，用 `encodeURIComponent` 对同一序列化结果编码会得到 **9,000,006 字节**，跨过 8,388,608 字节上限。原桥样本可往返。此实验未写入真实游戏存档。

[TyranoStorage.kt:21–81](../engine/src/main/java/com/core/tyrano/TyranoStorage.kt#L21) 对文件缺失、超限和读取异常都可能返回空串，脚本再映射成 `null`。超限写入提前返回，JS 端拿不到成功回执。正常路径先写临时文件再重命名，重命名失败会退回直接覆盖，若此时再遇到空间不足或进程中止，原档可能被截断。迁移前应在独立副本上验证上限前后各一字节、重命名失败、写入中断和重启读回，不能把没有抛错当成写入成功。

**范围限制**。`TyranoActivity.kt:718–720,768–776` 的 URL 路径会先解码查询参数，不能根据 URL 中的编码直接推断磁盘格式。第 982–994 行的旧 MV/MZ 桥也复用该存储类写 `.bin`。不宜在共享文件层统一替换解码器。[StorageWriteLimitTest.kt](../engine/src/test/java/com/core/rpgmaker/StorageWriteLimitTest.kt#L47) 覆盖简单往返与超限拒绝，未覆盖 JS 编码切换或覆盖中断后的旧档恢复。

### 3.3 脚本兼容层

- `__tyranor_input.js:10–11,27–39` 用 `createEvent("UIEvents")`、`initUIEvent` 和自定义 `keyCode/which` 合成键盘事件。该桥面向读取 `keyCode` 的 MV、MZ 和 Tyrano 脚本，同时提供 `which` 兼容字段。改用 KeyboardEvent 前验证数值键码、Ctrl/Shift/Alt、keydown/keyup、失焦取消和长按释放。
- `RpgMakerActivity.kt:365–388` 为 v1/v2 会话加载基础兼容脚本，仅 MV v2 或 MZ v2 加载 v2 扩展。v0 走 TyranoActivity，不经过这条注入链。
- `rpgmaker/__nwjs_polyfill.js:85` 和 `__nwjs_polyfill_v2.js:1389,2566,3348,3824` 使用旧 `substr`。这些非负起点、固定长度的十六进制读取可将 `s.substr(i, 2)` 改成 `s.slice(i, i + 2)`。第二个参数要从长度改成结束下标，测试奇数长度和非法字符。
- 同两文件的 `escape/unescape` 分别见 70、91、121 行及 1411、1429、1520、1941、2586、2625、3334、3352、3891 行，负责 UTF-8、二进制串、Base64 或字节长度转换。评估 TextEncoder/TextDecoder 时保留异常与缺失能力回退。这里不可套用存档格式迁移。
- 内置副本 `rpgmaker/rpgmv-v1/js/rpg_core.js:9569` 和 `libs/pixi.js` 也含旧字符串 API，宜随上游同步。`rpg_objects.js:1946` 的 `target.escape()` 是游戏动作，已排除。脚本只维护 engine 内源头。

## 4. 其他语言与复查方式

本次未在 Kotlin/KTS 检索中发现 `.toUpperCase()`、`.toLowerCase()`、`.capitalize()`、`.sumBy(...)` 等典型旧调用。Gradle 脚本未命中 `jcenter()`、`kotlinOptions`、`applicationVariants` 等选定模式。Python 未命中 `datetime.utcnow`、`distutils`、`pkg_resources` 等。引擎 C/C++ 未命中 `ALooper_pollAll`、`std::auto_ptr`、`std::random_shuffle`，Rust 未命中 `try!`、`mem::uninitialized` 等。有限字符串扫描无法排除宏、别名或依赖内部问题。JavaScript 的 `var` 和 Java 匿名类也不能单凭风格判为弃用。

后续在可运行 Gradle 的环境中，建议从仓库根目录执行以下命令。第一组通过临时 init 脚本打开 Java 编译器警告，不修改仓库构建配置。`--warning-mode all` 主要展示 Gradle 自身警告，不能代替 javac 或 Kotlin 编译器。

```sh
audit_dir=$(mktemp -d)
cat > "$audit_dir/deprecation.gradle" <<'GRADLE'
allprojects {
    tasks.withType(org.gradle.api.tasks.compile.JavaCompile).configureEach {
        options.compilerArgs.addAll(['-Xlint:deprecation', '-Xmaxwarns', '3000'])
    }
}
GRADLE
./gradlew -I "$audit_dir/deprecation.gradle" :engine:compileDebugJavaWithJavac \
  :app:compileDebugKotlin :engine:compileDebugKotlin --rerun-tasks --warning-mode all --no-daemon
./gradlew :app:lintDebug :engine:lintDebug --no-daemon
```

以下命令供后续按变更范围执行。本次风险复查直接运行了五个 Node 脚本，未通过 Gradle 执行以下任务。

```sh
./gradlew testDebugUnitTest --no-daemon
python3 tools/check-motion-boundaries.py
./gradlew :engine:jsHarness :engine:jsSaveIdentityHarness \
  :engine:jsSteamCompatHarness :engine:jsMzRuntimeHarness :engine:jsTyranoCenteringHarness --no-daemon
```

### 4.1 本次实测发现的测试工具风险

沿用 [engine/build.gradle](../engine/build.gradle#L116) 中指定的工作目录和脚本，在 `engine/src/test/js/` 直接运行。以下两个版本对照均使用未经修改的仓库脚本。

| 本机 Node | v2 文件系统桥 | MV 存档身份、MZ 运行时、Steam 兼容、Tyrano 居中 |
| --- | --- | --- |
| 20.20.2 | 通过 | 四项通过 |
| 26.0.0 | 在第 1835 行以 `ERR_INVALID_ARG_VALUE` 中断 | 四项通过 |

[v2-fs-bridge.harness.js:1835–1836,1856](../engine/src/test/js/v2-fs-bridge.harness.js#L1835) 使用宿主 Node 的 `fs.rmdirSync(path, { recursive: true })` 清理夹具。[Node 文件系统文档](https://nodejs.org/api/fs.html#fsrmdirsyncpath-options) 记录该参数已在 v25 移除。仅在临时副本中把这三处改为 `fs.rmSync(path, { recursive: true })` 后，Node 26.0.0 下该套测试通过。仓库脚本仍保留原写法。第 412 行的 `fsMod.rmdirSync` 是对游戏侧空目录行为的测试，应保留。此次中断发生在测试清理阶段，不能据此判定 WebView 的文件系统桥失效。

`jsTyranoCenteringHarness` 只覆盖居中逻辑，不能验证上述旧档编码。建议设备矩阵覆盖 API 26/27、28/29、30/31、33/34、35/36 和可用的 37 设备。窗口重点看手势与三键导航、分屏、横竖屏、系统关闭动画、后台恢复、视频返回。外设需要真实手柄和音频路由。Web 脚本测试不能代替旧档实读和真实 WebView。设备步骤见 [androidTest](../app/src/androidTest/README.md)。

## 附录 A 引擎 Java 逐项清单

按当前源码文件合并独立 javac 输出。点击文件名可跳到该文件首条警告。每项声明后的数字为行号，包含常量、构造器、回调重写、转发实现及弃用类型。各表共 289 条。SystemNNN 的 `DialogueTextView.java:33–34` 与 `StoryPlaneView.java:21–22` 每行都有一次重写和一次父类调用，因此各列两次相同行号，保留编译器的计数。

### 项目宿主和引擎适配（58 条）

| 文件 | 数量 | 声明与行号 |
| --- | ---: | --- |
| [com/akira/tyranoemu/remote/ArtemisLauncherBaseActivity.java](../engine/src/main/java/com/akira/tyranoemu/remote/ArtemisLauncherBaseActivity.java#L141) | 2 | `Activity.onBackPressed()` 141, 147 |
| [com/akira/tyranoemu/remote/KirikiroidLauncherBaseActivity.java](../engine/src/main/java/com/akira/tyranoemu/remote/KirikiroidLauncherBaseActivity.java#L863) | 6 | `Window.setStatusBarColor(int)` 863 <br> `Window.setNavigationBarColor(int)` 864 <br> `Window.setStatusBarContrastEnforced(boolean)` 872 <br> `View.setSystemUiVisibility(int)` 876 <br> `View.SYSTEM_UI_FLAG_LAYOUT_STABLE` 877 <br> `View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN` 877 |
| [com/core/engine/DoubleBackExit.java](../engine/src/main/java/com/core/engine/DoubleBackExit.java#L48) | 1 | `KeyEvent.ACTION_MULTIPLE` 48 |
| [com/core/engine/EngineStartupOverlay.java](../engine/src/main/java/com/core/engine/EngineStartupOverlay.java#L78) | 4 | `WindowInsets.getSystemWindowInsetLeft()` 78 <br> `WindowInsets.getSystemWindowInsetTop()` 78 <br> `WindowInsets.getSystemWindowInsetRight()` 79 <br> `WindowInsets.getSystemWindowInsetBottom()` 79 |
| [com/core/fvp/FvpActivity.java](../engine/src/main/java/com/core/fvp/FvpActivity.java#L200) | 1 | `ViewCompat.getWindowInsetsController(View)` 200 |
| [com/core/games/FramebufferGameActivity.java](../engine/src/main/java/com/core/games/FramebufferGameActivity.java#L646) | 1 | `ViewCompat.getWindowInsetsController(View)` 646 |
| [com/core/gl/GraphicsAnalyzerPanel.java](../engine/src/main/java/com/core/gl/GraphicsAnalyzerPanel.java#L57) | 2 | `Configuration.locale` 57 <br> `DisplayMetrics.scaledDensity` 65 |
| [com/core/ons/OnsSurface.java](../engine/src/main/java/com/core/ons/OnsSurface.java#L130) | 1 | `Display.getRealMetrics(DisplayMetrics)` 130 |
| [com/core/sena/SenaActivity.java](../engine/src/main/java/com/core/sena/SenaActivity.java#L184) | 8 | `LayoutParams.FLAG_FULLSCREEN` 184 <br> `View.setSystemUiVisibility(int)` 185 <br> `View.SYSTEM_UI_FLAG_FULLSCREEN` 186 <br> `View.SYSTEM_UI_FLAG_HIDE_NAVIGATION` 187 <br> `View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY` 188 <br> `View.SYSTEM_UI_FLAG_LAYOUT_STABLE` 189 <br> `View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN` 190 <br> `View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION` 191 |
| [com/core/siglus/SiglusActivity.java](../engine/src/main/java/com/core/siglus/SiglusActivity.java#L382) | 4 | `ViewCompat.getWindowInsetsController(View)` 382 <br> `KeyEvent.ACTION_MULTIPLE` 847 <br> `KeyEvent.getCharacters()` 847, 848 |
| [com/core/xsys4/Xs4ManualActivity.java](../engine/src/main/java/com/core/xsys4/Xs4ManualActivity.java#L198) | 3 | `Window.setStatusBarColor(int)` 198 <br> `Window.setNavigationBarColor(int)` 199 <br> `Activity.onBackPressed()` 225 |
| [com/tyranor/runtime/systemnnn/DialogueTextView.java](../engine/src/main/java/com/tyranor/runtime/systemnnn/DialogueTextView.java#L33) | 4 | `View.invalidate(Rect)` 33, 33 <br> `View.invalidate(int,int,int,int)` 34, 34 |
| [com/tyranor/runtime/systemnnn/GameUiPanel.java](../engine/src/main/java/com/tyranor/runtime/systemnnn/GameUiPanel.java#L406) | 1 | `Drawable.getOpacity()` 406 |
| [com/tyranor/runtime/systemnnn/PlayerActivity.java](../engine/src/main/java/com/tyranor/runtime/systemnnn/PlayerActivity.java#L161) | 7 | `WindowInsets.getSystemWindowInsetLeft()` 161 <br> `WindowInsets.getSystemWindowInsetTop()` 161 <br> `WindowInsets.getSystemWindowInsetRight()` 162 <br> `WindowInsets.getSystemWindowInsetBottom()` 162 <br> `LayoutParams.FLAG_FULLSCREEN` 2042, 2043 <br> `Activity.onBackPressed()` 2168 |
| [com/tyranor/runtime/systemnnn/StoryPlaneView.java](../engine/src/main/java/com/tyranor/runtime/systemnnn/StoryPlaneView.java#L21) | 4 | `View.invalidate(Rect)` 21, 21 <br> `View.invalidate(int,int,int,int)` 22, 22 |
| [com/tyranor/runtime/systemnnn/ValueBar.java](../engine/src/main/java/com/tyranor/runtime/systemnnn/ValueBar.java#L57) | 1 | `RangeInfo.obtain(int,float,float,float)` 57 |
| [com/yuri/onscripter/ONScripter.java](../engine/src/main/java/com/yuri/onscripter/ONScripter.java#L1767) | 8 | `LayoutParams.FLAG_FULLSCREEN` 1767 <br> `View.setSystemUiVisibility(int)` 1775 <br> `View.SYSTEM_UI_FLAG_FULLSCREEN` 1776 <br> `View.SYSTEM_UI_FLAG_HIDE_NAVIGATION` 1777 <br> `View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY` 1778 <br> `View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN` 1779 <br> `View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION` 1780 <br> `View.SYSTEM_UI_FLAG_LAYOUT_STABLE` 1781 |

### SDL（177 条）

| 文件 | 数量 | 声明与行号 |
| --- | ---: | --- |
| [org/libsdl/app/AudioRouteWatcher.java](../engine/src/main/java/org/libsdl/app/AudioRouteWatcher.java#L180) | 1 | `AudioTrack.AudioTrack(int,int,int,int,int,int)` 180 |
| [org/libsdl/app/HIDDeviceBLESteamController.java](../engine/src/main/java/org/libsdl/app/HIDDeviceBLESteamController.java#L60) | 13 | `BluetoothDevice.connectGatt(Context,boolean,BluetoothGattCallback,int)` 60 <br> `BluetoothDevice.connectGatt(Context,boolean,BluetoothGattCallback)` 62 <br> `BluetoothGattCallback.onCharacteristicChanged(BluetoothGatt,BluetoothGattCharacteristic)` 284 <br> `BluetoothGattCharacteristic.getValue()` 288, 294 <br> `BluetoothGattCallback.onCharacteristicRead(BluetoothGatt,BluetoothGattCharacteristic,int)` 292 <br> `BluetoothGattCallback.onDescriptorRead(BluetoothGatt,BluetoothGattDescriptor,int)` 331 <br> `BluetoothGattCharacteristic.setValue(byte[])` 340, 500 <br> `BluetoothGatt.writeCharacteristic(BluetoothGattCharacteristic)` 341, 501 <br> `BluetoothGattDescriptor.setValue(byte[])` 524 <br> `BluetoothGatt.writeDescriptor(BluetoothGattDescriptor)` 525 |
| [org/libsdl/app/HIDDeviceManager.java](../engine/src/main/java/org/libsdl/app/HIDDeviceManager.java#L49) | 5 | `Intent.<T>getParcelableExtra(String)` 49, 51, 53, 62, 69 |
| [org/libsdl/app/SDLActivity.java](../engine/src/main/java/org/libsdl/app/SDLActivity.java#L37) | 19 | `View.OnSystemUiVisibilityChangeListener` 37 <br> `View.setSystemUiVisibility(int)` 88, 126, 132 <br> `Handler.Handler()` 98 <br> `LayoutParams.FLAG_FORCE_NOT_FULLSCREEN` 127, 134 <br> `WindowManager.getDefaultDisplay()` 261, 280, 1036 <br> `Display.getMetrics(DisplayMetrics)` 280 <br> `BaseBundle.get(String)` 298 <br> `Activity.onBackPressed()` 768, 1095 <br> `Configuration.locale` 783, 784 <br> `View.setOnSystemUiVisibilityChangeListener(OnSystemUiVisibilityChangeListener)` 847 <br> `OnSystemUiVisibilityChangeListener.onSystemUiVisibilityChange(int)` 961 <br> `Display.getRealMetrics(DisplayMetrics)` 1038 |
| [org/libsdl/app/SDLAudioManager.java](../engine/src/main/java/org/libsdl/app/SDLAudioManager.java#L288) | 1 | `AudioTrack.AudioTrack(int,int,int,int,int,int)` 288 |
| [org/libsdl/app/SDLHapticHandler.java](../engine/src/main/java/org/libsdl/app/SDLHapticHandler.java#L39) | 3 | `InputDevice.getVibrator()` 39 <br> `Context.VIBRATOR_SERVICE` 50 <br> `Vibrator.vibrate(long)` 104 |
| [org/libsdl/app/SDLHapticHandler_API26.java](../engine/src/main/java/org/libsdl/app/SDLHapticHandler_API26.java#L29) | 1 | `Vibrator.vibrate(long)` 29 |
| [org/libsdl/app/SDLSurface.java](../engine/src/main/java/org/libsdl/app/SDLSurface.java#L39) | 2 | `WindowManager.getDefaultDisplay()` 39 <br> `Display.getRealMetrics(DisplayMetrics)` 212 |
| [org/libsdl/app32/HIDDeviceBLESteamController.java](../engine/src/main/java/org/libsdl/app32/HIDDeviceBLESteamController.java#L96) | 14 | `BluetoothGattCharacteristic.setValue(byte[])` 96, 503 <br> `BluetoothGatt.writeCharacteristic(BluetoothGattCharacteristic)` 97, 504 <br> `BluetoothGattDescriptor.setValue(byte[])` 123 <br> `BluetoothGatt.writeDescriptor(BluetoothGattDescriptor)` 124 <br> `BluetoothDevice.connectGatt(Context,boolean,BluetoothGattCallback,int)` 191 <br> `BluetoothDevice.connectGatt(Context,boolean,BluetoothGattCallback)` 193, 196 <br> `BluetoothGattCallback.onCharacteristicRead(BluetoothGatt,BluetoothGattCharacteristic,int)` 456 <br> `BluetoothGattCharacteristic.getValue()` 460, 486 <br> `BluetoothGattCallback.onCharacteristicChanged(BluetoothGatt,BluetoothGattCharacteristic)` 481 <br> `BluetoothGattCallback.onDescriptorRead(BluetoothGatt,BluetoothGattDescriptor,int)` 490 |
| [org/libsdl/app32/HIDDeviceManager.java](../engine/src/main/java/org/libsdl/app32/HIDDeviceManager.java#L69) | 5 | `Intent.<T>getParcelableExtra(String)` 69, 72, 75, 87, 97 |
| [org/libsdl/app32/SDLActivity.java](../engine/src/main/java/org/libsdl/app32/SDLActivity.java#L52) | 40 | `View.OnSystemUiVisibilityChangeListener` 52 <br> `Configuration.locale` 384, 552, 553 <br> `View.setOnSystemUiVisibilityChangeListener(OnSystemUiVisibilityChangeListener)` 395 <br> `WindowManager.getDefaultDisplay()` 482, 835, 1142 <br> `Activity.onBackPressed()` 594, 608, 631 <br> `Handler.Handler()` 731 <br> `View.SYSTEM_UI_FLAG_FULLSCREEN` 753, 1418, 1431 <br> `View.SYSTEM_UI_FLAG_HIDE_NAVIGATION` 754, 1419, 1431 <br> `View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY` 755, 1420 <br> `View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN` 756, 1421 <br> `View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION` 757, 1422 <br> `View.SYSTEM_UI_FLAG_LAYOUT_STABLE` 758, 764, 1423 <br> `View.setSystemUiVisibility(int)` 759, 765, 1425 <br> `LayoutParams.FLAG_FULLSCREEN` 760, 767 <br> `LayoutParams.FLAG_FORCE_NOT_FULLSCREEN` 761, 766 <br> `View.SYSTEM_UI_FLAG_VISIBLE` 764 <br> `Display.getRealMetrics(DisplayMetrics)` 837 <br> `Display.getMetrics(DisplayMetrics)` 1142 <br> `BaseBundle.get(String)` 1211 <br> `OnSystemUiVisibilityChangeListener.onSystemUiVisibilityChange(int)` 1430 <br> `Intent.FLAG_ACTIVITY_CLEAR_WHEN_TASK_RESET` 1601 |
| [org/libsdl/app32/SDLAudioManager.java](../engine/src/main/java/org/libsdl/app32/SDLAudioManager.java#L253) | 1 | `AudioTrack.AudioTrack(int,int,int,int,int,int)` 253 |
| [org/libsdl/app32/SDLControllerManager.java](../engine/src/main/java/org/libsdl/app32/SDLControllerManager.java#L499) | 4 | `Vibrator.vibrate(long)` 499, 522 <br> `InputDevice.getVibrator()` 548 <br> `Context.VIBRATOR_SERVICE` 563 |
| [org/libsdl/app32/SDLSurface.java](../engine/src/main/java/org/libsdl/app32/SDLSurface.java#L54) | 2 | `WindowManager.getDefaultDisplay()` 54 <br> `Display.getRealMetrics(DisplayMetrics)` 121 |
| [org/libsdl3/app/HIDDeviceBLESteamController.java](../engine/src/main/java/org/libsdl3/app/HIDDeviceBLESteamController.java#L129) | 14 | `BluetoothGattCharacteristic.setValue(byte[])` 129, 643 <br> `BluetoothGatt.writeCharacteristic(BluetoothGattCharacteristic)` 130, 644 <br> `BluetoothGattDescriptor.setValue(byte[])` 156 <br> `BluetoothGatt.writeDescriptor(BluetoothGattDescriptor)` 157 <br> `BluetoothDevice.connectGatt(Context,boolean,BluetoothGattCallback,int)` 232 <br> `BluetoothDevice.connectGatt(Context,boolean,BluetoothGattCallback)` 234, 237 <br> `BluetoothGattCallback.onCharacteristicRead(BluetoothGatt,BluetoothGattCharacteristic,int)` 585 <br> `BluetoothGattCharacteristic.getValue()` 589, 618 <br> `BluetoothGattCallback.onCharacteristicChanged(BluetoothGatt,BluetoothGattCharacteristic)` 612 <br> `BluetoothGattCallback.onDescriptorRead(BluetoothGatt,BluetoothGattDescriptor,int)` 623 |
| [org/libsdl3/app/HIDDeviceManager.java](../engine/src/main/java/org/libsdl3/app/HIDDeviceManager.java#L69) | 5 | `Intent.<T>getParcelableExtra(String)` 69, 72, 75, 87, 97 |
| [org/libsdl3/app/SDLActivity.java](../engine/src/main/java/org/libsdl3/app/SDLActivity.java#L58) | 41 | `View.OnSystemUiVisibilityChangeListener` 58 <br> `Configuration.locale` 473, 674, 675 <br> `View.setOnSystemUiVisibilityChangeListener(OnSystemUiVisibilityChangeListener)` 493 <br> `WindowManager.getDefaultDisplay()` 581, 600, 1053, 1352 <br> `ComponentActivity.onBackPressed()` 737, 811 <br> `Handler.Handler()` 948 <br> `View.SYSTEM_UI_FLAG_FULLSCREEN` 969, 1635, 1647 <br> `View.SYSTEM_UI_FLAG_HIDE_NAVIGATION` 970, 1636, 1647 <br> `View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY` 971, 1637 <br> `View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN` 972, 1638 <br> `View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION` 973, 1639 <br> `View.SYSTEM_UI_FLAG_LAYOUT_STABLE` 974, 980, 1640 <br> `View.setSystemUiVisibility(int)` 975, 981, 1642 <br> `LayoutParams.FLAG_FULLSCREEN` 976, 983 <br> `LayoutParams.FLAG_FORCE_NOT_FULLSCREEN` 977, 982 <br> `View.SYSTEM_UI_FLAG_VISIBLE` 980 <br> `Display.getRealMetrics(DisplayMetrics)` 1055 <br> `Display.getMetrics(DisplayMetrics)` 1352 <br> `BaseBundle.get(String)` 1421 <br> `OnSystemUiVisibilityChangeListener.onSystemUiVisibilityChange(int)` 1646 <br> `ComponentActivity.startActivityForResult(Intent,int)` 1962 <br> `ClipboardManager.hasText()` 2062 |
| [org/libsdl3/app/SDLControllerManager.java](../engine/src/main/java/org/libsdl3/app/SDLControllerManager.java#L630) | 4 | `Vibrator.vibrate(long)` 630, 666, 689 <br> `Context.VIBRATOR_SERVICE` 710 |
| [org/libsdl3/app/SDLSurface.java](../engine/src/main/java/org/libsdl3/app/SDLSurface.java#L68) | 2 | `WindowManager.getDefaultDisplay()` 68 <br> `Display.getRealMetrics(DisplayMetrics)` 136 |

### Cocos 与 Kirikiri（27 条）

| 文件 | 数量 | 声明与行号 |
| --- | ---: | --- |
| [org/cocos2dx/lib/Cocos2dxActivity.java](../engine/src/main/java/org/cocos2dx/lib/Cocos2dxActivity.java#L100) | 3 | `android.preference.PreferenceManager` 100 <br> `PreferenceManager.OnActivityResultListener` 100 <br> `OnActivityResultListener.onActivityResult(int,int,Intent)` 102 |
| [org/cocos2dx/lib/Cocos2dxHandler.java](../engine/src/main/java/org/cocos2dx/lib/Cocos2dxHandler.java#L25) | 1 | `Handler.Handler()` 25 |
| [org/cocos2dx/lib/Cocos2dxHelper.java](../engine/src/main/java/org/cocos2dx/lib/Cocos2dxHelper.java#L36) | 10 | `android.preference.PreferenceManager` 36, 45, 49 <br> `PreferenceManager.OnActivityResultListener` 36, 45, 49 <br> `Context.VIBRATOR_SERVICE` 77 <br> `WindowManager.getDefaultDisplay()` 96 <br> `Display.getMetrics(DisplayMetrics)` 97 <br> `Vibrator.vibrate(long)` 161 |
| [org/cocos2dx/lib/Cocos2dxHttpURLConnection.java](../engine/src/main/java/org/cocos2dx/lib/Cocos2dxHttpURLConnection.java#L279) | 1 | `X509Certificate.getSubjectDN()` 279 |
| [org/cocos2dx/lib/Cocos2dxSound.java](../engine/src/main/java/org/cocos2dx/lib/Cocos2dxSound.java#L75) | 1 | `SoundPool.SoundPool(int,int,int)` 75 |
| [org/tvp/kirikiri2/KR2Activity.java](../engine/src/main/java/org/tvp/kirikiri2/KR2Activity.java#L359) | 4 | `android.preference.PreferenceManager` 359 <br> `PreferenceManager.getDefaultSharedPreferences(Context)` 359 <br> `View.setSystemUiVisibility(int)` 376 <br> `Activity.onBackPressed()` 486 |
| [org/tvp/kirikiri2/KrDialogStyle.java](../engine/src/main/java/org/tvp/kirikiri2/KrDialogStyle.java#L193) | 3 | `LayoutParams.SOFT_INPUT_ADJUST_RESIZE` 193, 207 <br> `InputMethodManager.SHOW_IMPLICIT` 204 |
| [org/tvp/krkrwgpu3/KRKRActivity.java](../engine/src/main/java/org/tvp/krkrwgpu3/KRKRActivity.java#L208) | 4 | `View.SYSTEM_UI_FLAG_HIDE_NAVIGATION` 208 <br> `View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION` 208 <br> `View.SYSTEM_UI_FLAG_FULLSCREEN` 208 <br> `View.setSystemUiVisibility(int)` 209 |

### IJK（27 条）

| 文件 | 数量 | 声明与行号 |
| --- | ---: | --- |
| [tv/danmaku/ijk/media/player/AndroidMediaPlayer.java](../engine/src/main/java/tv/danmaku/ijk/media/player/AndroidMediaPlayer.java#L36) | 6 | `MediaPlayer.setAudioStreamType(int)` 36, 194 <br> `IMediaPlayer.isPlayable()` 142 <br> `IMediaPlayer.setKeepInBackground(boolean)` 216 <br> `IMediaPlayer.setLogEnabled(boolean)` 220 <br> `IMediaPlayer.setWakeMode(Context,int)` 244 |
| [tv/danmaku/ijk/media/player/IjkMediaMeta.java](../engine/src/main/java/tv/danmaku/ijk/media/player/IjkMediaMeta.java#L299) | 1 | `Bundle.<T>getParcelableArrayList(String)` 299 |
| [tv/danmaku/ijk/media/player/IjkMediaPlayer.java](../engine/src/main/java/tv/danmaku/ijk/media/player/IjkMediaPlayer.java#L138) | 9 | `MediaCodecList.getCodecCount()` 138 <br> `MediaCodecList.getCodecInfoAt(int)` 141 <br> `Object.finalize()` 428, 429 <br> `IMediaPlayer.isPlayable()` 623 <br> `IMediaPlayer.setKeepInBackground(boolean)` 696 <br> `IMediaPlayer.setLogEnabled(boolean)` 700 <br> `IMediaPlayer.setWakeMode(Context,int)` 756 <br> `PowerManager.ACQUIRE_CAUSES_WAKEUP` 770 |
| [tv/danmaku/ijk/media/player/MediaPlayerProxy.java](../engine/src/main/java/tv/danmaku/ijk/media/player/MediaPlayerProxy.java#L82) | 6 | `IMediaPlayer.isPlayable()` 82 <br> `IMediaPlayer.setKeepInBackground(boolean)` 132, 133 <br> `IMediaPlayer.setLogEnabled(boolean)` 137 <br> `IMediaPlayer.setWakeMode(Context,int)` 233, 234 |
| [tv/danmaku/ijk/media/player/TextureMediaPlayer.java](../engine/src/main/java/tv/danmaku/ijk/media/player/TextureMediaPlayer.java#L8) | 4 | `IMediaPlayer.setWakeMode(Context,int)` 8 <br> `IMediaPlayer.setLogEnabled(boolean)` 8 <br> `IMediaPlayer.setKeepInBackground(boolean)` 8 <br> `IMediaPlayer.isPlayable()` 8 |
| [tv/danmaku/ijk/media/player/widget/IjkVideoView.java](../engine/src/main/java/tv/danmaku/ijk/media/player/widget/IjkVideoView.java#L85) | 1 | `SurfaceHolder.setType(int)` 85 |

## 附录 B 旧版本判断清单

旧 lint 报告的 `ObsoleteSdkInt` 共 75 条。App 有 3 处代码和 1 个资源目录，Engine 有 71 处代码。以下按历史报告分组，行号用于定位，修改前须在当前分支复核。SDL 等上游代码需权衡后续同步成本。

| 文件或资源 | 历史位置 |
| --- | --- |
| `app/src/main/java/com/tyranor/next/core/updater/UpdateNotificationManager.kt` | 29 |
| `app/src/main/java/com/tyranor/next/ui/common/motion/ThemeReveal.kt` | 121 |
| `app/src/main/java/com/tyranor/next/ui/game/NotesCardKit.kt` | 789 |
| `app/src/main/res/mipmap-anydpi-v26` | 目录 |
| `engine/src/main/java/com/core/gl/GraphicsAnalyzerPanel.java` | 56 |
| `engine/src/main/java/com/core/rpgmaker/RpgMakerActivity.kt` | 504, 806 |
| `engine/src/main/java/com/core/siglus/SiglusTextInputView.java` | 64, 72 |
| `engine/src/main/java/com/core/tyrano/TyranoActivity.kt` | 275, 525 |
| `engine/src/main/java/org/libsdl/app32/HIDDeviceBLESteamController.java` | 189 |
| `engine/src/main/java/org/libsdl/app32/HIDDeviceManager.java` | 375 |
| `engine/src/main/java/org/libsdl/app32/HIDDeviceUSB.java` | 55, 77, 89 |
| `engine/src/main/java/org/libsdl/app32/SDLActivity.java` | 165, 219, 221, 383, 748, 826, 1172, 1417, 1470, 1486, 1500, 1555, 1569, 1598 |
| `engine/src/main/java/org/libsdl/app32/SDLAudioManager.java` | 32, 82, 89, 159, 240, 267, 286, 298, 310, 317, 327, 339, 363, 446, 455, 464 |
| `engine/src/main/java/org/libsdl/app32/SDLControllerManager.java` | 45, 53 |
| `engine/src/main/java/org/libsdl/app32/SDLSurface.java` | 119, 175 |
| `engine/src/main/java/org/libsdl3/app/HIDDeviceBLESteamController.java` | 230 |
| `engine/src/main/java/org/libsdl3/app/SDLActivity.java` | 167, 234, 236, 472, 1389, 1686, 1702, 1716, 1795, 1809, 1986 |
| `engine/src/main/java/org/libsdl3/app/SDLAudioManager.java` | 23, 54, 66, 78, 95 |
| `engine/src/main/java/org/libsdl3/app/SDLControllerManager.java` | 63, 639, 887, 901, 931, 952, 964 |
| `engine/src/main/java/org/libsdl3/app/SDLSurface.java` | 186 |

适合先核对的几处如下。

- `UpdateNotificationManager.kt:29` 的低于 O 提前返回已不可达。保留通知渠道创建和 API 33 权限判断。
- `NotesCardKit.kt:789` 只去掉版本子条件，保留 `justify`。`ThemeReveal.kt:121` 保留动效模式、窗口及后续有效性检查。
- `GraphicsAnalyzerPanel.java:56–57` 可以始终用 `getLocales().get(0)`，同时去掉不可达的旧 locale 读取。
- `TyranoActivity.kt:275,525` 和 `RpgMakerActivity.kt:504,806` 可去掉 O 和 Lollipop 条件，保留关闭默认焦点高亮和按 `allowExternalNetwork` 设置混合内容策略。
- 资源目录 `mipmap-anydpi-v26` 不属于方法或语法问题，未建议为此次审计搬动资源。
