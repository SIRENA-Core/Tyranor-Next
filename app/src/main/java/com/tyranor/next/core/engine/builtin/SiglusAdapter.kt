package com.tyranor.next.core.engine.builtin

import android.content.Context
import com.core.engine.EnginePrefs
import com.core.engine.LaunchContract
import com.core.nativeplugin.NativeRuntimePack
import com.core.siglus.SiglusActivity
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.putGraphicsPolicyExtras
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.File

/** Siglus 宿主：真实路径 + 语言覆盖 + 标题回写定位哈希，回写登记在真正分发前完成。 */
internal val siglusAdapter = FixedHostAdapter(
    EngineType.SIGLUS,
    BuiltinLaunchPlan(SiglusActivity::class.java, NativeRuntimePack.PACK_SIGLUS),
    beforeDispatchAction = { context, game, path, _ ->
        // 标题回写登记：宿主写 GAMENAME，app 侧导入时需要 uri 与目录名（判断是否用户改过名）
        val pathHash = Integer.toHexString(path.hashCode())
        context.applicationContext
            .getSharedPreferences(EnginePrefs.APP_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(EnginePrefs.KEY_SIGLUS_URI_PREFIX + pathHash, game.uri)
            .putString(EnginePrefs.KEY_SIGLUS_DEFAULT_TITLE_PREFIX + pathHash, File(path).name)
            .apply()
    },
    write = { _, game, path, settings, intent ->
        intent.putGraphicsPolicyExtras(
            settings.siglusGraphics,
            GraphicsCapabilities.forRuntime(GraphicsFamily.SIGLUS),
        )
        intent.putExtra(LaunchContract.PATH, path)
        intent.putExtra(LaunchContract.GAME_PATH, path)
        intent.putExtra(LaunchContract.PROJECT_ROOT, path)
        intent.putExtra(LaunchContract.GAME_DIR, path)
        intent.putExtra(LaunchContract.ROOT_URI, game.uri)
        intent.putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
        intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_SIGLUS)
        val language = settings.siglusLanguage
        if (!language.isNullOrBlank() && language != EngineSettingsStore.SIGLUS_LANGUAGE_AUTO) {
            intent.putExtra(LaunchContract.SIGLUS_LANGUAGE, language)
        }
        intent.putExtra(LaunchContract.SIGLUS_PATH_HASH, Integer.toHexString(path.hashCode()))
        intent
    },
)
