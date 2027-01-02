package com.tyranor.next.core.engine.mkxp

import android.content.Context
import android.util.DisplayMetrics
import android.view.WindowManager
import com.tyranor.next.core.settings.EngineSettingsStore
import org.json.JSONObject

/**
 * Maps the retained RGSS preferences to the host-whitelisted mkxp-z config keys.
 *
 * The native side (`mkxp_managed_config.cpp`) rejects unknown keys and
 * validates ranges. Values without a verified native equivalent stay in the
 * old preference store as read-only history and are deliberately not passed.
 */
object MkxpManagedConfig {
    /** Upper bound accepted by mkxp_managed_config.cpp for defScreenW/H. */
    internal const val MAX_DEF_SCREEN = 4096

    fun from(settings: EngineSettingsStore.Mkxp, deviceDisplay: Pair<Int, Int>? = null): String =
        toJson(settings, deviceDisplay).toString()

    /** Legacy projection kept for callers/tests still holding the old RGSS settings type. */
    fun from(settings: EngineSettingsStore.RpgMaker, deviceDisplay: Pair<Int, Int>? = null): String =
        toJson(EngineSettingsStore.Mkxp.fromLegacy(settings), deviceDisplay).toString()

    internal fun toJson(settings: EngineSettingsStore.Mkxp, deviceDisplay: Pair<Int, Int>? = null): JSONObject {
        return buildJson(settings, deviceDisplay)
    }

    /** Legacy projection kept for existing regression tests. */
    internal fun toJson(settings: EngineSettingsStore.RpgMaker, deviceDisplay: Pair<Int, Int>? = null): JSONObject =
        buildJson(EngineSettingsStore.Mkxp.fromLegacy(settings), deviceDisplay)

    /**
     * Current device display size in pixels (physical, both orientations share the
     * same aspect ratio; the mkxp host re-reads the actual surface size on rotation).
     */
    fun deviceDisplaySize(context: Context): Pair<Int, Int>? {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return null
        val display = wm.defaultDisplay ?: return null
        val metrics = DisplayMetrics()
        display.getRealMetrics(metrics)
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        if (w <= 0 || h <= 0) return null
        return w to h
    }

    /** Auto resolution picks the current device display size, clamped to the native whitelist. */
    internal fun resolveAutoScreenSize(deviceDisplay: Pair<Int, Int>?): Pair<Int, Int>? {
        if (deviceDisplay == null) return null
        val w = deviceDisplay.first
        val h = deviceDisplay.second
        if (w <= 0 || h <= 0) return null
        val maxSide = maxOf(w, h)
        if (maxSide <= MAX_DEF_SCREEN) return w to h
        val scale = MAX_DEF_SCREEN.toDouble() / maxSide
        val cw = (w * scale).toInt().coerceIn(1, MAX_DEF_SCREEN)
        val ch = (h * scale).toInt().coerceIn(1, MAX_DEF_SCREEN)
        return cw to ch
    }

    private fun buildJson(settings: EngineSettingsStore.Mkxp, deviceDisplay: Pair<Int, Int>?): JSONObject {
        val json = JSONObject()
        val smooth = if (settings.smoothScaling) 1 else 0
        json.put("smoothScaling", smooth)
        json.put("smoothScalingDown", smooth)
        json.put("bitmapSmoothScaling", smooth)
        json.put("bitmapSmoothScalingDown", smooth)
        json.put("vsync", settings.vsync)
        json.put("frameSkip", settings.frameSkip)
        // Windows-authored RGSS projects reference assets with arbitrary casing
        // ("Graphics/System/Window" vs "window.png" / RTP "Window.png"). Android's
        // filesystem is case-sensitive, so the engine's case-insensitive path cache
        // is mandatory for every managed launch regardless of the legacy toggle.
        json.put("pathCache", true)
        json.put("debugMode", settings.debug)

        if (settings.windowSize == EngineSettingsStore.RPG_WINDOW_SIZE_AUTO) {
            resolveAutoScreenSize(deviceDisplay)?.let { (width, height) ->
                json.put("defScreenW", width)
                json.put("defScreenH", height)
            }
        } else {
            parseWindowSize(settings.windowSize)?.let { (width, height) ->
                json.put("defScreenW", width)
                json.put("defScreenH", height)
            }
        }
        parseFontScale(settings.fontScale)?.let { json.put("fontScale", it) }
        return json
    }

    private fun parseWindowSize(value: String): Pair<Int, Int>? {
        val parts = value.trim().split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        if (width !in 1..4096 || height !in 1..4096) return null
        return width to height
    }

    private fun parseFontScale(value: String): Double? {
        val scale = value.trim().toDoubleOrNull() ?: return null
        if (scale.isNaN() || scale !in 0.0..4.0) return null
        return scale
    }
}
