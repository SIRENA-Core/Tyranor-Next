# Siglus 与 Framebuffer 随包运行库

随包的 `libsiglus.so` 由上游 [siglus_rs](https://github.com/xmoezzz/siglus_rs)
`game_launcher` 构建，同时为 Siglus 和 RealLive、AVG32、UK2 提供宿主接口。Android CI
与 Beta 发版各在原生构建任务开始时拉取一次上游 `main`，同一次构建使用同一份产物。
构建时依次应用本目录中的 `*.patch`，补丁不匹配时构建失败。
构建记录包括源码提交、本地补丁及其摘要、Cargo 锁文件、工具链和库 SHA-256。Beta 的构建记录随 APK
附在 Release。上游许可证为 MPL-2.0。

本地打包或运行 App lint 前，可从 Android CI 的 `siglus-runtime-*` 产物解压
`libsiglus.so` 和 `siglus-provenance.json` 到仓库根目录的 `build/siglus-runtime/`，
也可通过 `SIGLUS_RUNTIME_DIR` 指定其他目录。需要本地重编时，安装 Git、Python、
NDK 28.0.13004108 后执行：

```sh
rustup toolchain install 1.96.0 --profile minimal --target aarch64-linux-android
cargo +1.96.0 install cargo-ndk --version 4.1.2 --locked
RUSTUP_TOOLCHAIN=1.96.0 python3 tools/siglus/build_runtime.py build --ndk /path/to/ndk/28.0.13004108
./gradlew assembleDebug --no-daemon
```

构建脚本在临时源码目录加入 Rust 类型断言，检查两个 JNI 桥依赖的 33 个 C ABI 函数类型。
它同时检查动态导出、AArch64、Android API 26 强导入与系统库依赖，以及 16 KiB ELF LOAD 对齐。
Gradle 核对暂存 ZIP 中的动态导出和库 SHA-256，CI 再解开最终 APK 中的 `siglus.zip.xz` 核对字节。
上游头文件将 `siglus_android_set_surface` 声明为 `void`，宿主按 Rust 实际实现使用
`int32_t` 返回值。普通 JVM 回归无需准备该运行库。

## 触摸输入

Siglus 的 SurfaceView 直出和 TextureView 滤镜宿主共用 `SiglusTouchInput`，
复用 `MultiTouchWheelTracker` 判定多指轻点和滚轮。单指左键延迟 50 毫秒，
发送时先使用最初落点，再按需补发到最新位置的移动。多指加入时取消待发或已按下的左键，
最后一指抬起时按滚轮使用情况决定是否发送右键。
滚轮使用现有 `siglus_android_mouse_wheel`，每格为 120 单位；右键经
`siglus_android_mouse_button` 发送，按下和松开共用一次宿主操作，滤镜队列按整体接收。
暂停、失焦、Surface 尺寸变化和视口失效时取消手势及延迟回调。
这两个 API 已由上述运行库导出，宿主通过必需符号加载和构建期动态导出检查核对。

`0002-touch-cancellation.patch` 将触摸 phase 3 接入独立取消路径，清理左键及其边沿、
脚本输入快照、按钮捕获、文本选择和拖动状态。取消坐标在清理前保持原有位置，
原生消息框打断触摸时也执行清理。该补丁随共用运行库构建应用。

本地 #334 修复验证记录如下。

- `:engine:testDebugUnitTest` 定向执行触摸手势、多指滚轮、按键、输入队列、视口、引擎准入、窗口控制和准备门禁，共 46 项通过，包含 14 项新增手势回归。
- `:engine:externalNativeBuildDebug`、`:app:assembleDebug`、`:app:verifySiglusRuntimePackContainer` 和 `verify-apks` 通过。隔离包为 `com.tyranor.next.siglusgesturetest`，显示名「Tyranor Siglus 手势测试」，版本 1.90。
- 现有运行库的 33 个必需动态导出、API 26 系统依赖和 16 KiB ELF 对齐通过检查。三语言字符串检查和动效边界检查通过。
- 两名独立 Agent 分别审核手势与生命周期、JNI 与队列及构建契约。审核发现的 Gradle 必需导出清单缺项已补齐。
- 本轮 ADB 仅枚举到 offline 模拟器，双指呼出游戏菜单、滚轮、直出与滤镜模式的设备效果待实测。Release、完整流程、全量 JVM 与 lint 本轮未执行。

## 2027-01-01 触摸审核修复验证

- `SiglusTouchInput` 保存原始落点，延迟结束先发送原位按下，再按需发送最新位置。`0002-touch-cancellation.patch` 增加原生取消路径，并在下次按下前丢弃已取消手势的移动和松开。
- `:engine:testDebugUnitTest` 定向执行触摸、多指滚轮、按键、输入队列、视口、引擎准入、窗口控制和准备门禁，共 52 项通过，其中手势测试 20 项。Rust 的 `runtime::` 测试 203 项通过，2 项因专用游戏样本及音频条件跳过。11 项新增原生回归覆盖取消后的对白等待、右键与滚轮分发、按钮捕获、消息窗对象、选择、编辑框、历史拖动及旧松开事件。
- 固定源码为 `28ab81008e47b00444e2dbbd1b6d2a72fe95d282`，依次应用 `0001` 与 `0002`。`0002` SHA-256 为 `4d6f97136f84e3cb97afb94108d22a8cecf8e0097244a0b5ee2db2a964826f52`，运行库 SHA-256 为 `d5e39d781c69f9769a68dc3488785a7bbd600e649cd8ed403778763f11449b4d`。33 项 ABI 类型与动态导出、API 26 系统依赖和 16 KiB ELF 对齐校验通过。
- `:app:assembleDebug`、`:app:verifySiglusRuntimePackContainer` 及 `verify-apks` 通过，三语言字符串和动效边界检查通过。`:engine:lintDebug` 报告既有 `org/libsdl/app32` 三文件的 24 个错误，Siglus 文件无 lint 错误。两名独立 Agent 完成代码逻辑、架构、健壮性及回归风险复核，发现的消息窗按钮残留和旧松开事件问题已修复并补回归。
- 隔离测试包为 `com.tyranor.next.siglusgesturetest`，显示名「Tyranor Siglus 手势测试」，版本 1.90，APK SHA-256 为 `e76c73167ecf2dae0ef55d34652b49e06a58548f700d3edac3c106cad0031ebd`。已在 MuMu 的 DCO-AL00、Android 15/API 35、x86_64 实例覆盖安装并核对设备 APK 摘要。当前实例下载目录缺少此前游戏样本，直出与滤镜模式的游戏内手势效果待实测。设备审查 Skill 本机会话未提供。Release、全量 JVM、其它引擎真实游戏及长时间游玩本轮未执行。

## 简体中文补丁资源

`0001-simplified-chinese-resources.patch` 在 `SIGLUS_LANGUAGE=ZH` 时启用中文资源选择。
`Gameexe.dat` 和 `Scene.pck` 优先对应到当前目录的 `.chs` 文件，同名 `.g00` 图片优先对应到 `.chg`。
查找保留 append 顺序及大小写兼容，补丁缺失时回退原文件。图片解码和动画帧缓存接入 `.chg`，
字体发现接受内容有效的 `font1.chs`。滤镜宿主使用同一启动语言选择配置。
运行库来源记录的 `patches` 列出参与构建的补丁文件名和 SHA-256。

## 28ab810 中文补丁验证记录

- 本地基于 `siglus_rs@28ab81008e47b00444e2dbbd1b6d2a72fe95d282` 应用本目录补丁并构建。补丁 SHA-256 为 `6fc7dfefc5d936fa3214c96c0156aa23ac72bed282a25e6c26ca58421e49aaa3`，运行库 SHA-256 为 `e29c1a64244090b375e4c0b27f74f051fff57bae01643d4a2c381ad22ae73276`。31 个 C ABI 类型和动态导出、Android API 26 系统依赖、16 KiB ELF 对齐通过校验。
- `siglus_scene_vm` 的 engine 特性库测试通过 448 项，6 项因专用样本条件跳过。`buildSrc engineIntegrationRegression` 通过 62 项，Python 语法与三语言字符串检查通过。Siglus JVM 定向测试通过 55/56，`rejectsCanonicalSymlinkEscapeWhenPlatformSupportsLinks` 在 Windows 的修改前基线同样失败。
- `:app:compileDebugKotlin`、`:engine:externalNativeBuildDebug` 与 `:app:assembleDebug` 通过。打包时使用 `--max-workers=2` 完成压缩任务。`verify-apks` 确认 APK 内运行库与上述构建产物字节一致。
- 隔离测试包为 `com.tyranor.next.siglustest`，应用名为「Tyranor Siglus 测试」，版本 1.90。MuMu 的 DCO-AL00、Android 15/API 35、x86_64 环境通过 `libnb.so` 运行 ARM64 库，设备解压库摘要与 APK 一致。
- 样本为原始 `GameData` 中的《Summer Pockets Sunnyside Stories》。自动语言启动时实际显示日文，用户随后手动将 Siglus 语言改为「简体中文」，确认成功加载汉化。中文结果来自用户实测确认，自动化截图记录了此前的日文会话。主机原始目录与 MuMu 共享目录的 331 个配置、剧本、字体和图片路径在测试前后摘要一致，其中包含缺省字体别名的缺失状态。
- 本轮完成上述样本的启动与汉化加载确认。完整流程、滤镜路径、Release APK、其它游戏及真机兼容性仍待验证。`:engine:lintDebug` 报告 24 个错误，均位于既有 `org/libsdl/app32` 的三个文件。Siglus 文件有既有警告，本轮 lint 整体失败。

## CI 构建迁移验证

- 在 macOS 从上游 `739cd34d34ef00fec9d8f9fd20059d980686dfca` 交叉编译 Android ARM64，31 个函数类型和动态导出通过校验。运行库 SHA-256 为 `abb520bc03d0ca6a34fe2402f6ac5ca617df45aeb774920c8428cd0f0a8e4138`。
- 本地 `:app:verifySiglusRuntimePackContainer`、`assembleDebug` 和 `assembleRelease` 通过。两个 APK 的 `siglus.zip.xz` 中的库字节与上述编译产物一致。
- 本次未运行 GitHub Actions 和真机验收。

旧库 `19066ea7` 在荣耀 MAA-AN10（Android 17）上通过了 `dlopen(RTLD_NOW)`，
并用空目录分别验证了 RealLive、AVG32 和 UK2 的缺文件诊断。

## 已归档的 88f9cee 验证记录

- `:app:assembleDebug`、`:app:verifySiglusRuntimePackContainer` 和 Siglus / Framebuffer 宿主相关的 82 项 JVM 测试通过。暂存 ZIP、ZIP.XZ 与 Debug APK 中的运行库 SHA-256 一致。ELF 为 AArch64，四个加载段按 16 KiB 对齐，强导入可由 NDK API 26 的系统库桩解析。
- 联想 TB375FC（Android 16、API 36、4 KiB 页）通过 `dlopen(RTLD_NOW)` 解析全部 31 个宿主符号。隔离安装的 Debug APK（1.75）解包同一运行库。三个 Framebuffer 引擎的空目录诊断均保留了路径中的补充平面字符 `𠮷`。
- 在同一台设备上用《虹彩都市》测试应用内的 Siglus 宿主。游戏资源来自设备上已有样本，测试目录和存档位于隔离安装的私有目录。SurfaceView 直出和启用 Lanczos 的滤镜路径均到达标题菜单，两次均发送了 Enter 按下和松开事件。
- `:engine:lintDebug` 因现有 SDL 和 krkrwgpu3 代码报错，Siglus 与 Framebuffer 宿主文件无 lint 错误。RealLive、AVG32、UK2 的实际游戏、16 KiB 设备和 Release APK 尚未验证。

## 尺寸取得与输出

开启有效滤镜链时，先通过原有 `siglus_android_create` 创建引擎，仅传宿主私有 producer；引擎按自身流程恢复资源密钥，必要时在游戏根目录生成
`key.toml`。创建成功后，宿主在后台只读该文件和引擎首启动实际选择的 Gameexe 配置，解密/解压后
读取最终的 `SCREEN_SIZE` 定义（最终定义非法则拒绝）。不通过屏幕尺寸、素材尺寸或默认 1280×720 猜测舞台尺寸。

配置尺寸可信后，通过原有 `siglus_android_set_surface/resize` 指定同尺寸离屏 Surface，
随后由宿主消费完整画面、执行共享滤镜链并适配屏幕。文本、UI 和转场仍属于合成画面。
宿主仅读取当前语言实际选中的 Gameexe 配置取得尺寸，不从 EXE 或 Scene 包恢复密钥。
需要游戏密钥的模式缺少 key、现存 key 非法、配置选择有歧义、不支持的解码覆盖或资源不安全时保留私有启动拷贝。明文和固定 mask 模式不强制 key。

这里的输入尺寸来自配置和原有输出接口的尺寸契约；原库没有导出运行时舞台/viewport 查询，
因此不再宣称对内部 renderer 的实际尺寸与有效画面区域做了几何回读验证。

## 同步与限制

删除 `siglus_android_get_stage_geometry_v1`、对应 JNI/Java 桥和 render serial 依赖。
开启有效滤镜链时，引擎创建、步进、输入、IME、窗口连接和销毁全部由同一专用线程串行执行；
UI 只提交有界请求，Choreographer 至多保留一个排队或执行中的 step，GLES 消费使用独立线程。
输出队列自身承担生产/消费背压，因此原库跳过绘制的正常读档或脚本等待不再被误判为滤镜失败，
不需要内部 render serial。性能统计只依据实际消费/呈现的新画面。

仅滤镜路径的显示由 TextureView 承接：已接管窗口的 `onSurfaceTextureDestroyed` 返回 false，客户端负责
最终 SurfaceTexture.release()。独立租约分别覆盖 UI、待执行/执行中命令、已连接 EGL 和故障保留。
这是 [Android TextureView 回调的所有权契约](https://developer.android.com/reference/android/view/TextureView.SurfaceTextureListener#onSurfaceTextureDestroyed(android.graphics.SurfaceTexture))，
并非用 Java Surface 快照延长 SurfaceHolder 的许可期。进程最多四个显示租约；显示租约与既有两个
GLES owner 资源席位同时限制正常、关闭中和永久故障保留资源。

滤镜路径的原生引擎始终仅连接私有 producer；开启滤镜但无可信配置时保留启动拷贝，不中途切到原版。启动拷贝请求尺寸不算原始舞台。
舞台候选准备成功后，旧 GLES owner 先确认断开显示 EGLSurface，再提交原接口的私有 producer
替换；ACK 成功后释放旧 producer 并连接最新显示窗口，不依赖开始交接的旧窗口世代。
候选未交给 native 前初始化失败，继续健康的启动拷贝；无法确认原生或 EGL 所有权时停止呈现，
保留相关资源直到有序关闭，不通过并发销毁或原生直连屏幕绕过错误。

控制命令使用一个独立合并槽，普通输入的 64 项配额不会挤掉 create/set_surface。
已执行命令自行完成及释放，待执行旧命令显式取消；普通重复解绑不能取消舞台交接屏障。
显示就绪和首帧回调在主线程再次检查世代，迟到 A 回调不能激活 B。
关闭先停止新请求，由 owner 在线程内销毁 VM 后再释放对应 producer；若 native 调用永久阻塞，
保持 UI 响应并保留有界 owner/consumer，不从另一线程强行销毁正在使用的句柄或无上限重建。
首次创建中的资源密钥恢复不设任意十秒失败期限；普通调用的忙碌提示仅为诊断，不永久停止帧循环。

兼容性取舍：只有开启有效滤镜链的路径新增 GLES 3.0 与 external OES 依赖及显示拷贝开销。关闭、空链和无效链均使用上游原版显示逻辑。
启动消费者不可用时显示既有初始化失败提示并结束；没有原生直连回退。永久故障驱动不保证自动恢复。
提交者 2026-10-18 的原库候选验收不覆盖这次 TextureView 改动；本轮只运行 CI，无新的实机结果。
当前修复详情见 [PR #108](https://github.com/Weiss-UltimateSavior/Tyranor-Next/pull/108)；此前窗口报告以其固定 head 为历史范围。

## 关闭滤镜的原版路径

启动前仅在生效开关打开且链含有效节点时选择滤镜路径。关闭、空链或无效链恢复上游
SurfaceView + 主线程同步 JNI + Choreographer：surfaceCreated 同步 create/setSurface，
surfaceChanged 同步 resize，surfaceDestroyed 仅停止步进并保留 VM，Activity 销毁才 destroy。
首个正常 step 后隐藏加载层；直接输入使用原始窗口坐标，不经过舞台缩放换算。

该分支不创建宿主 GLES、TextureView、私有 producer、滤镜工作线程或舞台配置读取任务。
原有引擎创建中的资源/密钥处理以及标题回写仍由上游逻辑完成；不添加格式解析或显示拷贝。
同步 native 调用仍可能阻塞主线程，这是保留的上游行为。

两个模式只共享小型宿主接口与进程级原生实例准入，不复制 Activity，不在运行期间切换线程。
旧异步 owner 尚未销毁或永久阻塞时，关闭滤镜的新启动也不能绕过全局单实例限制。
消息框统一异步投递并核验 owner/句柄，以免 UI 同步 native 回调中重入或回应已释放实例。

## 格式参考与许可证

配置选择/格式参考固定 `xmoezzz/siglus_rs` 提交
`5f358ef1360b0439e92aed2b749e8f25d8721954` 的 `resource.rs`、`host.rs` 和 `siglus_assets`。
Java 格式读取器独立实现；完整 GAMEEXE 固定 XOR 表来自其 `keys.rs`，独立文件保留 MPL-2.0
署名及来源，完整许可放在 `engine/src/main/assets/siglus-stage-size/LICENSE.MPL-2.0.txt`。
未引入新的原生辅助库、密钥破解工具或新增下载依赖。
