package com.core.sena

import android.content.Intent
import com.core.engine.LaunchContract

/** The caller supplies a canonical game directory. ROOT_URI is the input profile identity. */
object SenaLaunchContract {
    fun write(
        intent: Intent,
        gameRoot: String,
        rootUri: String,
        launchTarget: String,
        nls: String,
        lang: String,
        integerScale: Boolean,
        debug: Boolean,
    ): Intent = intent.apply {
        putExtra(LaunchContract.PATH, gameRoot)
        putExtra(LaunchContract.GAME_PATH, gameRoot)
        putExtra(LaunchContract.ROOT_URI, rootUri)
        putExtra(LaunchContract.LAUNCH_TARGET, launchTarget)
        putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_SOFTPAL)
        putExtra(LaunchContract.EXTRA_SENA_NLS, nls)
        putExtra(LaunchContract.EXTRA_SENA_LANG, lang)
        putExtra(LaunchContract.EXTRA_SENA_INTEGER_SCALE, integerScale)
        putExtra(LaunchContract.EXTRA_SENA_DEBUG, debug)
    }

    /** Read on demand so view setup and singleInstance admission only inspect the fields they need. */
    class Args(private val intent: Intent) {
        val integerScale: Boolean
            get() = intent.getBooleanExtra(LaunchContract.EXTRA_SENA_INTEGER_SCALE, false)
        val isSoftPal: Boolean
            get() = intent.getStringExtra(LaunchContract.LAUNCH_MODE) == LaunchContract.LAUNCH_MODE_SOFTPAL
        val gameRoot: String?
            get() = nonEmpty(LaunchContract.PATH) ?: intent.getStringExtra(LaunchContract.GAME_PATH)
        val nls: String
            get() = nonEmpty(LaunchContract.EXTRA_SENA_NLS) ?: "sjis"
        val lang: String
            get() = nonEmpty(LaunchContract.EXTRA_SENA_LANG) ?: "jp"
        val debug: Boolean
            get() = intent.getBooleanExtra(LaunchContract.EXTRA_SENA_DEBUG, false)

        fun inputProfileId(gameRoot: String): String = nonEmpty(LaunchContract.ROOT_URI) ?: gameRoot

        private fun nonEmpty(key: String): String? = intent.getStringExtra(key)?.takeIf { it.isNotEmpty() }
    }
}
