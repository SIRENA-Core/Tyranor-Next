package com.tyranor.next.core.engine

/**
 * 游戏引擎类型（精简自 RinneMobile：重点 kr/ons/ty/ar）。
 *
 * [abbr] 为卡片角标等紧凑场景使用的缩写（显示名过长；无角标场景仍用 [displayName]）。
 * [isManual] 标记手动添加的安卓游戏。重扫未命中时保留，
 * 且不纳入存档管理与引擎配置。
 */
enum class EngineType(val displayName: String, val abbr: String, val isManual: Boolean = false) {
    KIRIKIRI("Kirikiri", "KR2"),
    ONS("ONScripter", "ONS"),
    TYRANO("Tyrano", "TY"),
    /** 旧 RGSS 枚举名：仅作历史数据解码与旧外置模块注册的兼容输入，不再作为新记录或新扫描产出。 */
    RPGMAKER("RPG Maker XP/VX/VX Ace", "RPGM"),
    /** RGSS 运行时（XP / VX / VX Ace）；旧 `RPGMAKER` 记录经 [parseStoredEngineType] 统一映射到此类。 */
    MKXP_Z("RPG Maker XP/VX/VX Ace", "RGSS"),
    RPG_MV("RPG Maker MV", "MV"),
    RPG_MZ("RPG Maker MZ", "MZ"),
    VN("VN", "VN"),
    WEB_OTHER("WebOther", "WEB"),
    ARTEMIS("Artemis", "AR"),
    SIGLUS("Siglus", "SIG"),
    REALLIVE("RealLive", "RY"),
    AVG32("AVG32", "AVG"),
    XSYS35("System35", "S3X"),
    XSYS4("System4", "S4X"),
    SYSTEMNNN("SystemNNN", "NNN"),
    UK2("UK2", "UK"),
    FVP("FVP", "FVP"),
    ETHORNELL("Ethornell / BGI", "BGI"),
    RENPY("Ren'Py", "RPY"),
    RUFFLE("Ruffle", "SWF"),
    RUNTIME_MODULE("Plugin", "RT"),
    YURIS("YU-RIS", "YR"),
    CATSYSTEM2("CatSystem2", "CS2"),
    IMPACTO("MAGES.", "MGS"),
    EASYRPG("EasyRPG", "ERP"),
    SHIINARIO("ShiinaRio", "RIO"),
    AGE("AGE", "AGE"),
    MINORI("Minori", "MNR"),
    MAJIRO("Majiro", "MJO"),
    N2SYSTEM("N2System", "N2"),
    AI5WIN("AI5WIN", "AI5"),
    QLIE("QLIE", "QLIE"),
    PC("PC", "PC"),
    ANDROID_APP("Android", "APP", isManual = true),
    PSP("PSP", "PSP"),
    NINTENDO_SWITCH("Nintendo Switch", "NS"),
    CMVS("CMVS", "CMVS"),
    SOFTPAL("SoftPAL", "SPAL"),
    UNKNOWN("Unknown", "UNK"),
    GODOT3("Godot 3", "GD3"),
    GODOT4("Godot 4", "GD4");
}

/**
 * 旧版 RGSS 引擎名的兼容映射：第 5 项切换后 RGSS 唯一新枚举为 [EngineType.MKXP_Z]，
 * 历史持久化数据（数据库 `games.engine`、prefs 镜像、旧备份行式记录、Intent extra）中的
 * `"RPGMAKER"` 只作为兼容输入映射到 [EngineType.MKXP_Z]，不改写为其他引擎。
 */
internal fun legacyRgssType(raw: String): EngineType? =
    if (raw == "RPGMAKER") EngineType.MKXP_Z else null

/**
 * 通用持久化引擎名解码：先经 [legacyRgssType] 处理旧 RGSS 别名，再沿用既有 `valueOf` 规则；
 * 无法识别的字符串仍回落 [EngineType.UNKNOWN]。
 */
internal fun parseStoredEngineType(raw: String?): EngineType {
    if (raw == null) return EngineType.UNKNOWN
    legacyRgssType(raw)?.let { return it }
    return runCatching { EngineType.valueOf(raw) }.getOrDefault(EngineType.UNKNOWN)
}
