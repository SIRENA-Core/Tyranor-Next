# mkxp-z 第二阶段：合并工作分支、交付可回退的内核更新

**目标**：用一次真实的原生修复验证：开发分支推送 → Actions 生成可追踪产物 → 不重装 APK 切换测试内核 → 旧存档能继续读取 → 还原内置内核。完成后再集中修游戏兼容性。启动崩溃、丢档、输入失效不等下一阶段。

**范围**：两仓独立迭代；不改分支保护，不自动合入正式分支，不把 `latest` 作为普通 Gradle 输入。沿用 [接入设计](../../mkxp-z内置引擎接入方案.md)、[设置映射](../../mkxp-z设置映射.md)；[第一阶段清单](2026-12-26-mkxp-z.md) 保留历史证据，未验项不视为完成。以下 Git 引用是 2026-12-28 快照，执行前重新 fetch。

## 1. 两个同名功能分支分别归位（P0）

| 仓库 | 已有兼容版本提交 | 目标工作分支 | 核实结果 |
| --- | --- | --- | --- |
| `point-zip/Tyranor-Next` | `origin/feat/mkxp-kernel-compat-v1` · `3597c169d` | 本地 `mkxp-z` → 远端 `origin/mkxp-z` | 本地已包含；远端 `a25a93e86` 尚未包含，不可强推 |
| `SIRENA-Core/Tyranor-Next-mkxp` | `public/feat/mkxp-kernel-compat-v1` · `a37f9b70` | `public/tyn-dev` | 已快进并随 `fe09dfd7` 推送；无需重复 cherry-pick。`tyn` 不动 |

- [x] 引擎仓用 `git merge-base --is-ancestor a37f9b70 public/tyn-dev` 检查祖先关系；主仓本地 `git merge --ff-only origin/feat/mkxp-kernel-compat-v1` 已是最新。两份功能分支先留作恢复点。
- [x] 2026-12-29 执行并完成：`origin/mkxp-z@a25a93e86` 仍为 `sirena/main` 祖先；独立工作树 `../Tyranor-Next-mkxp-integration`（分支 `integration/mkxp-main`）先合 `sirena/main@e2a57553c`（提交 `32b0998db`），再合入最新 `sirena/main@22de7b22c`（提交 `5044e1d14`，含 OCS2 版本标题、单游戏设置保存修复、CMVS 散装布局、已测试名单）。本地 `mkxp-z@3597c169d` 与两版 `sirena/main` 均为集成提交祖先。未提交的 `docs/README.md`、`docs/mkxp-z内置引擎接入方案.md` 与第二阶段计划已作为 `6292f1580` 带入。

```bash
git status --short --branch
git fetch origin mkxp-z feat/mkxp-kernel-compat-v1
git fetch sirena main
git merge-base --is-ancestor origin/mkxp-z sirena/main
git merge-tree --write-tree --name-only --no-messages mkxp-z sirena/main
```

- [x] 已按独立工作树完成集成；冲突 18 个文件全部按职责解决：构建与 `NativeRuntimePack` 保留组织版 `krkrwgpu3`/`ocs2` 分片并加入 `mkxp` 三库（各分片各自携带 `libc++_shared.so`，不跨包去重），`engine-integration.json` 与 `VerifyEngineIntegration` 纳入 `MKXP_Z`；mkxp-z 改走 `BuiltinEngineAdapter`（`MkxpAdapter.kt`）接入 `BuiltinEngineRegistry` 与 `BuiltinLaunchCoordinator`；`EngineLauncher` 保留外置/内置分流与 `applyPlayerPresentation`；`GameLibraryRepository` 同时保留档案与旧 RGSS 迁移；`PerGameSettingsScreen` 保留 mkxp-z 独立设置与旧档导入并接入 `PerGameOverrideSave.mkxpOverrideWrites`；文档（README/SPEC/CONTEXT/ARCHITECTURE/CHANGELOG/THIRD_PARTY_NOTICES/docs/README）合并并同步。

```bash
git worktree add -b integration/mkxp-main ../Tyranor-Next-mkxp-integration mkxp-z
git -C ../Tyranor-Next-mkxp-integration merge --no-ff --no-commit sirena/main
git -C ../Tyranor-Next-mkxp-integration diff --name-only --diff-filter=U
```

- [x] 已按职责解决，未整文件选 ours/theirs。CI 保留 SystemNNN、mkxp-z provenance 与组织新增的 OCS2/CMVS/Ethornell 检查。`libc++_shared.so` 归属已核对：`mkxp` 与 `ocs2` 分片各自独立解压，不按文件名跨包去重。
- [x] 已合并新增引擎的穷尽分支，保留旧 `RPGMAKER` 解码、按 URI 原地迁移与 `MKXP_Z` 内置分流；`EngineScanner.mergeScannedGame` 保留旧 RGSS 外置别名作为元数据提示；`RpgMakerExternalEngineModule.kt` 已删除且无外置启动/包查询/安装提示。
- [x] 已保留 MV/MZ、mkxp-z 独立页面与 EasyRPG 原行为；UI/Core 滤镜族、Manifest 查询测试与三语文案核对通过。已清理三语 RTP 提示中「不需要安装外置模块」等旧文案、`MkxpRuntimeEnvironment` 对已删除类的注释引用，并更新 `ARCHITECTURE.md`、`SPEC.md`、`docs/应用持久化数据清单.md`。
- [ ] 通过第 5 节后提交集成分支，重新 fetch，确认 `origin/mkxp-z`、`3597c169d`、选定组织基线均是集成提交的祖先。经授权将集成分支推到个人仓，PR 目标 **`point-zip:mkxp-z`**，保留 merge 历史；不要误投组织 `main`。合入后本地 `mkxp-z` 只快进 `origin/mkxp-z`。两仓远端分别验祖先关系后才考虑清理临时分支。（2026-12-29 进度：`git push origin integration/mkxp-main:refs/heads/mkxp-z` 已 fast-forward 推送 `a25a93e86..bb14b1825` 至个人仓 `point-zip:mkxp-z`，保留 merge 历史；本地主工作区 `mkxp-z` 仍停在 `3597c169d` 且保留未提交文档改动，未强切。）

