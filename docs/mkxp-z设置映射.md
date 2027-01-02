# mkxp-z 设置键映射记录

> 状态：第 1 项设置拆分已完成；内置 mkxp-z 宿主已接入（第 4 项）并在真机运行 RGSS1/2/3 夹具。
> 第 6/7 项继续精简旧外置模块专用项并补齐 RTP/字体/旧档迁移。行为基线见
> [SPEC.md](../SPEC.md)、[ARCHITECTURE.md](../ARCHITECTURE.md)，接入方案见
> [mkxp-z 内置引擎接入方案](mkxp-z内置引擎接入方案.md)。

## MV / MZ（Web）页

来源：`EngineSettingsStore.RpgMakerWeb`（`loadRpgMakerWeb` / `saveRpgMakerWeb`）。
保存只写下表键；不写旧 RGSS `rpg_*` 节，也不写图形设置。`tyrano_*` 两键与 Tyrano 共享，保持既有语义。

| 旧键 | 新键（第 1 项） | 默认值 | 生效参数 |
| --- | --- | --- | --- |
| `tyrano_external_network` | 同左 | `false` | `LaunchContract.WEB_EXTERNAL_NETWORK` |
| `tyrano_scoped_save_dir` | 同左 | `true` | `LaunchContract.SCOPED_SAVE_DIR` / `SCOPED_SAVE_ROOT` |
| `rpg_maker_mod_enabled` | 同左 | `true` | `LaunchContract.RPG_MAKER_MOD_ENABLED` |
| `rpg_legacy_renderer` | 同左 | `false` | `LaunchContract.RPG_LEGACY_RENDERER`（仅 v1/v2 会话） |
| `rpg_save_interop` | 同左 | `false` | MV/MZ 标准侧与 Tyranor 侧存档互通（`RpgSaveSync`） |
| `rpg_mv_engine_version` | 同左 | `v2`（`TynMV-0.2`） | `LaunchContract.RPG_MAKER_VERSION` 与 Web 宿主选择 |
| `rpg_mz_engine_version` | 同左 | `v2`（`TynMZ-0.2`） | `LaunchContract.RPG_MAKER_VERSION` 与 Web 宿主选择 |
| `rpg_effekseer_mode` | 同左 | `auto` | `LaunchContract.RPG_EFFEKSEER_MODE`（仅 MZ v2） |
| `rpg_audio_streaming` | 同左 | `true` | `LaunchContract.RPG_AUDIO_STREAMING`（仅 MZ v2） |
| `rpg_steam_compat` | 同左 | `false` | `LaunchContract.RPG_STEAM_COMPAT`（仅 v2 会话） |

## mkxp-z（RGSS）页

来源：`EngineSettingsStore.Mkxp`（`loadMkxp` / `saveMkxp` / `migrateLegacyMkxp`）。
新内核只传 `MkxpManagedConfig` 白名单内、已由宿主验证的字段；无法映射的旧 RGSS 键
（Ruby 1.8、金手指、竖屏对齐、加速倍率、预构建缓存、快速路径枚举、复制文本、实心字体、
CJK 字体、后置脚本）保留在旧 `rpg_*` 偏好中只读，不再提供控件，也不传到宿主。

| 旧键 | 新键（第 6 项） | 默认值 | 生效参数（内置 mkxp-z） |
| --- | --- | --- | --- |
| `rpg_smooth_scaling` | `mkxp_smooth_scaling` | `true` | `MkxpManagedConfig` → `smoothScaling` / `smoothScalingDown` / `bitmapSmoothScaling` / `bitmapSmoothScalingDown` |
| `rpg_vsync` | `mkxp_vsync` | `false` | `MkxpManagedConfig` → `vsync` |
| `rpg_frame_skip` | `mkxp_frame_skip` | `false` | `MkxpManagedConfig` → `frameSkip` |
| `rpg_path_cache` | `mkxp_path_cache` | `false` | 保留读取兼容；内置 mkxp-z 为对齐 Windows 大小写不敏感语义始终下发 `pathCache=true`（设置页不再提供关闭入口） |
| `rpg_debug` | `mkxp_debug` | `false` | `MkxpManagedConfig` → `debugMode` |
| `rpg_custom_font` | `mkxp_custom_font` | `""`（默认字体） | 新导入落应用私有 `files/mkxp_fonts/imported/`，旧 `JoiPlay/fonts` 只读兼容；`MkxpLaunchPreparation` 复制到私有 `mkxp_fonts/Fonts/`（切换时清理该私有目录中非当前字体；不改源文件） |
| `rpg_window_size` | `mkxp_window_size` | `640x480` | `MkxpManagedConfig` → `defScreenW` / `defScreenH`（默认值不下发） |
| `rpg_font_scale` | `mkxp_font_scale` | `0.75` | `MkxpManagedConfig` → `fontScale`（非法/越界值不下发） |
| `rpg_use_ruby18` | 不迁移（只读保留） | `true` | 不再生成 XP Ruby 1.8 配置或外置 `configuration.json` |
| `rpg_solid_fonts` / `rpg_prebuilt_path_cache` / `rpg_fast_path_enum` / `rpg_copy_text` / `rpg_cheats` / `rpg_use_cjk_font` / `rpg_enable_postload_scripts` / `rpg_vertical_screen_align` / `rpg_speed_up` | 不迁移（只读保留） | 各自旧默认 | 新内核未验证等价项，不传给宿主 |

