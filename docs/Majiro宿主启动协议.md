# Majiro 宿主启动协议

## 1. 组件

[Majiro 宿主](https://github.com/SIRENA-Core/Tyranor-Next-Majiro/blob/main/docs/tyn-integration.md) 是独立 APK，要求 Android 11 及以上。TYN 通过显式 Intent 启动，不回退到隐式 Intent。

| 项目 | 值 |
| --- | --- |
| 包名 | `com.tyranor.next.majiro` |
| 入口 | `com.tyranor.next.majiro.MajiroLaunchActivity` |
| Action | `com.tyranor.next.majiro.action.RUN` |
| 最低 versionCode | `3`，宿主从此版支持标准协议及设置 |
| 安装与更新 | [固定 APK](https://github.com/SIRENA-Core/Tyranor-Next-Majiro/releases/latest/download/Tyranor-Next-Majiro.apk)，按正式 Release 标签 `v主版本.次版本.修订号` 检查更新 |

请从宿主仓库获取安装包。主 App 检查包名与版本，未固定签名证书，不能据此判断首次安装的 APK 来源。

## 2. Intent extras

所有字段使用 `com.tyranor.next.extra.` 前缀。旧前缀只供宿主调试，TYN 不双发。宿主收到任一标准键就进入标准分支，不从旧参数补值。

| 键 | 类型 | 语义 |
| --- | --- | --- |
| `PROTOCOL_VERSION` | Int | 固定为 1 |
| `ENGINE` | String | `majiro` |
| `GAME_ID` | String | 游戏条目 URI，空时使用规范化目录 |
| `GAME_NAME` | String | 去掉首尾空白的标题，超过 200 字符传空串 |
| `GAME_DIR` | String | 共享存储中的规范化绝对目录 |
| `SETTINGS_JSON` | String | 合并后的设置对象 |
| `LOCALE` | String | 界面语言标签，供宿主提示使用 |

作品身份、引擎档案与入口由宿主解析。TYN 不传 `GAME_KEY`、`PROFILE` 或脚本路径。

## 3. SETTINGS_JSON

单游戏设置逐项优先于全局。游戏语言 `gameLanguage` 默认为 `auto`，可选 `ja`（原版）或 `zh-CN`（要求可用汉化）。自动模式优先使用宿主支持的汉化，无可用汉化时回退原版。TYN 不解析补丁，也不处理加密或加壳的汉化。

`bgmVolume`、`voiceVolume`、`seVolume` 分别是音乐、语音和音效音量，均为 0 到 100 的整数。未设置的项省略，保留游戏内设置。宿主在游戏进程启动时应用音量，游戏脚本之后仍可更改。速度、动画和快捷栏等仅校验的字段不下发。

```json
{"gameLanguage":"ja","bgmVolume":80,"voiceVolume":100,"seVolume":0}
```

## 4. 校验与失败处理

只识别游戏目录顶层的 `start.mjo` 或带 `MajiroArcV1.000`、`MajiroArcV2.000`、`MajiroArcV3.000` 魔数的 `.arc` 文件。识别成功不保证作品能运行。安装缺失、版本过低与路径无效分别走外置模块的 `PACKAGE_NOT_INSTALLED`、`PACKAGE_OUTDATED`、`INVALID_GAME_PATH`。启动目录规范化后须在 `/storage/` 下，排除 `Android/data` 和 `Android/obb`。SAF 可用于扫描。启动和存档只接受能映射为所选树内真实目录的系统外部存储或下载文档，不采用第三方提供方的 `_data`。TYN 不授予 URI 读写权限。宿主自行引导授予所有文件访问权限，并提示协议、游戏资源和存档目录错误。

## 5. 存档边界

导入接受平铺 ZIP、`savedata/` 和仅含 `savedata/` 的单层外包装，排除点开头且以 `.tmp` 结尾的临时文件。仅管理游戏根目录的 `savedata/`，优先精确同名，否则按名称排序选择首个大小写不同的同名项。与宿主一致，选中普通文件时拒绝使用，不跳到另一个目录。查看时不创建目录。编号档、快速档、`majiro_last.sav`、`majiro_external.sav`、`majiro_system.mss`、`majiro_readmark.mss` 和 `<bin_name>_config.dat` 按 PC 格式原样保留。

旧档迁移由宿主负责。TYN 导入中断且原目录已移到备份时，按事务记录保留原目录的选择优先级。若交换未提交且目标缺失或为空，在目录门禁内恢复原档。同一物理目录换用其他 URI 仍可恢复。目标非空且缺少提交证明时保留当前文件，将旧档转存为恢复副本。记录损坏、事务冲突或安全恢复失败时停止启动。启动前必须持久化运行标记，失败时不交给宿主。主 App 无法观察外置进程退出，导入、删除或同步前应退出游戏并按提示确认。备份不包含宿主私有的中文存档文本还原信息，跨设备恢复后部分字符可能有差异。