## 2. 云端构建可复现（P0，可与主仓集成并行）

- [x] `tyn-dev` 已触发[首次开发构建](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52315933990)。宿主检查通过，原生构建因 `fluidsynth-android-pic.patch` 区块头行数错误失败。`b2e1586c` 修正后触发[第二轮](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52316810894)。第二轮宿主检查通过，原生配置在 `src/CMakeLists.txt:106` 对不存在的 `libfluidsynth-OBJ` 调用 `target_compile_options` 失败。`29d2d429` 按 FluidSynth 2.5.7 实际上下文重新定位 PIC 选项，并修正 SDL_ttf 补丁行数；[第三轮构建](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52320983691)须确认全新依赖解包后从补丁应用进入编译和链接，不以 87 份补丁语法通过代替构建。
- [x] [第三轮](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52320983691) 云端构建成功，已下载 [Artifact 18061706233](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52320983691/artifacts/18061706233)（临时保留 14 天），核对 GitHub 整包摘要、6 项 SHA256SUMS、提交和兼容版本 `1/1/1`。主库 21,395,416 字节、SDL 2,351,992 字节，均与主仓当前库哈希不同，仅 libc++ 一致。**本次不直接替换主仓 `.so`。**
- [ ] 清缓存重建一次并比较输出，确认差异来自源码、工具链或构建路径；保留实际构建命令和符号。
- [ ] 下载对应 SHA 的 Artifact，核对 `SHA256SUMS`、`manifest.json`、三库 SHA/大小、完整提交及兼容三元组。对照主仓实际依赖：本地 Meson 收集的 SDL 与现存 APK 库大小不同，不凭同名判定可互换。保留符号与 ELF 记录，核实源码包可重建。不要用引擎仓精简 manifest 直接替换主仓完整 provenance。
- [ ] 正式发布只经同仓 `tyn-dev → tyn` PR。合入会触发正式 Release，须明确授权并完成设备验收，不能为了试跑工作流提前合入。核对 Release 的 `sourceCommit` 为最终合并提交，不是 PR 测试提交；不同字节重新验证，正式标签不可覆盖。`dev` 保留上游用途。

## 3. 主仓先支持可回退的单库更新（P0）

- [ ] **先验证三库不会混用**。组织 `e2a57553c` 已加入 OCS2 双库更新。对照 `core/engine/ocs2/Ocs2KernelManager.kt`、`com/core/nativeplugin/Ocs2KernelStore.kt` 的锁、摘要、取消回滚和 `NativeRuntimePack` 的成组路径解析。OCS2 的 `libc++_shared.so` 从 `fetchOcs2Runtime` 取得；mkxp 使用自己的来源。解包两个分片分别验 SHA，交替启动两引擎；禁止全局按文件名去重或把其中一份替给另一份。
- [ ] **先本地测试，再在线**。参考组织主仓 `KrkrWgpu3KernelManager`、`KrkrWgpu3KernelStore`、`NativeRuntimePack.ensure/libraryPath`，只提取确认能共享的下载、校验和切换逻辑，不改 KRKR 现有产品语义。只更新 `libmkxp-z.so`，SDL、libc++、Ruby 数据仍随 APK；需更新其他组件的版本走新 APK。
- [ ] 构建身份与兼容版本分开。`hostApiVersion`、`runtimeDataVersion`、`overlayFormatVersion` 当前都必须是整数 `1`。版本相同仍要校验可信清单、主库摘要、ABI、最低 API、SONAME、JNI 导出、`DT_NEEDED` 和随包依赖兼容性。首次先要求依赖摘要匹配，差异经联调确认后才允许明确的兼容组合。缺可信来源的裸 `.so` 不作为正式入口，开发导入只在隔离调试包中试验。
- [x] 修正 `MkxpRuntimeDataInstaller` 只接受内置主库哈希的限制：内置路径仍绑定随包摘要；候选库须匹配已验证的候选摘要和兼容声明。继续逐文件验证 APK 运行资源，不放宽现有哈希校验。用同版本不同 SHA、摘要错误、字符串版本、过新接口、覆盖层格式不兼容分别写回归。（2026-12-29：新增 `MkxpKernelStore` 与 `MkxpRuntimeInfo` 生成任务；`MkxpRuntimeDataInstaller.install` 支持 `kernelFile = null` + `expectedBundledKernelSha256` 仅用于已由 `MkxpKernelStore` 校验的候选主库，缓存命中与逐文件哈希不放宽；`MkxpRuntimeDataTest` 新增候选主库回归；`MkxpKernelManagerTest` 覆盖字符串版本、过新接口、覆盖层格式与依赖不匹配。）
- [ ] 下载至应用私有暂存区，校验完成才原子发布到不可变版本目录。一次启动固定一个版本，主进程与 `:mkxp` 核对同一个身份。正在运行不替换已加载库；退出后下次新会话生效。取消、断网、低空间、损坏不改变当前版本，恢复内置不联网、不动存档。首启失败要可恢复，不把用户正常退出当崩溃。（2026-12-29 进度：`MkxpKernelStore` 已实现不可变 `versions/<tag>/` 与原子 `active.json`、运行库锁、损坏回退内置、取消/摘要失败保留旧激活；`NativeRuntimePack` 已接入 `PACK_MKXP` 下载内核解析与 `MkxpRuntimeInfo` 摘要；`MkxpKernelManager` 已实现最近三个正式版本、下载进度/取消、兼容校验与隔离调试包本地导入。尚缺：真机验证运行中切换不替换已加载库、首启失败恢复与跨进程身份回执。）
- [ ] 在 mkxp-z 全局设置、操作抽屉和书页显示来源、当前版本、最近三个兼容正式版本和还原入口。不展示开发 Artifact。完成 A 内置 → B 候选 → 还原 A，记录每次实际加载 SHA；B 运行中选择 A 不影响本次会话。发布前核查各分发渠道对动态代码更新的限制。（2026-12-29 进度：`MkxpKernelScreen`/`MkxpKernelActivity`/`MkxpKernelDialog` 与 `rememberMkxpKernelUpdate` 已接入 mkxp-z 全局设置、操作抽屉、翻开的书；仅列正式 Release、按契约与 SDL2/libc++ 依赖筛选兼容版本；本地导入仅隔离 Debug 包可见。A→B→还原 A 的真机记录未完成。）