单游戏覆盖同理：新键 `mkxp_*` 优先，旧 `rpg_*` 单游戏覆盖保留只读，不混入新内核。
旧设置转换（`migrateLegacyMkxp`）只补缺失的新键、不覆盖已有新值、不动 MV/MZ 与旧键；
以独立标记 `mkxp_legacy_settings_migrated` 幂等落盘，写入失败不置标记，下次启动或保存重试。

RTP 资源不在 prefs 中：由 `core/engine/mkxp/MkxpRuntimeEnvironment` 管理应用私有目录
`<externalFilesDir 或 filesDir>/mkxp_rtp/<RPGXP|RPGVX|RPGVXACE>/app`（通常即
`Android/data/<包名>/files/mkxp_rtp/<版本>/app`），不再读写旧 `/sdcard/JoiPlay/RTP`，
也不自动迁移旧 JoiPlay 路径下的文件；`MkxpLaunchPreparation` 按 `MkxpRgssVersion` 只挂载匹配版本，
游戏自带资源由引擎先挂载的 `.` 优先于 RTP 覆盖层；状态区分目录不存在 / 不可读 /
未导入 / 已导入 / 恢复未收尾，未导入或目录不可读时提示重新导入，不要求安装外置模块。
导入（zip / 目录树）在写入前按目标文件系统 `StatFs` 可用空间预检，所需字节按 zip 中央目录未压缩总量
（不可 seek 时按压缩包大小 ×3 保守估算）或目录树递归估算；不足时返回类型化
`RtpImportRejection.InsufficientSpace(requiredBytes, availableBytes)` 并保持旧 RTP 与临时目录不动。
启动前若对应版本 RTP 不是 `Imported`，`GameScreen` 的 `GameActions` 启动流程与桌面快捷方式 `GameShortcutActivity` 会弹出确认弹窗
（说明缺少对应版本 RTP，提供「去导入」打开 mkxp-z 全局设置与「仍然启动」/取消），`MkxpPreparedLaunch.rtpStatus`
同时携带该状态。
随包字体为上游内嵌的 Liberation Sans（开源，不在 runtime-data 中），用户新导入字体落应用私有
`files/mkxp_fonts/imported`，旧 `JoiPlay/fonts` 路径只读兼容并标为历史路径，设置页标明来源。
`imported/` 中的孤儿字体按已持久化引用集合清理：全局 `mkxp_custom_font`（缺失时回落旧 `rpg_custom_font`）
与单游戏覆盖镜像 `tyranor_game_overrides` 中所有 `mkxp_custom_font` / 旧 `rpg_custom_font` 均保留；
保存/放弃草稿时立即清理已知未引用的本次导入候选，启动准备与保存后按 24 小时宽限清理其余未引用陈旧文件；
引用读取失败（镜像条目无法解析）时跳过清理，绝不误删。重置只改本页草稿（`RpgMakerWeb()` 或 `Mkxp()`），
保存前不落盘；不删除 RTP、存档或单游戏覆盖。

用户导入的旧档：`MkxpLegacySaveImport` 只接收用户选定目录，先预览相对路径与冲突，
确认后备份并事务替换每游戏覆盖层 `mkxp_overlay/<sha256(gameKey)>/upper/`；原目录旧档
仍由下层读取，不在启动时复制。不同游戏脚本的存档格式不保证互通，实际读档成功才算兼容。
