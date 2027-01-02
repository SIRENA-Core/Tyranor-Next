# mkxp-z 内置引擎接入方案：替换 JoiPlay RPGM，拆分 RGSS 与 MV/MZ 设置

> 状态：**开发分支已接入内置宿主，未完成发布验收**。下一步见[第二阶段集成与验收](superpowers/plans/2026-12-28-mkxp-integration.md)，历史证据见[第一阶段清单](superpowers/plans/2026-12-26-mkxp-z.md)。本文描述目标行为；现行行为以 [SPEC.md](../SPEC.md)、[ARCHITECTURE.md](../ARCHITECTURE.md) 与代码为准。
>
> **2026-12-26 路线收敛：直接基于上游 mkxp-z 自研 Android 移植。** 只做**内置 `.so`**；不采用任何社区 Android 移植的源码、构建脚本或产物，不做独立宿主 APK、第三方 APK 运行时模块（Plugin）或外置模块。彻底移除 Tyranor 对 JoiPlay RPGM 的启动、安装和设置依赖，不卸载用户设备上的 APK，不删除用户数据；其他外置模块不变。
>
> 调研基线（2026-12-26）：上游 `mkxp-z/mkxp-z` 的 `dev` 为 `a8f9d9ee331034b7778d0f6c3a5603de8b87388f`（2026-11-22）；本仓库 `mkxp-z` 分支为 `9562e33e3`（2026-12-20，落后组织 `main`）。
>
> 参考：[ADR 0002：预构建原生库与源码归属](adr/0002-prebuilt-engine-libs-source-in-fork.md)、[FVP 引擎接入方案](FVP引擎接入方案.md)、[CMVS 引擎接入方案](CMVS-cmvs-rs引擎接入方案.md)、[统一引擎宿主启动加载界面实施计划](统一引擎宿主启动加载界面实施计划.md)。

## 1. 结论摘要

