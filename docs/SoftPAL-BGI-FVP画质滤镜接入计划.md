# SoftPAL、BGI、FVP 画质滤镜链接入计划

**状态为已接入，完成首轮单设备验证。** 第 1 至 8 节保留基于 `a91114c5` 的原实施计划和空白验收模板，实际改动基于 `108c15e0`。首轮结果和仍待验证的范围见[第 9 节](#9-首轮实施与验证记录)。当前行为以 [SPEC](../SPEC.md) 和[共用画质滤镜链](graphics-filters.md) 为准。

## 1. 目标与交付顺序

先交付 SoftPAL 的原始帧超分，同时用 BGI、FVP 各做一次可撤销的输出验证。两者分别满足下表条件后，再共用已验证的 Surface 处理逻辑。任一宿主受阻时，其他宿主可独立交付。

| 顺序 | 宿主与运行库 | 输入与方案 | 开放设置前必须证明 |
| --- | --- | --- | --- |
| 1 | SoftPAL，`libsena.so` | 从原生接口取 RGBA，上传 GLES 纹理 | 原始尺寸、行方向、静态帧恢复、整数倍缩放和触摸均正确 |
| 2 | Ethornell / BGI，`libethornell.so` | 在会话挂载处传入代理 Surface | 生产者可稳定提交，解绑有原生确认，光标、菜单及回退均正常 |
| 3 | FVP，`librfvp.so` | 创建和恢复时统一选择输出 Surface | 原实例能切回真实窗口，重绑后有新帧，缩放与字体不变 |

交付范围包括全局设置、单游戏覆盖、最多 8 节点的现有画质滤镜链、VN-SR C08/C12/C16、其他已注册滤镜及性能分析器。保持原有启用条件和设备能力限制。处理范围为进入滤镜的游戏合成帧，可能包含游戏文字和 UI。宿主加载遮罩、系统弹窗、虚拟按键和分析器在滤镜外显示。

本批不新增模型、不复制 GLSL、不修改其他引擎的设置和默认行为。优先沿用现有运行库。若无法安全换窗或取得可用画面，单独报告缺失的 ABI、复现步骤和所需上游改动，保留该宿主直出。

## 2. 先验证输入，再决定接入方式

### 2.1 每个宿主建立直出基线

- [ ] 记录提交、设备、Android/API、GPU/驱动、运行库版本和 SHA-256、样本代号及测试场景。选择可重复的静态对白、快速翻页、转场、菜单和读档场景。
- [ ] 分别记录游戏设计尺寸、原生输出缓冲尺寸、有效画面矩形、滤镜输入/输出尺寸和窗口尺寸。未知项写明未知，保留测量依据。手动检查文字与游戏图层是否已在引擎内合成。
- [ ] 分三步对比直出、只经代理透传、代理加单个 VN-SR C08。透传仅供调试验证，不增加用户模式。对比相同帧的四角、单像素线条、颜色、文字、黑边、输入命中及帧时间。
- [ ] BGI 和 FVP 先以现有物理尺寸验证挂接，再试已知逻辑尺寸。用两个不同窗口尺寸复测。核实生产者实际缓冲尺寸，不能仅凭 `setDefaultBufferSize`、SurfaceView 大小或缩放后的截图推断。若 ABI 无法报告尺寸，使用调试构建的生产端记录或可核验的测试画面标定。

**决策规则**：原始帧为 800×600 时，单个 VN-SR 节点应输出 1600×1200，再按宿主布局显示。若输入已是 2400×1080，节点将产生 4800×2160 的输出，可能再次处理已经插值的文字和黑边。此时记录为屏幕尺寸后处理，单独评估收益和开销，暂缓宣称原始帧超分。没有可靠尺寸依据时不猜测宽高、不按黑色像素自动裁边。若代理透传已有失真、死锁或无法回退，先解决直出等价性。

### 2.2 最小验证产物

每个样本保留一行第 8 节记录、直出与透传的同场景对照、至少一次强制回退和一次后台重建记录。调试入口随正式接线移除或仅放在测试源集。测试素材和商业游戏资产不进入仓库。

## 3. 设置、保存和启动契约

以下路径以 [App 源码根](../app/src/main/java/com/tyranor/next/) 为基准。建议三者各用独立滤镜族，便于不同运行库按游戏性能单独配置。两种 Surface 宿主共用渲染代码，配置互不继承。

| EngineType / EngineSettingsKind | 拟新增 GraphicsFamily | 全局与覆盖键分别写入各自存储 | 解析结果字段 | 启动适配器 |
| --- | --- | --- | --- | --- |
| SOFTPAL | SOFTPAL | `softpal_graphics_v1` | `softpalGraphics` | SenaAdapter.kt |
| ETHORNELL | ETHORNELL | `ethornell_graphics_v1` | `ethornellGraphics` | EthornellAdapter.kt |
| FVP | FVP | `fvp_graphics_v1` | `fvpGraphics` | FvpAdapter.kt |

1. **配置模型**。在 [GraphicsSettings.kt](../app/src/main/java/com/tyranor/next/core/settings/GraphicsSettings.kt) 补齐枚举、`EngineType.graphicsFamily()`、能力判断、默认值和旧配置读取分支。缺键按现有非 KR 默认值处理，总开关关闭，预置 `s + lanczos`。不自动给旧游戏启用 VN-SR。新族无历史字段，不读取其他族的旧键。
2. **覆盖解析**。在 [EngineSettingsResolver.kt](../app/src/main/java/com/tyranor/next/core/settings/EngineSettingsResolver.kt) 为三个字段分别读取全局值与单游戏覆盖，复用现有编解码及合并函数。未设置沿用全局，显式空链保持为空，切回跟随全局保留自定义链。检查设置备份、恢复、重置和所有枚举穷举分支。无需新增 Room 表。
3. **全局页面**。更新 [EngineSettingsKind.kt](../app/src/main/java/com/tyranor/next/ui/settings/EngineSettingsKind.kt)。[SettingsScreen.kt](../app/src/main/java/com/tyranor/next/ui/settings/SettingsScreen.kt) 对 BGI 和 SoftPAL 提前返回，必须分别在 [EthornellSettingsScreen.kt](../app/src/main/java/com/tyranor/next/ui/settings/EthornellSettingsScreen.kt) 和 `SoftpalSettingsScreen()` 接入读取、`GlobalGraphicsSettings` 和原有保存按钮。FVP 走公共设置页面，核对卡片显示和保存。修改滤镜不得覆盖字体、编码、语言或调试选项。
4. **单游戏页面**。核对 [PerGameSettingsScreen.kt](../app/src/main/java/com/tyranor/next/ui/settings/PerGameSettingsScreen.kt) 的共享 `PerGameGraphicsSettings`、覆盖保存和重置。验证从书内进入和离开时设置不串游戏。沿用公共组件和三语言资源，不在 UI 直接调用引擎包。
5. **启动传递**。在 [builtin](../app/src/main/java/com/tyranor/next/core/engine/builtin/) 下三个适配器写完各自契约后，按 Siglus 先例调用 `intent.putGraphicsPolicyExtras(对应解析字段, GraphicsCapabilities.forRuntime(对应族))`，确保 lambda 仍返回原 Intent。复用 [GraphicsLaunchPolicy.extras](../app/src/main/java/com/tyranor/next/core/engine/graphics/GraphicsLaunchPolicy.kt) 的合法性检查和规范化。此路线无需扩展仅接收 Siglus、ONS 两份配置的 `launchedExtras`，同步澄清该辅助方法注释和测试范围。
6. **宿主消费**。核对 `LaunchContract.GRAPHICS_FILTER_*` 的 CHAIN、ENABLED、ANALYZER、ANALYZER_POSITION、REFRESH_INTERVAL_MS。核对 EngineLauncher 在缺少 GRAPHICS_FILTER_CHAIN 时补齐禁用参数的分支，确认未覆盖已写请求。宿主每个新会话用 `GraphicsFilterGate.requestedChain` 解析一次，并复用 `GraphicsMonitorOptions`。关闭、解析失败、未知节点或无活动节点直接走原路径，不初始化代理。已有游戏会话复用不热切换。

每个宿主完成验证后再开放其能力判断和页面入口。原型阶段用测试请求注入，避免设置可选但启动无效。

## 4. 共用渲染与资源约束

引擎代码位于 [com/core](../engine/src/main/java/com/core/)。复用 [GraphicsFilterPipeline](../engine/src/main/java/com/core/gl/GraphicsFilterPipeline.java) 及 [CnnPipeline](../engine/src/main/java/com/core/gl/CnnPipeline.java)。已有包内代理带宿主依赖，优先提取确实共用的帧槽、纹理归一化和呈现操作。保留各宿主自己的输入、会话、窗口和错误处理。避免要求所有代理继承同一 Activity 或统一驱动游戏循环。

### 4.1 输出与线程

- 游戏线程继续按原契约执行原生调用。独立 GLES 线程拥有 EGL、OES、纹理、FBO 和滤镜链。回调只通知有新帧或状态变化，禁止在 UI 线程等待 GPU 逐帧完成。
- 每次挂接分配递增输出代际，异步事件携带会话与代际。旧代际不能揭层、回退新输出或释放新资源。关闭后拒收新任务，已提交缓冲必须归还一次。
- BGI、FVP 参考 [OnsGraphicsProxy](../engine/src/main/java/com/core/ons/OnsGraphicsProxy.java)。先建立真实输出 EGLSurface 和可消费的代理输入，再把代理 Surface 交给运行库。收到帧后在所属 GL 线程调用 `updateTexImage()`，应用纹理变换矩阵一次，将外部 OES 纹理归一化到 RGBA8 的二维纹理，再执行滤镜和最终呈现。
- 核对 [纹理方向接口](graphics-filter-coordinates.md)。归一化为底左行序才使用 `renderTexture`。顶左输入参考 Framebuffer 的全幅 `renderCroppedTexture(..., true)`。按实际输出宽高呈现，单独验证 VN-SR 2× 子像素相位、奇数宽高和上下边缘。
- 只有一个生产者可以写真实窗口。恢复直出前先解除绑定并销毁占用真实窗口的 EGLSurface，必要时切换到离屏表面继续消费旧输入。原生仍向代理写入时维持输入消费或安全排空，避免生产者阻塞导致解绑无法完成。只释放自己创建的 Surface，禁止释放 SurfaceHolder 所有的窗口。

### 4.2 显存、帧复用和统计

- 沿用 256 MiB 整链目标预算。用溢出检查计算 `reservedBytes`，计入代理自有上传纹理或归一化目标、代理生产缓冲等，排除借用纹理和管线内部已计目标。尺寸变化先更新预留量。CPU 帧池单列统计，限制槽数和尺寸，禁止逐帧重新分配。
- 继续由执行器判断分块、MRT 能力、临时目标重试和永久失败。普通纹理路径可能返回原纹理，裁剪路径可能返回 0。结合 `bypassReason()`、`isFailed()` 与实际尺寸判断结果，不能仅用非零纹理证明滤镜生效。
- SoftPAL 按帧代际判脏。Surface 宿主每次收到新的生产帧先按脏帧处理，不能按纹理 ID 相同推断画面未变。无新帧时避免空转。窗口更换、尺寸变化或上下文丢失强制重绘。复用仍受现有 60 帧上限约束。
- 性能分析器使用共用 GPU 计时、位置和刷新配置。记录源尺寸、实际输出、节点耗时及旁路原因。无有效 GPU 计时时按现有缺失规则显示，不拿 CPU 时间替代。

## 5. 各宿主实施步骤

### 5.1 SoftPAL

入口为 [SenaActivity](../engine/src/main/java/com/core/sena/SenaActivity.java) 和 [SenaFrameView](../engine/src/main/java/com/core/sena/SenaFrameView.java)。参考 [FramebufferGraphicsProxy](../engine/src/main/java/com/core/games/FramebufferGraphicsProxy.java) 的帧池、渲染线程和首次呈现回调。

1. 从 `layoutFrame()` 和 `toFrame()` 提取不依赖 Bitmap 的几何计算，直出与滤镜共用同一个目标矩形。以原始游戏宽高计算居中布局。关闭整数倍缩放时等比适应窗口，允许缩小。开启时将适配倍率向下取整，保留最小 1× 及小窗口裁切，禁止以超分后尺寸重新计算触摸坐标。
2. 保留 `nativeStep` 后的状态判断、消息框门控和 `nativeFrameGeneration`。在原宿主线程读取宽高，尺寸改变时保留 `nativeResize` 的逻辑像素语义。直接将 `nativeCopyFrame` 写入空闲 Direct ByteBuffer，按已核验的 RGBA 排列上传，避免先构造 Bitmap 再读回。
3. 只有成功移交帧槽才推进已接收代际。无空槽或复制失败时允许后续重试。已接收不等于已显示，首帧以有效游戏帧成功交换到真实窗口为准。暂停恢复、切回 Bitmap 或上下文重建后，即使游戏静止也需重取当前帧。
4. 复用原视图的输入处理或独立透明输入层，确认隐藏 Bitmap 视图后触摸仍能到达。黑边起按忽略，拖出后松开沿用取消行为。分析器和加载遮罩位于输出上方。
5. 代理失败时切回原视图，强制 `copyAndDraw`，以有效 Bitmap 的 `onDraw` 确认恢复。保留原有 120 秒前台有效时间、消息框暂停计时、双返回及游玩时长规则。

### 5.2 BGI

入口为 [EthornellActivity](../engine/src/main/java/com/core/ethornell/EthornellActivity.java) 和 [EthornellSession](../engine/src/main/java/com/core/ethornell/EthornellSession.java)。

1. 保留 `surfaceChanged` 获得非零物理尺寸后挂载的时序。区分真实显示区与传给 `session.attach` 的生产缓冲尺寸。等待代理就绪期间不向未挂载代际调度游戏帧。
2. 继续由会话工作线程执行原生挂载。替换输出时停止调度、释放输入、使旧回调失效，再走 `detachAndWait(oldGeneration)`。保持原生 ACK 和既有监督超时行为。GL 消费线程不反向等待 UI 线程。解绑完成后才回收旧代理输入。
3. 重挂时分配更大的 generation，复用当前会话。先恢复输入中心点，再执行 `virtualMouse.syncCursor()`，重新通知 `menuAction.onSurfaceChanged`。对真实触摸、虚拟鼠标、无触摸菜单中心点统一核对坐标空间，避免转换两次。
4. 按第 6 节切换首帧探针。回退使用新代际挂载真实 Surface，验证后台恢复、窗口大小变化、快速切换、读档、右键、回看菜单、字体及高分辨率文字。
5. 原生解绑超时、会话已关闭或原生启动失败沿用已有宿主协议。禁止绕过监督器强行重挂或提前清除会话注册。

### 5.3 FVP

入口为 [FvpActivity](../engine/src/main/java/com/core/fvp/FvpActivity.java)、[NativeRfvp](../engine/src/main/java/com/core/fvp/NativeRfvp.java) 和 [rfvp_bridge.cpp](../engine/src/main/cpp/rfvp_bridge.cpp)。

1. 统一 `ensureEngine` 首次创建与 `surfaceCreated` 重挂的输出选择。代理准备期间处理连续的 `surfaceChanged`，只接受最新尺寸，避免重复创建句柄。保留 Android context 初始化、路径、编码、系统字体、自定义字体和文字 HiDPI 设置。
2. `create`、`setSurface`、`resize` 和 `touch` 当前使用物理像素。先保持原有 `nativeScaleFactor`，验证代理同尺寸透传。调整生产分辨率前确认引擎内部缩放策略，触摸按显示矩形反算到生产缓冲，验证四角和按下、移动、松开、取消。
3. JNI 为每个句柄持有一个 ANativeWindow 引用。传空 Surface 会被忽略，`setSurface` 返回 void。暂停时停步进和探针，保留安全的旧输入直至换窗或销毁。窗口恢复时在同一句柄上重绑，切换完成后释放旧代理。不能把 JNI 返回当作已呈现的确认。
4. 运行中回退时先停止步进，解除真实窗口的 EGL 占用，将有效真实 Surface 交回 `setSurface` 并同步尺寸，再恢复步进。用当前代际的新输出验证恢复，防止旧缓冲误判。若无法证明已重绑，先补齐可验证的桥接结果或保持该模式禁用。
5. `create` 返回 0 无法区分代理失败和游戏初始化失败。没有清理与可重试依据时沿用启动失败协议，禁止盲目二次创建。已有句柄不得因滤镜失败重启游戏。验证原生退出时只销毁一次。

## 6. 首帧、故障和恢复

复用 `EngineStartupOverlay`、现有宿主启动期限及 [FilterOutputWatchdog](../engine/src/main/java/com/core/gl/FilterOutputWatchdog.java) 可适用的部分。分清代理接收输入、完成滤镜、提交真实窗口三个时刻。只有当前会话、当前输出代际的有效游戏帧成功提交才可通知首次呈现。清屏、EGL 初始化、单纯延时均不算，游戏自身的黑帧有效。

| 事件 | 处理 | 验收观察 |
| --- | --- | --- |
| 关闭、空链、无效链 | 直接走原宿主，禁用分析器 | 未创建 EGL 代理，设置原值保留 |
| 准备阶段缺 GLES3、OES 扩展或代理构建失败 | 在绑定原生生产者之前清理代理，选择原路径 | 同一次启动进入游戏 |
| 代理生效 | 停用对旧输出的探针，等待真实交换成功 | 遮罩只揭开一次，弹窗、返回可用 |
| 临时显存不足、尺寸无效 | 按管线状态旁路，尺寸有效时能呈现原图则继续；窗口尺寸为零等待重建 | 不显示部分链结果，不逐帧重建失败资源 |
| 永久失败、上下文丢失、代理首次输出超时 | 禁止该会话反复切换，按第 5 节恢复直出。上下文已失效时放弃旧 GL 对象，避免在新上下文删除旧句柄 | 同一局继续，后续新会话仍可按原设置尝试 |
| 后台、失焦、Surface 销毁 | 暂停相关探针与计时，撤销旧代际，等待新窗口 | 不误判超时，不重放已结束的首次加载 |
| 首帧前回退 | SoftPAL 等待原图 onDraw，BGI/FVP 恢复当前输出的直出探针并排除残留旧帧 | 回退动作本身不揭层，不重置整个启动时限 |
| 直出也失败或达到原宿主启动期限 | 启动期走 `fail()`，运行期按宿主已有错误与退出协议处理 | 可返回，无无限重试、卡死或重复错误 |
| 正常退出 | 停止新帧，按宿主协议停生产、解除绑定、释放代理和回调，销毁遮罩 | 无跨会话回调、线程或窗口引用泄漏 |

代理准备和首次呈现必须有有限等待，预留直出恢复时间，按前台有效时间计。实现时对照 [启动规格](../SPEC.md#内置引擎宿主启动加载) 和 `FilterStartupBudget`，不直接把 ONS 的超时套给三个引擎。已呈现的静态对白长期没有新帧不能触发首帧超时。

按 [诊断日志规格](../SPEC.md#诊断日志) 在掌握原因的位置记录一次注册诊断码、启动尝试和当前会话。预期关闭、正常退出、取消和临时重试不作为崩溃。仅使用白名单字段，禁止原始路径、游戏文本、异常消息、帧内容和着色器正文。真机评估数据与线上诊断分开。

## 7. 分批提交与测试计划

| 批次 | 拟交付内容 | 合入依据 |
| --- | --- | --- |
| A | 三个直出基线、BGI/FVP 透传原型，校验实际生产尺寸与换窗 | 每个宿主分别标记可推进、仅屏幕尺寸或阻塞原因 |
| B | SoftPAL 配置、公共设置组件接线、CPU 上传、直出回退 | 完成 SoftPAL 全链验收，原 Framebuffer 宿主回归 |
| C | BGI 的 Surface 输入、输出代际、配置与回退 | 原生 ACK、菜单光标及重挂通过，ONS 路径无回归 |
| D | FVP 接线，提取与 BGI 已证实相同的代理逻辑 | 复用同一原生实例，首次创建、重绑、退出与文字验证通过 |
| E | 跨宿主回归、性能对照、支持范围和已知限制 | 逐宿主公布结果，无法验证的模式保持禁用 |

### 7.1 自动化覆盖

- **App JVM**：扩展 `GraphicsSettingsCodecTest`、`GraphicsCapabilitiesTest`、`EngineSettingsKindGraphicsTest`、`GraphicsLaunchPolicyTest`。调整显式无族名单，使用三组不同节点和分析器配置检测串读。覆盖缺键、损坏 JSON、0/8/9 节点、全禁用、单游戏继承与显式关闭、保存并重开。
- **启动契约**：扩展 `BuiltinSenaContractDeviceTest`、`BuiltinEthornellContractDeviceTest`、`BuiltinFvpContractDeviceTest`。断言最终 Intent 的五个图形字段和原有引擎字段共存，验证没有被禁用默认值覆盖。
- **Engine JVM**：复用 `GraphicsFilterGateTest`、`GraphicsFilterPipelineReservedBytesTest`、`GraphicsTargetRetryTest` 等。新增几何反算、帧槽回收、尺寸溢出、重复回调、旧代际迟到、暂停中超时、回退只执行一次的行为测试。扩展 `EthornellSessionTest` 验证解绑屏障与关闭竞态。
- **设备测试**：扩展已有 Sena 和 Ethornell 的启动、暂停、生命周期用例，补 FVP 的真实输出用例。测试源集注入初始化失败、交换失败、代理无帧和换窗中断。用非对称 RGBA 四角色块、斜线、奇数尺寸、纯黑帧和文字图验证方向、色道、首帧及 2× 相位。合成图不能代替真实游戏验收。
- **已有宿主**：涉及公共代码时复测 RealLive / AVG32 / UK2、ONS、Siglus、Kirikiroid2 和受支持的官方 Artemis。确认不支持的内核仍禁用，外置请求不改变。

### 7.2 实施阶段验证命令

以下命令在仓库根目录执行，本文编写阶段未执行。设备构建、安装与运行按 [androidTest](../app/src/androidTest/README.md) 和 [releaseProbe](../app/src/releaseProbe/README.md) 区分记录。

```sh
./gradlew testDebugUnitTest --no-daemon
./gradlew :app:lintDebug :engine:lintDebug --no-daemon
./gradlew assembleDebug --no-daemon
./gradlew :app:verifyEngineIntegration --no-daemon
./gradlew -p buildSrc engineIntegrationRegression --no-daemon
./gradlew -p buildSrc graphicsResourcesRegression --no-daemon
python tools/check-hardcoded-ui-strings.py
python tools/check-motion-boundaries.py
python tools/check-shelf-book-boundaries.py
python tools/check-dialog-actions.py
```

## 8. 真机验收与发布判定

建议覆盖 Adreno 与 Mali 两类 GPU，包含最低可用系统的 arm64 设备及较新系统，记录实际 API 和设备缺口。使用相同设备、窗口、样本、场景与温控条件。建议每组预热后录制 60 秒，重复三次，分别报告静态对白和连续转场。记录帧间隔 P50/P95、有效 GPU 耗时、首帧时间、代理预留、管线目标字节和进程内存变化。静态场景另记实际提交帧数，缺少计时能力标为不可用。

| 验收项 | 必测情形 | 通过条件 |
| --- | --- | --- |
| 设置 | 全局启用、单游戏关闭、恢复继承、换游戏与冷启动 | 三族隔离，原选项保留，无意外自动开启 |
| 画质 | 直出、透传、C08/C12/C16、Anime4K + Lanczos、CAS、8 节点压力链 | 透传方向与比例一致，支持的 VN-SR 节点尺寸为输入两倍，受限设备能明确识别旁路 |
| 生命周期 | 冷启动、首帧前后台切换、静态画面重建、切换窗口、连续退出重进 | 无永久遮罩、黑屏、旧帧覆盖或异常退出，重复切换后资源不持续增长 |
| SoftPAL | 整数倍开关、窗口小于游戏尺寸、拖出黑边、消息框、静帧强制回退 | 布局与触摸同源，静止时能恢复原画面 |
| BGI | 虚拟鼠标、无触摸菜单、回看、存读档、快速销毁重挂 | 新代际输入正确，解绑无死锁，原生监督机制保留 |
| FVP | 系统与自定义字体、HiDPI、触摸取消、前后台换窗、原生退出 | 无重启、字体设置丢失或重复销毁，重绑后有新帧 |
| 故障与性能 | 强制失败、超预算、无 GPU 计时、长时间对白 | 原路径可继续、统计真实、无持续空转。对照直出和透传分别分析代理及滤镜开销 |

每行记录一个设备、样本和模式。缺项写明原因，不将编译、设置可见或代理创建成功当成超分已运行。

| 宿主 / 提交 / 运行库摘要 | 设备 / API / GPU | 样本 / 场景 / 模式 | 逻辑 → 输入 → 节点输出 → 窗口 | 首帧 / 帧间隔 / GPU | 内存 / 旁路 | 重建 / 回退 / 证据 | 结论 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| SoftPAL | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 | 未验收 |
| BGI | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 | 未验收 |
| FVP | 待测 | 待测 | 待测 | 待测 | 待测 | 待测 | 未验收 |

**发布与撤回**：逐宿主核对真实样本、失败恢复和设置回归。仅对通过的组合开放入口。发现严重回归时关闭对应宿主能力并停止下发启用请求，保留偏好和单游戏覆盖，回归原始显示。若运行库需要更新，先补来源、摘要、许可证与设备验收记录。实施合入时同步 SPEC、README、CHANGELOG、画质滤镜说明及涉及的架构和术语变化，附手机/平板、深浅色设置截图及实际执行和未执行的检查。

## 9. 首轮实施与验证记录

原计划保留用于追溯。A 阶段提交 `13af5f70` 提供远程宿主启动探针及共用显示窗口，B 阶段 `e8b8fcde` 接入 SoftPAL，C 阶段 `2576d0c1` 接入 Ethornell / BGI，D 阶段 `41be6c87` 接入 FVP。E 阶段补充窗口重建修复、实际启动契约回归及本节记录。

### 实现与计划的差异

- 复用现有 Framebuffer 帧池和 ONS 的 OES 消费端。保留原始输入视图，单独叠加 TextureView 作为显示窗口。首帧以当前窗口更新为准。切换后台时 BGI 曾在窗口可见性遍历中同步删除视图，触发 ViewGroup 空指针。改为主线程排队增删视图，资源所有权仍按原生解绑和窗口租约管理。
- BGI 和 FVP 没有可直接查询素材原始尺寸的接口。两者按窗口输出处理，超过 1920×1080 像素总量且启用原生 2× 节点时请求半宽半高，尺寸向下取整。这样可以避免在本次平板上把 2944×1840 的全屏缓冲再放大到 5888×3680。该策略不是源分辨率检测，可能影响小字和已经合成的游戏 UI。未做逐像素透传标定。
- FVP 的 JNI 现在报告 ANativeWindow 是否已交给原生库，底层 rfvp ABI 仍无呈现确认。资源名额不足时允许回退。BGI 原生拒绝挂接、解绑监督超时仍沿用原有会话错误协议。

### 设备和样本

测试使用 TB375FC、Android 16 / API 36、Mali-G615 MC5、2944×1840 横屏、隔离 Debug 包 `com.tyranor.next.filterreview`，每个宿主各一份可写样本副本。实际从设置覆盖到 Intent 的验证方法见 [androidTest](../app/src/androidTest/README.md#softpalbgifvp-画质滤镜启动探针)。直出与 C08 使用同一设备。表中尺寸取自性能分析器，2× 节点输出按实际显示的节点倍率计算。

| 宿主 | 样本代号 | 输入 → VN-SR C08 输出 → 显示 | 实际核对 |
| --- | --- | --- | --- |
| SoftPAL | S1 | 1280×720 → 2560×1440 → 2944×1656 | 直出与滤镜均显示提示页。后台恢复后连续点击五次，两种模式均推进至同一厂商标识 |
| Ethornell / BGI | B1 | 1472×920 → 2944×1840 → 2944×1840 | 启动标识、后台恢复后标题菜单及分析器可见，令牌已认领 |
| FVP | F1 | 1472×920 → 2944×1840 → 2944×1840 | 启动动画、恢复后标题菜单及分析器可见 |

运行库 SHA-256 取自本次打包输入，未替换预编译运行库。

| 文件 | SHA-256 |
| --- | --- |
| libsena.so | `681b385b75d139cde6f64f57733721e6b9229d99b49053e648b01135434d60fd` |
| libethornell.so | `be87912d8e9510eb224e1bd456588236102387234a9986f07d18182d84ed52a8` |
| librfvp.so | `e0bddbbb447e286b8f4f035a6e08b6f93a9838163aeffaaeafe834e34e8349b6` |

### 故障回退

临时隔离构建在首次游戏帧更新后 4 秒调用一次 `FilterDisplay.fail`。故障前核对 C08 分析器，回退后核对同一任务内的游戏画面及分析器退出。S1 继续显示提示页，F1 进入标题菜单，B1 首次回退采样为暗场，延长至约 20 秒后确认已显示标题菜单。此测试验证宿主主动回退，不模拟驱动死锁、原生拒绝窗口或内存耗尽。注入代码未保留在源码和默认构建中。

### 验证范围

- `testDebugUnitTest` 与 `:app:verifyEngineIntegration` 通过。两模块共 4504 项，4499 项通过、5 项跳过。引擎 JVM 首轮发现 FilterDisplay 未登记 Android 依赖分类，补登记后重跑通过。
- 默认包名 `assembleDebug` 通过。隔离 Debug APK 与 androidTest APK 构建通过。buildSrc 图形资源和引擎集成两项回归通过。三语言、动效、书页和弹窗四项脚本通过。
- App lint 报告无错误。Engine lint 未通过，24 项错误均位于未改动的 SDL HIDDeviceBLESteamController、HIDDeviceManager 和 SDLAudioManager。本次没有抑制或改动这些规则。
- 本设备分析器未取得 GPU 时间，未以 CPU 时间代替。尚未完成另一 GPU、最低 API、C12/C16、8 节点压力、长期资源趋势、完整菜单与读档、设置截图矩阵和原有宿主逐项真机回归。未执行 Release R8、Web JS 与 Rust 专项。以上为单设备样本验证，不代表全部游戏兼容性或性能验收。