## 4. 存档与游戏兼容（P0 数据安全，P1 扩样本）

- [ ] XP、VX、VX Ace 各一份合法真实工程，逐项验证标题、地图、字体、RTP、音频、按键、前后台、保存、退出、重启读取。A 存档 → B 读档再保存 → A 恢复后读档；删除不复活、下层哈希不变、同名不同 URI 不串档。夹具只证明对应接口，不能替代真实工程。
- [ ] 旧版同签名隔离 APK 保留数据升级两次，重扫不重复、设置不串页、RTP 仍可读、外置应用私有档通过用户选择导入。测试覆盖冲突、取消、进程中断和空间不足，保证旧档可恢复。统一备份/恢复须保留删除标记语义，不能把整个缓存当作存档同步。
- [ ] 合格后扩到每代至少三个样本，按实际故障优先级修复 Ruby 语义、Win32API、图块和音频。普通渲染修复不改兼容版本；破坏 JNI、运行资源或持久格式的变更必须先改契约和迁移测试，再更新 APK。

### 2026-12-29 阶段记录（integration/mkxp-main）

- 已合入 `sirena/main@22de7b22c`（`32b0998db`、`5044e1d14`），并已 fast-forward 推送个人仓 `point-zip:mkxp-z` 至 `2a103b235`，本地主仓 `mkxp-z` 同步。未改动 `sirena` 或引擎仓 `tyn`。
- 新增提交：
  - `99e40bfea feat(mkxp): 接入覆盖层统一存档管理与数据安全语义`：`MkxpOverlaySaveStore` 解析/序列化原生 `meta/state`（UTF-8 百分号编码 whiteout/opaque）、合并枚举 upper/lower 存档、导出/导入携带 `.tyranor-mkxp-overlay.json` 删除语义、staging+backup 事务、保留非存档上层文件、修复旧版仅 upper 覆盖层布局；`GameSaveManager`/`SaveSyncEnvironment`/`SaveSyncRuntime`/`SaveSyncService`/存档门禁/游戏档案搬运/书页与抽屉入口/旧档导入统一走覆盖层；`MkxpOverlaySaveStoreTest` 16 项回归。
  - `c4d73e327 fix(mkxp): 修正宿主启动失败时长、库加载弹窗与输入坐标`：`PrefsRenameMigration` 先于旧 mkxp 设置迁移；启动失败停止游玩时长；SDL 库加载失败走可覆写钩子统一由启动遮罩呈现；统一 `maybeResumeEngine` 恢复路径；`onNewIntent` 更新同游戏 Intent；物理触摸/鼠标坐标映射到 Surface 逻辑像素；按键层未命中指针转发为 SDL 触摸事件。
  - `e0286ea12 fix(mkxp): 加固内核切换锁、启动身份绑定与清单校验`：修复 `NativeRuntimePack.ensure(PACK_MKXP)` 同锁重入；安装/激活全程持运行库锁、唯一备份名、Windows 只读清理、`active.json` fsync 与损坏清理、`useBundled` 内置态视为成功；启动准备锁内快照并校验内置主库，Intent 传递期望主库 SHA-256、宿主锁内核对同一身份并预加载 libc++；清单严格校验 schema/abi/api/三库唯一与大小、下载校验 `SHA256SUMS`、在线候选排除 local 标签并保留 20 个候选回补、取消重试、本地导入错误映射与大小上限、2 倍低空间预检、旧版本清理。
  - `2a103b235 fix(mkxp): 新导入字体落应用私有目录，避免取消草稿遗留共享孤儿文件`。
- 引擎仓 `tyn-dev@9a5265d0 fix(ci): 加固产物 ELF 校验、发布条件与可复现性`：`verify-artifacts.sh` 校验 ELF64/AArch64/DYN、精确 16KB LOAD 对齐与同余、Android API note、DT_NEEDED 白名单及 `libc++_shared.so`；`collect-artifacts.sh` 强制 libc++ 校验并按宿主推导 sysroot、stripped 复验、staging 整体替换、去掉吞错；`package.sh`/`write-artifact-manifest.py` 校验 schema/abi/api/契约三元组/证据文件、原子写 manifest、源码归档写入 `SOURCE_COMMIT`；`android-release.yml` 发布前复验三库并改 draft 上传后发布且不覆盖已有 Release；`android-dev.yml` 手动构建限定 `tyn-dev`；缓存 key 覆盖补丁；`build-android.sh` 校验 NDK 修订号且 `LOCAL_PREFIX` 改为显式 opt-in；wrapper 改用 `MKXP_LOCAL_PREFIX`；`subprojects/sdl2_image.wrap` 固定 commit `d3c6d5963dbe438bcae0e2b6f3d7cfea23d02829`。已推送 `public/tyn-dev`，待 Actions 重新验证。
- 验证（集成工作树，`--offline -x :engine:verifyGraphicsResources -x fetchOcs2Runtime -x fetchKrkrWgpu3Runtime` 因网络连接重置）：`:app:compileDebugKotlin`、`:engine:compileDebugKotlin` 通过；专项 JVM 回归通过：`MkxpOverlaySaveStoreTest`(16)、`MkxpKernelManagerTest`(7)、`MkxpLegacySaveImportTest`(10)、`MkxpRuntimeDataTest`(9)、`MkxpRuntimeEnvironmentStatusTest`(12)、`GameCardItemKeyTest`(5)、`RgssLegacyRecordTest`(11)、`MkxpKernelStoreTest`(9)、`Ocs2KernelStoreTest`(6)；`tools/mkxp/verify_provenance.py --ndk <NDK r30>` ELF 校验通过；四项 Python 边界检查通过；引擎仓 `android/tests/test_artifact_manifest.py` 2 项通过。
- 后续提交：
  - `c6ec3a0fd fix(mkxp): 已启动引擎统一走幂等恢复路径，避免未获焦点时误恢复`：`MkxpActivity.maybeResumeEngine()` 统一 `onWindowFocusChanged`/`onResume`/`onSurfaceCreated`/`maybeStartEngine` 路径，已启动后重复恢复为幂等 no-op；`onNewIntent` 同游戏更新 Intent、不同游戏保留当前会话。
  - `a086fc97e chore(engine): 为 xsystem4 着色器目录补充 -text 行尾属性`：主仓 7 个 `engine/src/main/assets/anime4k/*.glsl` 恢复 LF，`:engine:verifyGraphicsResources` 与 `buildSrc:graphicsResourcesRegression` 在集成工作树与主仓均通过。
  - `e0e7ece0b docs(mkxp): 记录第二阶段集成、存档管理与 CI 加固进展及未验项`。
  - `2a103b235` 之后：`cf62eb008 fix(mkxp): 字体来源分类识别私有导入目录`、`deabbc8c1 fix(mkxp): 移除字体来源分类中的不可达返回语句`（`MkxpRuntimeEnvironment.fontSource` 将 `files/mkxp_fonts/imported` 归为非旧路径用户导入，保留 `JoiPlay/fonts` 历史路径标记）。