- **直接从上游建 fork。** fork [mkxp-z/mkxp-z](https://github.com/mkxp-z/mkxp-z) 的 `dev` 到我们自己的公开仓库，固定基线 `a8f9d9ee`，在独立分支上自己写 Android 构建、平台层/JNI、宿主适配和运行资产打包；不再以社区移植为起点。
- **最终进入主 App 的是我们构建的原生库与资产，不是某个现成 APK。** 原生库独立编译后以预构建 `.so` 入库，通过 `mkxp` Runtime Pack 随主 APK 分发。
- **主仓走内置引擎路径。** 新增独立内置 `EngineType`、`engine` 模块下的 `:mkxp` 独立进程宿主和启动链路；不注册到 `ExternalEngineModuleRegistry`，不经过 `ExternalEngineLauncher`，不涉及外置包名或 Intent 协议。
- **工作量比套现成移植大。** 上游没有 Android 宿主工程；Meson 依赖树、MRI Ruby、SDL2/OpenAL/OpenSSL 等全部要由我们完成 Android 交叉构建与平台适配。M0 必须让原创 RGSS 工程在 Android 上产生有效游戏帧、响应输入、退出并能再次启动，再进入主仓集成。

## 2. 上游现状与自研 Android 移植范围

### 2.1 上游 mkxp-z 现状

| 项目 | 事实 |
| --- | --- |
| 定位 | MKXP 的大型分支，用 MRI Ruby 运行 RGSS 脚本，覆盖 RPG Maker XP / VX / VX Ace（RGSS1/2/3） |
| 官方平台 | README 声明 Windows、Linux、macOS；没有 Android 宿主工程、Gradle 工程或 Android 发布目标 |
| 上游请求 | [issue #380「Make file for Android」](https://github.com/mkxp-z/mkxp-z/issues/380) 已以 `not planned` 关闭；Android 支持需要我们自建 |
| 构建 | Meson（`project version 2.4.2`，C++14）；桌面产物 `mkxp-z.<cpu>` 可执行文件，安装 `scripts/`、`mkxp.json` 与随附 Ruby 标准库；不是现成的 Android `.so` |
| 源码中的 Android 痕迹 | 仅有零散条件分支：`meson.build` 对 `host_system == 'android'` 默认 GLES、`src/meson.build` 对 Android 调整依赖覆盖、`debugwriter.h` 使用 `__android_log_write`、`sdl-util.h` 注释提到 Android。**这些不等于已有 Android 构建或可用宿主** |
| 依赖规模 | 默认或按选项启用 Ruby 3.1、SDL2、SDL2_image、SDL2_ttf、SDL2_sound、OpenAL、pixman、FreeType、OpenSSL、PhysFS、uchardet、Ogg/Vorbis/Theora、FluidSynth、libffi、libyaml、zlib、libiconv，以及 Linux/桌面音频后端、ANGLE 等 |
| 许可证 | GPL-2.0-or-later；默认启用 OpenSSL 的产物按 GPL-3.0 处理。与本仓库 GPL-3.0-or-later 兼容，但发行时必须提供对应源码、补丁与声明 |

### 2.2 需要自己写的 Android 部分

| 层 | 上游现状 | 本方案要补的内容 |
| --- | --- | --- |
| 构建 | Meson 以桌面为目标，依赖通过 wrap/系统库解析 | Android cross file、NDK 工具链、禁用桌面后端、依赖 Android 编译、shared library 产物与 strip/对齐 |
| 入口与生命周期 | `main.cpp` 以桌面可执行程序入口运行；没有 Activity/JNI 入口 | 把初始化与主循环抽成可被 Android 宿主驱动的 native 入口；暂停/恢复、退出、前后台、Surface 生命周期 |
| Java 宿主 | 无 | 主仓 `engine` 模块新增 `MkxpActivity`（Java/Kotlin）与 `:mkxp` 进程；使用独立版本的 SDL2 官方 Android 后端，不复制社区 mkxp 移植代码 |
| JNI 契约 | 无 | 自定 `com.core.mkxp` 宿主契约：游戏目录、配置文件、按键/触摸、首帧通知、错误/退出回调等 |
| 运行资产 | 桌面安装 `scripts/`、Ruby 标准库、`mkxp.json`、shader 等 | 打包到 APK/引擎资产目录，启动前准备或解压到私有目录，不依赖桌面路径 |
| 输入/显示 | SDL2 桌面窗口；GLES 仅是条件默认值 | Android Surface、触摸/手柄事件接入 Tyranor 输入体系、首帧与启动遮罩协议、方向锁定 |
| 存储 | 桌面文件系统 | 原目录只读、每游戏私有写入覆盖层；SAF 不能直接当作普通文件路径 |

**边界：** 社区 Android 移植（如 `mkxp-z-android`、`mkxp-z-android-reworked`）不进入基线、不复制其源码/补丁/`Makefile`，也不拿来当最终产物。SDL2、MRI Ruby、OpenAL 等上游依赖自身的 Android 支持可以使用。

## 3. 用户看到的变化

| 引擎管理入口 | 识别与启动 | 设置归属 |
| --- | --- | --- |
| RPG Maker MV / MZ | 仍由现有 Web 宿主区分 MV、MZ | 一个 Web 设置页，保留两个版本选择与现有 Web 行为 |
| mkxp-z（XP / VX / VX Ace） | `MKXP_Z` → 内置 `:mkxp`，按游戏选择 RGSS1/2/3 | 独立全局页和单游戏内容，RTP 归这里 |
| EasyRPG（2000 / 2003） | 保持现有外置宿主、识别顺序和安装状态判断 | 保持现有入口和能力，不新增空设置页 |

**替换而非并存。** 无论是否安装 JoiPlay RPGM，RGSS 游戏都只走内置；不提供新旧播放器选择、自动回退或安装引导。移植完成前不发布半切换版本。旧游戏原地升级，不要求用户删除游戏或重新扫描。外置 APK 私有存档不可自动读取时说明如何从原应用导出；不要先卸载原应用。

**两张设置页，不是同页分组或标签。** 允许复用导航壳和公共控件，不允许共用页面身份、草稿、重置范围或启动参数。游戏详情只打开所属设置，书内设置仍是书页。Web 原有与 Tyrano 共享的全局键保持原语义，不复制给 mkxp-z。未接通的能力不显示开关。字段和回归点见执行清单。

**一期边界。** 仅 arm64-v8a、API 26 起。交付默认写入覆盖层、重启读档与旧档衔接；不要求直写模式、WebDAV、滤镜、任意 Windows 扩展、商业游戏全量兼容或多 Ruby 切换。禁止把素材、商业字体或用户存档提交入库。

## 4. 原生移植与宿主

### 4.1 fork 与源码归属

- 在组织下创建公开 fork（暂名 `SIRENA-Core/Tyranor-Next-mkxp`），从上游 `mkxp-z/mkxp-z@a8f9d9ee` 派生；长期分支（暂名 `tyranor-android`）承载 Android 移植，每个随包版本打固定 tag。
- 上游 `dev` 保持只读同步来源，不设置自动 rebase。未来合并上游先单独提交上游基线/冲突解决，再叠加 Android 补丁；补丁尽量模块化，清楚标出改了哪些上游文件及原因。
- Android 平台代码放在 fork 的独立目录（如 `android/`）：构建定义、JNI 导出、Android 入口适配、必要的平台补丁；上游 `src/` 只做不可避免的钩子修改（初始化入口、首帧/暂停恢复、事件/日志等）。
- fork 保留上游 `COPYING`/许可证与我们的构建脚本；不复用任何社区移植的源码或签名密钥。主仓只保存预构建产物、provenance 与许可证声明，不把整套源码塞进主仓。

### 4.2 构建路线（以上游 Meson 为主）

- **优先沿用上游 Meson**：新增我们的 Android cross file/工具链包装（NDK clang、`aarch64-linux-android26`、pkg-config/cross 路径隔离、CMake toolchain 等），让上游源码改动最小；只有某个依赖在交叉环境确实走不通时，才做局部补丁或自有的限定构建入口，不推倒重写成另一套长期分叉的构建系统。
- **构建范围分期**：M0 先打通能产出可加载 arm64 原生库的最小集合，再逐项启用依赖并记录每项的实际选项。桌面专属后端（ALSA/Pulse/JACK/PipeWire/Wayland/X11/D-Bus/ANGLE 等）关闭；核心必需依赖（SDL2、MRI Ruby、OpenAL、pixman、FreeType、zlib、libiconv、PhysFS、uchardet、Ogg/Vorbis/Theora、SDL2_image/ttf/sound 等）按实际启动与游戏需要启用。OpenSSL 等可选特性的取舍以 M0 结果和许可证/功能需求为准并写入记录。
- **目标**：只构建 `arm64-v8a`、Android API 26。NDK 先按项目当前的 `30.0.16248370` 验证；若上游/依赖存在硬阻塞，固定并记录可工作的 NDK 版本，不默认兼容旧工具链。
- **产物形态由 M0 决定**：目标是拿到 `libmkxp-z.so` 以及实际依赖的共享库（也可能包含内嵌静态链接的 Ruby；SDL2 固定独立维护，是否将 Ruby 等静态链接按依赖和许可实测决定，不沿用任何社区移植的库清单）。
- 每个产物统一 strip，验证 16 KB ELF 段对齐；记录 SHA-256、大小、`DT_NEEDED`、导出符号、SONAME，构建在固定 Linux/Docker 环境完成，Windows 只消费产物。产物源入口沿用主仓 `engine/src/main/jniLibs/arm64-v8a/` 与 provenance 机制。
- 若主仓需要薄加载/桥接库，放 `engine/src/main/cpp` 由现有 CMake/NDK 构建并同样记录；不要为加载预编译 `.so` 改主工程工具链。

### 4.3 Ruby、SDL 与 JNI

- **一个构建只链接一套 MRI。** [上游配置](https://github.com/mkxp-z/mkxp-z/blob/a8f9d9ee/meson_options.txt#L1)默认 `mri_version=3.1`，这是验证起点，不是已通过验证的发布版本。RGSS1/2/3 是接口模式，不是三套解释器。按游戏元数据选择，冲突时不写回猜测；先利用上游自动判断，失败给出可操作提示。必要兼容脚本由随包 `preloadScript` 挂入，按行为回归。
- **专用 SDL2。** 从同一 SDL2 版本构建 Java 后端和 native；独立 Java 命名空间（建议 `org.libsdl.mkxp`）、JNI 注册、SONAME、依赖引用和加载路径。不得替换 ONS 的 `org.libsdl.app` / `libSDL2.so` 或 xsystem 的 `org.libsdl.app32` / `libSDL2x.so`。复用 Tyranor 控件，不复用不匹配的 SDL 二进制。
- **保留上游主循环。** `engine` 的 `com.core.mkxp.MkxpActivity` 接收 `LaunchContract`，只向 fork 传规范化路径、RGSS 模式、受管配置与会话标识。由 SDL 驱动窗口、输入与生命周期；不要再由 Java 逐帧驱动 Ruby。native 回传首帧、类型化故障和退出；用会话与 Surface 代际过滤迟到回调。每次运行使用干净 VM；先停止写入、刷盘、结束计时、释放资源，再结束专用会话。
- **统一宿主行为。** 非导出 `:mkxp`，启动前锁定横屏方向；`EngineStartupOverlay` 从可绘制时覆盖，当前输出代际首次成功提交有效游戏帧才 `reveal()`（黑帧有效，单纯清屏、初始化、超时均不算）。前台有焦点且无阻塞弹窗累计 120 秒仍无帧则 `fail()`；恢复不重播，销毁 `dispose()`。集成 `InputRemapController`、`SdlMessageBox` / `KrDialogStyle`、诊断及游玩时长。详见 [SPEC](../SPEC.md#内置引擎宿主启动加载)。

### 4.4 分发与安全边界

`app/build.gradle.kts` 的 `bundledEngineRuntimePacks` 与 `NativeRuntimePack.PACK_MKXP` 同步声明 `mkxp`，只装 `.so`；主进程 `ensure`，宿主 `libraryPath` 按绝对路径加载。现有分片最多 32 项，不能把 Ruby 标准库散文件塞进去。运行数据在 `engine/src/main/assets/mkxp/` 单独打包，按版本校验、暂存、原子发布；内核与资源清单不匹配就停止。升级清理不得触碰用户写入层。

普通私有进程与主 App 默认同 UID，保护的是崩溃和运行状态，不是独立权限沙箱。覆盖层只约束已接管的文件操作。宿主只提供当前游戏、受管 RTP/字体、运行资源与本游戏写入目录；配置白名单，不向脚本提供账号接口，不从游戏目录加载任意原生扩展，不默认引入非必要网络、命令执行能力。记录实际可用能力并提示仅运行可信游戏；不能承诺绝对隔离。

## 5. 写入覆盖层：原目录不改，游戏仍使用原文件名

| 区域 | 用途 | 生命周期 |
| --- | --- | --- |
| 下层 | 游戏原始目录或已验证的只读镜像，含可读历史存档 | 不因启动、更新、重置设置或清理缓存而被改写 |
| 上层 | 每游戏持久化的新增和修改文件，保留相对路径 | 稳定游戏标识绑定；不得按标题、RGSS 版本、运行库版本分目录 |
| 元数据 | 删除标记、事务状态、格式版本，游戏不可枚举 | 与上层一致恢复；不能混入游戏文件列表 |
| 运行资源 | Ruby、脚本、字体、RTP 等只读输入 | 独立升级，不参与用户数据备份 |

1. **读和查询**：按同一规范路径查找上层、有效删除标记、下层；父目录被删除时不能重新显示下层原有的子文件和子目录。`exist?`、大小、时间及列表与打开结果一致。枚举合并去重，隐藏内部元数据。保留原有归档和 RTP 读取语义。
2. **写**：新建、截断只写上层；追加、读写打开等需保留原内容时先完整复制到同卷临时文件，再原子发布。空间不足、权限失效或复制失败不能回写原目录、丢旧档或假报成功。
3. **删和重命名**：删掉有下层来源的文件时持久化删除标记；重建清除相应标记，目录重建不复活旧子项。重命名处理源隐藏、目标替换及临时存档换名。跨多个文件和标记的操作用可恢复事务，重启后只能看到完整旧状态或新状态。
4. **覆盖范围**：[上游 `save_data`](https://github.com/mkxp-z/mkxp-z/blob/a8f9d9ee/binding/filesystem-binding.cpp#L201-L205) 直接用 Ruby 文件接口，而 `load_data` 经引擎文件系统。两者、Ruby `File` / `IO` / `Dir` 以及实际启用的原生写入口必须共用解析规则。不能只配 `dataPathApp`、改工作目录或按扩展名匹配。详细测试见执行清单。
5. **数据管理**：保留原目录可读旧档，上层同名优先；用户主动导入前预览冲突并备份，不在每次启动时复制。覆盖数据还含配置和缓存，不能直接当成纯存档参与同步。禁止运行中并发恢复或删除。查不到旧档时说明来源与限制，不显示迁移成功。

## 6. 实施顺序和发布条件

1. **M0，fork 自证可运行**：固定依赖和源码；MRI、SDL/GLES、音频与一个原创 RGSS 工程在 arm64 Android 上跑通。只加载库不及格。
2. **M1，文件系统与内置宿主**：实现覆盖层和恢复测试，接入双包资源、宿主、输入、首帧、诊断；隔离安装验证三代工程及旧档，未过不得切换生产路由。
3. **M2，应用切换**：先补旧数据读取、RTP 和设置测试，再拆分页面、迁移记录、切换扫描与启动，同一发布移除 JoiPlay RPGM。无双路由过渡版。
4. **M3，验收**：全新安装和保留数据升级都通过；验证设置互不污染、存档重启和故障恢复、其他引擎不回归。未过则暂缓发布，不清库、不降级覆盖用户数据。

本方案不更新现行功能声明。实现时按实际通过范围更新 `SPEC.md`、`ARCHITECTURE.md`、`CONTEXT.md`、README、CHANGELOG、许可证和来源记录。任务、文件、命令和验收证据见[执行清单](superpowers/plans/2026-12-26-mkxp-z.md)。
