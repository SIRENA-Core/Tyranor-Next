package com.tyranor.next.core.settings

import org.json.JSONException
import org.json.JSONObject

/**
 * Majiro 外置宿主设置，协议见 `docs/Majiro宿主启动协议.md`。
 *
 * Majiro 游戏自带设置界面并按游戏持久化，因此除语言外的字段默认全部为 null，表示「不下发」，
 * 宿主沿用玩家在游戏内的现值；只有在 TYN 里显式设置过的项才会覆盖。
 * 单游戏覆盖场景下 null 同时表示跟随全局。
 *
 * 音量范围为 0..100。
 */
data class MajiroSettings(
    val gameLanguage: String? = null,
    val bgmVolume: Int? = null,
    val voiceVolume: Int? = null,
    val seVolume: Int? = null,
) {
    fun withFallback(fallback: MajiroSettings): MajiroSettings = MajiroSettings(
        gameLanguage = gameLanguage ?: fallback.gameLanguage,
        bgmVolume = bgmVolume ?: fallback.bgmVolume,
        voiceVolume = voiceVolume ?: fallback.voiceVolume,
        seVolume = seVolume ?: fallback.seVolume,
    )

    /** null 字段不写入键（`JSONObject.put` 对 null 值即删键）。 */
    fun toJson(): JSONObject = JSONObject()
        .put("gameLanguage", gameLanguage?.takeIf { it in LANGUAGES })
        .put("bgmVolume", bgmVolume?.coerceIn(PERCENT))
        .put("voiceVolume", voiceVolume?.coerceIn(PERCENT))
        .put("seVolume", seVolume?.coerceIn(PERCENT))

    companion object {
        const val LANGUAGE_AUTO = ExternalHostLanguage.AUTO
        const val LANGUAGE_JA = ExternalHostLanguage.JA
        const val LANGUAGE_ZH_CN = ExternalHostLanguage.ZH_CN

        internal val LANGUAGES = listOf(LANGUAGE_AUTO, LANGUAGE_JA, LANGUAGE_ZH_CN)
        internal val PERCENT = 0..100

        val Defaults = MajiroSettings(gameLanguage = LANGUAGE_AUTO)

        internal fun fromStoredJson(raw: String?): MajiroSettings = try {
            fromJson(raw?.let(::JSONObject))
        } catch (_: JSONException) {
            MajiroSettings()
        }

        internal fun fromJson(json: JSONObject?): MajiroSettings {
            if (json == null) return MajiroSettings()
            fun percent(key: String): Int? = (json.opt(key) as? Int)?.coerceIn(PERCENT)
            return MajiroSettings(
                gameLanguage = (json.opt("gameLanguage") as? String)?.takeIf { it in LANGUAGES },
                bgmVolume = percent("bgmVolume"),
                voiceVolume = percent("voiceVolume"),
                seVolume = percent("seVolume"),
            )
        }
    }
}
