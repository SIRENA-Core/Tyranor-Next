package com.tyranor.next.core.engine.builtin

import com.core.nativeplugin.NativeRuntimePack
import com.core.sena.SenaActivity
import com.core.sena.SenaLaunchContract
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.putGraphicsPolicyExtras
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import java.io.File

internal val senaAdapter = FixedHostAdapter(
    EngineType.SOFTPAL,
    BuiltinLaunchPlan(SenaActivity::class.java, NativeRuntimePack.PACK_SENA),
) { _, game, path, settings, intent ->
    intent.putGraphicsPolicyExtras(settings.softpalGraphics, GraphicsCapabilities.forRuntime(GraphicsFamily.SOFTPAL))
    SenaLaunchContract.write(
        intent = intent,
        gameRoot = File(path).canonicalPath,
        rootUri = game.uri,
        launchTarget = game.launchTarget,
        nls = settings.senaNls,
        lang = settings.senaLang,
        integerScale = settings.senaIntegerScale,
        debug = settings.senaDebug,
    )
}
