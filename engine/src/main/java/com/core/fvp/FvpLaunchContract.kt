package com.core.fvp

import android.content.Intent
import com.core.engine.LaunchContract

/** FVP keeps the original directory spelling and passes the encoding through to rfvp. */
object FvpLaunchContract {
    data class Startup(val gameRoot: String, val nls: String?)
    data class TextOptions(val textHidpi: Boolean, val systemFont: Boolean)

    fun write(
        intent: Intent,
        path: String,
        rootUri: String,
        launchTarget: String,
        nls: String,
        systemFont: Boolean,
        textHidpi: Boolean,
        fontPath: String,
    ): Intent = intent.apply {
        putExtra(LaunchContract.PATH, path)
        putExtra(LaunchContract.GAME_PATH, path)
        putExtra(LaunchContract.PROJECT_ROOT, path)
        putExtra(LaunchContract.GAME_DIR, path)
        putExtra(LaunchContract.ROOT_URI, rootUri)
        putExtra(LaunchContract.LAUNCH_TARGET, launchTarget)
        putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_FVP)
        putExtra(LaunchContract.FVP_NLS, nls)
        putExtra(LaunchContract.FVP_SYSTEM_FONT, systemFont)
        putExtra(LaunchContract.FVP_TEXT_HIDPI, textHidpi)
        if (fontPath.isNotBlank()) {
            putExtra(LaunchContract.FVP_FONT_PATH, fontPath)
        } else {
            removeExtra(LaunchContract.FVP_FONT_PATH)
        }
    }

    @JvmStatic
    fun readStartup(intent: Intent): Startup? {
        val gameRoot = listOfNotNull(
            intent.getStringExtra(LaunchContract.PATH),
            intent.getStringExtra(LaunchContract.GAME_PATH),
            intent.getStringExtra(LaunchContract.PROJECT_ROOT),
            intent.getStringExtra(LaunchContract.GAME_DIR),
        ).firstOrNull { it.any { ch -> ch > ' ' } } ?: return null
        return Startup(gameRoot, intent.getStringExtra(LaunchContract.FVP_NLS))
    }

    // Only read these after native creation succeeds, before the first frame.
    @JvmStatic
    fun readTextOptions(intent: Intent): TextOptions = TextOptions(
        textHidpi = intent.getBooleanExtra(LaunchContract.FVP_TEXT_HIDPI, true),
        systemFont = intent.getBooleanExtra(LaunchContract.FVP_SYSTEM_FONT, true),
    )

    // Match Java String.trim() for legacy payloads, including non-ASCII whitespace in paths.
    @JvmStatic
    fun readFontPath(intent: Intent): String? = intent.getStringExtra(LaunchContract.FVP_FONT_PATH)
        ?.trim { it <= ' ' }?.takeIf { it.isNotEmpty() }
}