- 引擎仓后续：`bc64deb5 fix(ci): 从临时目录追加 SOURCE_COMMIT 到源码归档`（修复 `tar: SOURCE_COMMIT: Cannot stat`）。Actions run [52515793189](https://github.com/SIRENA-Core/Tyranor-Next-mkxp/actions/runs/52515793189)（`tyn-dev@bc64deb5`）成功：`build / checks / host-checks` 与 `build / native` 均通过，Artifact 可下载。下载产物核对结果：`schema: 1`、`abi: arm64-v8a`、`api: 26`；`libmkxp-z.so` 21,395,416 字节 `82ca6036fdf8d50e07c6bdc4e19dc85bbe84c5e589f236681114dd89171beb24`；`libSDL2_mkxp.so` 2,351,992 字节 `47e32d1e303e34b3115c5a9169dc505fe9d188030a670f72ee839d283e35747a`；`libc++_shared.so` 9,485,032 字节 `7466ed097631a564ed6bff0b47768caa76bf03270d2047b5a65c03f497b824df`；`sourceCommit: bc64deb55f16471ced110b1cf5a11f9a221b4384`。`SHA256SUMS` 与三库一致；`mkxp-symbols.zip` 含未剥离两库及 evidence；`mkxp-source.tar.xz` 含 `mkxp-z/SOURCE_COMMIT`、`dependencies/packagecache/*`、`dependencies/sdl2_image/*`。**尚未替换主仓内置库/provenance**：云端 SDL2 来自 Meson 子项目，主仓 SDL2 来自独立 NDK 脚本，编译参数/导出符号/体积不同，须先真机验证，不能仅凭同名互换。
- 验证补充（集成工作树）：`Ocs2KernelStoreTest.mismatchDuringInstallRollsBackPreviousActivePair` 的 Windows 只读文件删除失败已用 `deleteForce` 修复，`Ocs2KernelStoreTest` 6 项通过；`:app:testDebugUnitTest --tests MkxpRuntimeEnvironmentStatusTest --tests MkxpOverlaySaveStoreTest` 28 项通过；`MkxpKernelManagerTest` 7、`MkxpKernelStoreTest` 9、`MkxpLegacySaveImportTest` 10、`MkxpRuntimeDataTest` 9、`GameCardItemKeyTest` 5、`RgssLegacyRecordTest` 11、`SaveLaunchAdmissionTest`/`SaveSyncRuntimePolicyTest`/`SaveDirectoryIdentityTest`/`SaveHostProbeTest`/`GameSaveRecoverySafetyTest`/`SaveAppDataCleanupTest`/`SavePathSafetyTest`/`SaveImportTransactionTest` 通过；`buildSrc:engineIntegrationRegression` 54 项通过；四项 JS harness 全部 PASS；四项 Python 检查通过；`tools/mkxp/verify_provenance.py --ndk <NDK r30>` 通过；引擎仓 `android/tests/test_artifact_manifest.py` 2 项通过。
- 未完成/未验：全量 `testDebugUnitTest` 与 `:app:lintDebug`/`:engine:lintDebug` 尚未在最终 HEAD 完整通过（离线 lint 无法解析 `com.android.tools.lint:lint-gradle:32.5.3`；非离线被 `:app:verifySiglusRuntimePackSources` 的 `build/siglus-runtime` 及 `fetchSystemNnnRuntime`/`verifySiglusRuntimePackContainer`/`compressFvpRuntimePack` 等运行库获取任务阻断）；正式 release workflow 未执行（须经同仓 `tyn-dev → tyn` PR 合并触发，不得直接推 `tyn`）；真机验收（A→B→还原 A 实际加载 SHA、运行中切换、首启失败恢复、覆盖层存读档/删除不复活/下层哈希不变、旧档导入与隔离包升级、RTP/字体/输入/宿主回归）仍待设备上线；独立复审新提交的 reviewer 多次因服务/网络失败未完成；RTP/字体与宿主/输入剩余缺陷只读补审（`00000008`）仍在进行。已知待确认项：`MkxpInputSink` 对 `SCROLL_UP/DOWN` 静默丢弃；物理手柄被 `InputRemapController` 消费后不直通 SDL 原生手柄；新导入私有字体 `files/mkxp_fonts/imported` 的路径解析与取消草稿遗留私有文件清理；本地导入契约不兼容的错误映射是否区分 `APP_UPDATE_REQUIRED`/`IMPORT_FAILED`；源码归档仍需手工还原 `dependencies/packagecache`/`dependencies/sdl2_image` 到 Meson 路径，未提供一键重建脚本，工具链未完全锁定，`mkxp-symbols.zip` 为未剥离完整库而非独立调试符号、无 build-id 对照。

### 2026-12-30 阶段记录（integration/mkxp-main）

- 新增提交（`dfb25d997`–`bfe98448f`，上一轮记录之后）：
  - `dfb25d997 fix(diagnostics): 诊断进程桶加入 mkxp 并同步清单断言`：`DiagnosticStore.PROCESSES` 加入 `mkxp`，`DiagnosticStoreTest` 的清单断言同步为 24 项。
  - `946386c6d fix(mkxp): 幂等暂停引擎、跟踪窗口焦点并保留同游戏重入的身份`：`MkxpActivity` 以 `windowFocused` 记录窗口焦点、`pauseEngineIfRunning()` 仅在 `RUNNING → PAUSED` 转换时调用 `nativePause()`；`onNewIntent` 经 `MkxpHostPolicy.sameGamePath` 按规范化路径判断同一游戏，重入时先把原会话的游玩时长与诊断身份转发到新 Intent 再替换，避免会话归属串到新启动。
  - `958e2a949 fix(mkxp): 虚拟按键透传去重、宿主动作回落与非法键映射清理`：`VirtualPadView` 仅在自身已接管手势（`ownsGesture`）时经 `onPointerPassThrough` 转发未命中按键层的指针，避免与框架分发重复；`InputRemapController.installNative` 在 `sink.performAction` 未处理时回落宿主动作（截屏等）；`MkxpInputSink` 去掉 `KEYCODE_AT → 2` 的错误映射，`SCROLL_UP/DOWN` 保持不注入（无鼠标滚轮 JNI 入口）；非编辑态重置布局落盘失败时恢复原布局。
  - `ec8e8271f fix(mkxp): 统一按 Windows 大小写不敏感语义启用路径缓存`：`MkxpManagedConfig` 对所有受管启动始终下发 `pathCache=true`，单游戏设置页移除关闭入口；旧 `rpg_path_cache` / `mkxp_path_cache` 键保留读取兼容。
  - `b840d15a9 feat(mkxp): RTP 迁入应用私有目录并增加空间预检与缺失提示`：
    - RTP 改为应用私有目录 `<externalFilesDir 或 filesDir>/mkxp_rtp/<RPGXP|RPGVX|RPGVXACE>/app`（通常即 `Android/data/<包名>/files/mkxp_rtp/<版本>/app`，外部存储不可用时退回 `filesDir`）；不再读写旧 `/sdcard/JoiPlay/RTP`，也不自动迁移旧目录文件；`MkxpLaunchPreparation` 按 `MkxpRgssVersion` 只挂载私有目录中匹配版本，`MkxpPreparedLaunch.rtpStatus` 携带对应版本状态。
    - zip 与目录树导入在写入前按目标文件系统 `StatFs` 可用空间预检：zip 读中央目录未压缩总量（不可 seek 时按压缩包大小 ×3 保守估算），目录树递归估算；不足返回 `RtpImportRejection.InsufficientSpace(requiredBytes, availableBytes)`，在创建临时目录之前拒绝并保持旧 RTP 与临时目录不动；写入期间按 16 MiB 间隔复查剩余空间。
    - 启动前对应版本 RTP 不是 `Imported` 时弹出确认弹窗 `MkxpMissingRtpDialog`（Compose 版与透明蹦床用挂起入口 `awaitMkxpMissingRtpChoice` 共用同一选择语义），`GameScreen` 的 `GameActions` 启动门与桌面快捷方式 `GameShortcutActivity` 均接入，提供「仍然启动」「去导入」（打开 mkxp-z 全局设置）与取消，取消 / 点遮罩 / 返回不启动。
    - 设置页对 `RtpStatus.NotImported` / `DirectoryMissing` 显示未导入提示；三语新增 `game_launch_mkxp_rtp_*`、`engine_settings_rpgm_rtp_not_imported_hint`、`engine_settings_rpgm_rtp_reject_insufficient_space` 文案，`engine_settings_rpgm_rtp_dir_missing_status` 改为「目录不存在」。
  - `d4ff5bbb8 feat(mkxp): 游戏与引擎页按 RGSS 版本显示完整 RPG Maker 名称`：
    - `EngineScanner` 读取 `Game.ini` 的 `[Game] Scripts=`（`MkxpRgssMode.decodeGameIni` / `parseGameScripts`：`.rvdata2` → RGSS3、`.rvdata` → RGSS2、其余 → RGSS1）并结合 `.rgss3a`/`.rgss2a`/`.rgssad` 归档与 `Data/*.rxdata|rvdata|rvdata2` 数据目录特征判定版本，产出 `ScanGame.detectedRgssVersion`（`EngineScanner.Detection.detectedRgssVersion`）；该字段随 `GameRecordCodec` 第 18 槽位写入 prefs 镜像（旧行缺省 null），重扫合并保留旧值。
    - Room schema v10：`MIGRATION_9_10` 为 `games` 与 `game_dossiers` 新增 `detected_rgss_version TEXT`，导出 `app/schemas/.../10.json`；`GameLibraryDatabaseMigrationTest` 与 `GameLibraryDatabaseDeviceMigrationTest` 同步覆盖。
    - `ScanGame.rgssVersionHint()` 优先用扫描值，缺失时回退 `launchTarget` 后缀（`.rgssad`/`.rgss2a`/`.rgss3a`）与旧别名（`internal.rpgmxp`/`internal.rpgmvx`/`internal.rpgmvxace`）；`gameEngineDisplayName` 让游戏页、首页快捷启动、书架 / 游戏盒、翻开的书、藏书阁、单游戏设置、存档管理、分享页与档案摘要把 RGSS 游戏显示为 `RPG Maker XP` / `RPG Maker VX` / `RPG Maker VX Ace`（未知版本回退 `RPG Maker XP/VX/VX Ace`）。
    - `EngineType.MKXP_Z` 与历史 `RPGMAKER` 的 `displayName` 改为 `RPG Maker XP/VX/VX Ace`；引擎页 `engineDisplayName` 对 RGSS 条目直接返回该名称，三语移除 `engine_settings_mkxp_z_subtitle`。
  - `bfe98448f fix(ui): 回退引擎页条目副标题布局，恢复紧凑卡片高度`：`EngineScreen.kt` 移除 `EngineRowCard` 的 `subtitle` 参数与 `engineSubtitleRes`，条目行高恢复固定 `60.dp`（不再用 `heightIn(min = 60.dp)` 随副标题撑高）。
- 本地工作区已有测试结果文件（未在最终 HEAD 重跑全量）：`app/build/test-results/testDebugUnitTest`（2026-12-30 15:49）中 `RgssVersionHintTest`(3)、`EngineScannerRpgMakerTest`(9)、`GameRecordCodecTest`(10)、`RgssLegacyRecordTest`(11)、`GameLibraryDatabaseMigrationTest`(4)、`GameTitlesTest`(7) 均 0 失败；`engine/build/test-results/testDebugUnitTest`（2026-12-29 21:04）中 `DiagnosticStoreTest`(7) 0 失败。
- 尚未完成 / 未验：
  - 手机离线，无法真机验收（A→B→还原 A 实际加载 SHA、运行中切换、首启失败恢复、覆盖层存读档 / 删除不复活 / 下层哈希不变、旧档导入与隔离包升级、RTP 私有目录与空间预检、字体导入、输入与宿主回归、Room v10 真机迁移）。
  - native `pathCache` 在 Android 真机 120s 超时未完成，待手机在线后排查。
  - 宿主生命周期剩余修复与字体孤儿清理仍在进行中。
  - 全量 `testDebugUnitTest` 与 `:app:lintDebug` / `:engine:lintDebug` 尚未在最终 HEAD 全量通过。
  - 正式 release workflow 未执行（须经同仓 `tyn-dev → tyn` PR 合并触发，不得直接推 `tyn`）。
  - 云端产物未替换主仓内置库与 provenance（云端 SDL2 与主仓来源不同，须先真机验证）。

### 2026-12-30 后续记录（宿主同步、字体清理与引擎页布局）

- 引擎仓 `tyn-dev` 提交 `998087f8`、`6f60a8c9`（已推送 `public/tyn-dev`，Android development build 两次均 success：run `52720077685`、`52722874220`）：
  - `android/host/java/com/core/mkxp/` 与集成仓 `engine/src/main/java/com/core/mkxp/` 同步（`MkxpActivity`、`MkxpHostPolicy`、`MkxpInputSink`），补全此前只落在集成仓的宿主修复（`windowFocused`、`pauseEngineIfRunning`、`maybeResumeEngine`、`onLibraryLoadFailed`、`MKXP_KERNEL_SHA256` pinned kernel、`libc++_shared` 预加载、`followSensorOnCreate`/`applyWithSuper`、`installNative` 透传、`onNewIntent` 身份转发等）。
  - `MkxpActivity.onResume()` 改为先 `super.onResume()`（让 SDLActivity 先恢复 SDL 后端）再执行宿主会话恢复；`finish()` 在非主线程调用时经 `MkxpHostPolicy.shouldDeferFinishToMainThread` 延后到主线程一次，确保 SDLMain 返回前排队的主线程 error/exit 回调先处理；`onDestroy()` 中 `joined == false` 保留 `killProcess` 并加注释说明不能调用 `super.onDestroy()` 的原因（`SDLActivity.onDestroy` 会 join 仍存活的 SDLMain 线程）。
  - `MkxpHostLogicTest` 增加 `shouldDeferFinishToMainThread` 断言；`MkxpInputSinkTest` 的 `KEYCODE_AT` 断言更新为未映射；`compile_stubs` 补齐 `EnginePlayerOrientation.followSensorOnCreate/applyWithSuper`、`LaunchContract` mkxp 常量与 `forwardPlaytimeSession/forwardDiagnostics`、`NativeRuntimePack.mkxpMainLibraryForKernel`、`InputRemapController.installNative`、`SDLActivity.onLibraryLoadFailed`；`bash android/host/tests/run_java_checks.sh`（`ANDROID_JAR` 指向 android-37.2）两段均通过。
- 集成仓 `f213ee0fc`（`fix(mkxp): 按持久化引用清理私有导入字体孤儿`）：
  - `MkxpRuntimeEnvironment` 新增 `importedFontDir`/`pruneImportedFonts`/`deleteUnreferencedImportedFont`/`referencedImportedFontPaths`/`cleanupImportedFonts`/`cleanupImportedFontsAfterSave`/`scheduleImportedFontCleanup`；引用集合读取全局 `mkxp_custom_font`（缺失回落旧 `rpg_custom_font`）与 `tyranor_game_overrides` 镜像中所有单游戏 `mkxp_custom_font`/`rpg_custom_font`，镜像解析失败保守跳过；默认 24 小时宽限，保存/放弃草稿立即清理已知未引用候选；`MkxpLaunchPreparation.prepare` 启动时清理陈旧未引用文件。
  - `MkxpSettingsScreen` / `PerGameSettingsView` 记录草稿新导入字体并在保存、放弃、离开页面时调度清理；`PerGameSettingsScreen` 过时注释同步。
  - 新增 `MkxpImportedFontCleanupTest` 8 项；`com.tyranor.next.core.engine.mkxp.*` 12 个测试类 118 项通过，四项 Python 检查通过。
- 集成仓 `bfe98448f`（`fix(ui): 回退引擎页条目副标题布局，恢复紧凑卡片高度`）：`EngineRowCard` 恢复单行 `Text` + 固定 `height(60.dp)`，移除 `subtitle`/`engineSubtitleRes`/`IntrinsicSize`/`heightIn`；RGSS 条目仍显示「RPG Maker XP/VX/VX Ace」。
- 集成仓 `b8a7b71df`（`docs(mkxp): 记录 RTP 私有目录、RGSS 显示名与阶段进展`）：更新本计划、`SPEC.md`、`ARCHITECTURE.md`。
- 集成仓 `4afefdc96`、`a0a257d9a`：把引擎仓最终 `MkxpActivity.java`、`MkxpHostPolicy.java` 回写集成仓并同步 finish 延后简化；`:engine:compileDebugJavaWithJavac` 与 `:app:compileDebugKotlin` 通过。
- 未验项不变：手机离线，native `pathCache` 真机超时、真机验收（RTP 私有目录/空间预检、字体导入与清理、Room v10 迁移、宿主生命周期、存档覆盖层）与全量测试/lint/正式 release workflow 仍未完成。

- 集成仓 `bdd706362`（`fix(mkxp): 缺失 RTP 弹窗取消不再打开设置页`）：`GameActions.resolveMissingRtp` 改为按 `MkxpRtpMissingChoice` 分支，仅「去导入」打开 mkxp-z 全局设置，取消/点遮罩/返回只结束启动准备；`CHANGELOG.md` 同步记录 RTP 私有目录、字体清理与引擎页布局修复。

### 2026-12-30 真机短暂在线记录与 pathCache 离线分析

- 真机 `altdb-...`（Xiaomi 23049RAD8C）短暂在线：已安装最新隔离调试包 `com.tyranor.next.mkxptest`（versionName `1.89-g37795085`），确认 `Android/data/com.tyranor.next.mkxptest/files/` 可创建 `mkxp_rtp/RPGVXACE/app`，并把旧 `/sdcard/JoiPlay/RTP/RPGVXACE/app`（195MB）手动复制到私有目录作为验证数据（不自动迁移）；设备随后掉线，未完成启动验证。平板 `HA2HSYFX`（Android 16 arm64）在线但未安装隔离包。
- 离线阅读 `D:\code\Tyranor-Next-mkxp`（`tyn-dev`）的 `src/filesystem/filesystem.cpp` 与 `android/platform/overlay.cpp`，定位 `pathCache=true` 在 Android 真机 120s 未完成 `createPathCache()` 的最可能原因（未改代码，待手机在线后验证）：
  - `FileSystem::createPathCache()` 先 `overlayCacheDir(p->overlay, "", p)` 递归 `listDirectory` 合并树（游戏 21,540 文件 / 33 目录 + RTP），再 `PHYSFS_enumerate("", cacheEnumCB, &data)` 递归枚举 PhysFS 全部挂载（`. ` 游戏目录、RTP、字体）。
  - `cacheEnumCB` 对每个非目录条目调用 `data.overlay->exists(fullPath)` 与 `data.overlay->isHidden(fullPath)`；二者都经 `Overlay::resolvePath` + `Impl::resolveMerged`，内部对 upper 与 lower 各做一次 `resolveInBase`（逐级 `lstat`，缺失时 `listRawNames` 扫目录），`isHidden` 又各自再做一次 upper/lower `resolveInBase`。即约 2 万+ 文件 × 每文件 4 次逐级 lstat/目录扫描，在 Android FUSE `/sdcard` 上开销极大，且 `resolveInBase` 对缺失路径每级都 `opendir/readdir/sort`。
  - 另：`overlayCacheDir` 的 `listDirectory` 每个目录都重新 `resolveMerged` + `resolveInBase` 两遍；对纯 lower（游戏目录）内容逐条插入 `pathCache` 后再由 `cacheEnumCB` 重复枚举并逐条查 overlay。
  - 待验证的修复方向（手机在线后）：overlay 激活时 `createPathCache` 只枚举非游戏 lower 挂载（RTP/archive/字体），或让 `cacheEnumCB` 对来自 `.` 挂载的条目直接跳过 overlay 逐条查询（按挂载点判断，而非每条 lstat）；或给 `Overlay` 提供批量/缓存式 `exists`/`isHidden`（按目录一次 `listDirectory` 或一次性读 `whiteouts`/`opaqueDirectories` 集合后在内存判断）。修改后需在 WSL 重建 `libmkxp-z.so` 并更新 provenance。
- 全量 `:app:testDebugUnitTest` 在集成树运行：48 项失败均为 Windows 本机环境既有失败（`EthornellSaveStoreTest`/`EthornellOperationGateTest`/`EthornellSettingsTest` 符号链接与 `C:\` 路径、`ShiinaRioSaveLocationTest`/`AgeSaveLocationTest`/`HostCreatedSaveLocationTest`/`KrSaveDirectoriesTest` Windows 路径分隔、`WebDavClientTest`/`WebDavRequestGuardTest` 超时、`RuffleRuntimeEnvironmentTest`/`EasyRpgExternalEngineModuleTest`/`QlieExternalEngineModuleTest`/`RuntimeModuleFileImportTest` Windows 路径/权限），与 mkxp 改动无关；`com.tyranor.next.core.engine.mkxp.*` 12 个测试类 118 项全通过。
- 集成仓 `bdd706362`：缺失 RTP 弹窗的取消/点遮罩/返回不再打开 mkxp-z 全局设置页（仅「去导入」打开）；`c2f026378` 同步 CHANGELOG 与计划记录。

### 2026-12-30 pathCache 真机超时修复与隔离包重建

- 引擎仓 `tyn-dev` 提交 `7ccd4900`、`2e3a213e`（已推送 `public/tyn-dev`，`Android development build` run `52753909996`、`52755334750` 均 success）：
  - `src/filesystem/filesystem.cpp`：overlay 激活时 `createPathCache()` 仍先用 `overlayCacheDir` 建立 upper+lower 合并树；`cacheEnumCB` 改为按已缓存的 `pathCache` / `fileLists`、`visitedDirs` 与 `CacheEnumData` 构造时一次性读取的 `whiteouts()`/`opaqueDirectories()` 集合在内存判断，不再对每个条目调用 `PHYSFS_stat`、`overlay->exists()`、`overlay->isHidden()`；仅对 RTP / 归档 / 字体根等不在合并树中的条目补入缓存。无法读取 overlay 元数据时跳过 PhysFS 回退枚举，保留合并树缓存。
  - `android/platform/overlay.cpp`：`listRawEntries` 记录 `d_type`，`entryIsVisible` 在 `DT_DIR`/`DT_REG`/`DT_LNK` 可用时直接判断（Android FUSE 提供 `d_type`），仅 `DT_UNKNOWN` 才 `lstat`，避免路径缓存建立时逐目录条目 stat。
- 验证：WSL 重建 `android/libmkxp-z.so` 并 `llvm-strip --strip-unneeded` 得 `libmkxp-z.so` size `21400240`、sha256 `6dfbbdc75b6b6357bb5d2aff784e3404b9a5edee9788de2bd9cabc9b1bbfcf82`；`bash android/tests/run_native_checks.sh` 全部通过（overlay 674 项 0 失败、NDK compile-only OK）；`tools/mkxp/verify_provenance.py --ndk <NDK r30>` 与 `--apk` 通过。
- 集成仓 `e1a5b9088`（`perf(mkxp): 更新内置 libmkxp-z.so 修复 Android 路径缓存超时`）：替换 `engine/src/main/jniLibs/arm64-v8a/libmkxp-z.so` 与 `libmkxp-z.provenance.json` 摘要/大小，已推送 `origin/mkxp-z` 并 fast-forward 主仓 `mkxp-z`。
- 重打隔离调试包 `TYRANOR_APPLICATION_ID=com.tyranor.next.mkxptest :app:assembleDebug`：APK `app/build/outputs/apk/debug/app-debug.apk` 168,245,436 字节，versionCode 1089000，versionName `1.89-ge1a5b908`，`verify_provenance.py --apk` 通过；生成 `MkxpRuntimeInfo.KERNEL_SHA256` 已更新为 `6dfbbdc7...`。
- 尚未验证：平板/手机离线（用户通知平板就绪后再测），上述 pathCache 修复尚未在真机复现验证；真机验收与全量测试/lint/正式 release workflow 仍未完成。

### 2026-12-30 剩余审计项复核（`00000008` 收尾）

- `handleError` 首帧后退出路径：首帧后 `showExc` 先经 `mkxp_host_hooks::notifyScriptError` 调 Java `handleError`（仅记诊断，不弹启动失败面板），再经 `EventThread::showMessageBox` 阻塞显示脚本错误框；用户关闭后 RGSS 线程返回，`android/platform/mkxp_engine_entry.cpp` 末尾总会 `emitExit(EXIT_SCRIPT_ERROR, ...)`，Java `handleExit` 在 `!isSuccessfulExit` 且遮罩非 loading 时记录诊断并 `finish()`；若线程卡死则由 `onDestroy` 的 `nativeDestroy()` 超时后杀进程兜底。无需额外修改。
- `onBackPressed`：`startupFailed` 时设 `userRequestedExit=true` 后 `finish()`，`shouldKeepFailurePanel` 返回 false 真正退出；首帧前加载中第一次返回提示「再按一次退出」、第二次 `nativeRequestExit()` + `finish()`（遮罩不拦退出）；运行中先交 `remap.handleBack()` 取消按键编辑，否则双返回退出。行为符合预期，无需修改。
- 物理手柄/滚轮取舍：已在 `SPEC.md` 输入段明确记录（手柄被重映射消费后不直通 SDL 原生手柄；`SCROLL_UP/DOWN` 因无滚轮 JNI 入口静默丢弃）。不新增 JNI 符号以免破坏 `hostApiVersion=1` 与旧内核切换兼容性，留待后续兼容版本提升时处理。

## 5. 每次合入的证据

- [ ] 主仓先确认 `.glsl` 原始字节和仓库一致；此前 Windows CRLF 导致 `:engine:verifyGraphicsResources` 失败，不能将跳过此任务算作全量通过。按[第一阶段验证命令](2026-12-26-mkxp-z.md#8-m3验收交接与停止条件)执行 JVM、lint、四项 JS、四项 Python 边界检查、隔离 APK 和 `tools/mkxp/verify_provenance.py --apk`，记录未验项。核对 API 26、现代 Android、16 KB 页与 Release R8。
- [ ] 每次记录两仓完整提交、Actions URL、产物哈希、设备/系统、游戏代际、存读档与回退结果。至少两名独立审查者分别核对应用回归和原生/数据安全。出现旧记录变 UNKNOWN、误写原目录、丢档、错误库加载或外置回退，阻止发布，保留原始数据和恢复点。


### 2026-12-31 真机报错、返回键与左下角画面问题修复

- 真机 `castlevania Legends 0.9` 报 `Script 'Zeus81-fullscreen++' line 25: RuntimeError occurred. class variable access from toplevel`：Ruby 3.0 起顶层访问类变量改为 RuntimeError；引擎仓 `subprojects/packagefiles/ruby-3.1-mkxp-z-patches.patch` 增加 `vm_insnhelper.c`（顶层告警）与 `variable.c`（overtaken 仅 verbose 告警）恢复 Ruby 2.7 行为（`d897ef89`、`2a34ce43`、CI run `52916412290` success）。
- 真机画面缩在左下角：`Graphics.resize_screen`/`setScale`/`resizeWindow` 触发 `SDL_SetWindowSize` 把 Android SDL 窗口缩到 544x416，`SDL_GL_GetDrawableSize` 随之返回小尺寸而 EGL Surface 仍整屏。引擎仓 `f5d05d4c` 在 Android 下忽略窗口缩放并重算 `scSize/scOffset` 居中，重建 `libmkxp-z.so`（21399912 字节，sha256 `2f09534a...`）。
- 返回键：新增 `MkxpBackKeyPolicy`，`MkxpActivity.dispatchKeyEvent`/`onBackPressed` 共用 `DoubleBackExit` 500ms 判定；鼠标侧键 BACK 静默消费、编辑态取消不布防、`startupFailed` 首按即退、`onDestroy` 清理。
- 动态默认分辨率：mkxp-z 窗口尺寸默认改为 `auto`（「跟随设备分辨率」），启动时读取设备显示尺寸传入 `defScreenW/H` 并按 4096 上限等比收敛；旧 `640x480` 默认值迁移为 `auto`，显式尺寸保持居中。
