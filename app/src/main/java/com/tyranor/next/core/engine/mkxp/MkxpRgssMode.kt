package com.tyranor.next.core.engine.mkxp

import java.io.File
import java.io.IOException

/** The three RGSS interface modes served by the single bundled MRI runtime. */
enum class MkxpRgssVersion(val mode: Int) {
    RGSS1(1),
    RGSS2(2),
    RGSS3(3),
    ;

    companion object {
        fun fromMode(mode: Int): MkxpRgssVersion? = entries.firstOrNull { it.mode == mode }
    }
}

/**
 * Evidence-based RGSS mode resolution for the built-in mkxp-z host.
 *
 * The upstream engine guesses the mode from the last extension of
 * `[Game] Scripts=` in `Game.ini` (`.rvdata2` -> 3, `.rvdata` -> 2, anything
 * else including a missing value -> 1). The host keeps that rule as the
 * project evidence source, then cross-checks any scanner metadata hint.
 * Conflicts or unreadable evidence stay typed and never silently pick a mode.
 */
sealed interface MkxpRgssDetection {
    data class Resolved(
        val version: MkxpRgssVersion,
        val evidence: MkxpRgssEvidence,
    ) : MkxpRgssDetection

    data class Conflict(
        val detected: MkxpRgssVersion,
        val metadata: MkxpRgssVersion,
    ) : MkxpRgssDetection

    data object MissingGameIni : MkxpRgssDetection
    data object Unreadable : MkxpRgssDetection
}

enum class MkxpRgssEvidence {
    SCRIPTS_RVDATA2,
    SCRIPTS_RVDATA,
    SCRIPTS_OTHER_EXTENSION,
    SCRIPTS_MISSING,
    /** Game.ini has no `Scripts=`; the mode comes from the launch target archive suffix. */
    METADATA_HINT,
}

object MkxpRgssMode {
    fun detect(gameDir: File, metadataHint: MkxpRgssVersion? = null): MkxpRgssDetection {
        val ini = File(gameDir, "Game.ini")
        if (!ini.isFile) return MkxpRgssDetection.MissingGameIni
        val text = try {
            decodeGameIni(ini.readBytes())
        } catch (_: IOException) {
            return MkxpRgssDetection.Unreadable
        }
        val scripts = parseGameScripts(text)
        if (scripts.isNullOrEmpty()) {
            // No project evidence in Game.ini: upstream falls back to RGSS1; if the
            // scanner saw an archive suffix (e.g. Game.rgss3a) use it so the host
            // selects the matching archive extension.
            val hinted = metadataHint ?: MkxpRgssVersion.RGSS1
            return MkxpRgssDetection.Resolved(
                hinted,
                if (metadataHint != null) MkxpRgssEvidence.METADATA_HINT else MkxpRgssEvidence.SCRIPTS_MISSING,
            )
        }
        val (detected, evidence) = when {
            scripts.endsWith(".rvdata2") -> MkxpRgssVersion.RGSS3 to MkxpRgssEvidence.SCRIPTS_RVDATA2
            scripts.endsWith(".rvdata") -> MkxpRgssVersion.RGSS2 to MkxpRgssEvidence.SCRIPTS_RVDATA
            else -> MkxpRgssVersion.RGSS1 to MkxpRgssEvidence.SCRIPTS_OTHER_EXTENSION
        }
        if (metadataHint != null && metadataHint != detected) {
            return MkxpRgssDetection.Conflict(detected, metadataHint)
        }
        return MkxpRgssDetection.Resolved(detected, evidence)
    }

    /**
     * Decodes Game.ini bytes to text. RPG Maker XP tools on Windows commonly
     * save the INI as UTF-16LE with a BOM; reading those bytes as ISO-8859-1
     * hides `[Game]` / `Scripts=` from the parser and misdetects VX/VX Ace as
     * RGSS1. Legacy single-byte encodings (Shift-JIS/GBK) keep their bytes
     * intact via ISO-8859-1 so only the ASCII `Scripts=` path is inspected.
     */
    internal fun decodeGameIni(raw: ByteArray): String {
        if (raw.size >= 2) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return decodeUtf16(raw, 2, littleEndian = true)
            if (b0 == 0xFE && b1 == 0xFF) return decodeUtf16(raw, 2, littleEndian = false)
        }
        if (raw.size >= 3 && (raw[0].toInt() and 0xFF) == 0xEF &&
            (raw[1].toInt() and 0xFF) == 0xBB && (raw[2].toInt() and 0xFF) == 0xBF) {
            return String(raw, 3, raw.size - 3, Charsets.UTF_8)
        }
        if (raw.size >= 4 && raw[1].toInt() == 0 && raw[3].toInt() == 0) {
            return decodeUtf16(raw, 0, littleEndian = true)
        }
        return String(raw, Charsets.ISO_8859_1)
    }

    private fun decodeUtf16(raw: ByteArray, start: Int, littleEndian: Boolean): String {
        val out = StringBuilder((raw.size - start) / 2)
        var i = start
        while (i + 1 < raw.size) {
            val lo = raw[i].toInt() and 0xFF
            val hi = raw[i + 1].toInt() and 0xFF
            val unit = if (littleEndian) lo or (hi shl 8) else (lo shl 8) or hi
            i += 2
            if (unit in 0xD800..0xDBFF && i + 1 < raw.size) {
                val lo2 = raw[i].toInt() and 0xFF
                val hi2 = raw[i + 1].toInt() and 0xFF
                val low = if (littleEndian) lo2 or (hi2 shl 8) else (lo2 shl 8) or hi2
                if (low in 0xDC00..0xDFFF) {
                    out.appendCodePoint(0x10000 + ((unit - 0xD800) shl 10) + (low - 0xDC00))
                    i += 2
                    continue
                }
            }
            out.append(unit.toChar())
        }
        return out.toString()
    }

    /** Parses only the upstream `[Game] Scripts` key; backslashes become `/`. */
    internal fun parseGameScripts(text: String): String? {
        var section = ""
        var scripts: String? = null
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim()
                continue
            }
            if (section != "Game") continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim()
            if (key != "Scripts") continue
            scripts = line.substring(eq + 1).trim().replace('\\', '/')
        }
        return scripts
    }
}
