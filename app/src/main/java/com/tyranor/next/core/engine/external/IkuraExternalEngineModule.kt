package com.tyranor.next.core.engine.external

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.tyranor.next.R
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.scan.EngineScanner
import com.tyranor.next.core.game.scan.IkuraGameCatalog
import com.tyranor.next.core.i18n.AppLocaleController
import java.io.File
import java.util.Locale

/** Ikura GDL 外置宿主（`SIRENA-Core/Tyranor-Next-IkuraGDL`），协议见该仓库 `docs/launch-protocol.md`。 */
object IkuraExternalEngineModule : ExternalEngineModule {
    override val id: String = IkuraHostContract.ENGINE_ID
    override val engine: EngineType = EngineType.IKURAGDL
    override val displayName: String = engine.displayName
    override val displayNameRes: Int = R.string.external_ikuragdl_module_name
    override val packageName: String = IkuraHostContract.PACKAGE
    override val action: String = IkuraHostContract.ACTION_LAUNCH
    override val defaultAlias: String = EngineScanner.IKURAGDL_MODULE_ALIAS
    override val supportedAliases: Set<String> = setOf("external.ikuragdl")

    override val distribution = GitHubRelease(
        source = ExternalEngineReleaseSource("SIRENA-Core/Tyranor-Next-IkuraGDL", "v"),
        assetName = "Tyranor-Next-IkuraGDL.apk",
    )

    /** 宿主还没有正式发布，固定文件名直链会 404，先打开 Releases 页。首个版本发布后删除此覆写。 */
    override val installUrl: String get() = distribution.source.releasesUrl
    override val minimumVersionCode: Long = IkuraHostContract.MINIMUM_VERSION_CODE

    // 宿主自行申请共享存储权限，不读取 URI 授权与滤镜参数。
    override val grantsLaunchUriPermissions = false
    override val acceptsGraphicsExtras = false

    override fun prepareForLaunch(
        context: Context,
        request: ExternalEngineLaunchRequest,
    ): ExternalEngineLaunchResult? {
        val folder = request.gameDirectoryPath
        if (isValidGameDirectory(folder) && File(folder).isDirectory) return null
        return ExternalEngineLaunchResult.failure(ExternalEngineErrorCode.INVALID_GAME_PATH, engineName = displayName)
    }

    override fun buildLaunchIntent(context: Context, request: ExternalEngineLaunchRequest): Intent {
        val extras = launchExtras(request, AppLocaleController.engineUiLanguageTag(context), IkuraGameCatalog.load(context))
        return Intent(action).setComponent(ComponentName(packageName, IkuraHostContract.LAUNCH_ACTIVITY)).apply {
            putExtra(IkuraHostContract.EXTRA_PROTOCOL_VERSION, IkuraHostContract.PROTOCOL_VERSION)
            extras.forEach { (key, value) -> putExtra(key, value) }
        }
    }

    internal fun launchExtras(
        request: ExternalEngineLaunchRequest,
        locale: String,
        catalog: IkuraGameCatalog,
    ): Map<String, String> = buildMap {
        put(IkuraHostContract.EXTRA_ENGINE, id)
        put(IkuraHostContract.EXTRA_GAME_DIR, request.gameDirectoryPath)
        put(IkuraHostContract.EXTRA_LOCALE, locale)
        // 宿主按目录内容决定作品，但会拒绝不认识的 ID；宿主换版后失效的旧记录不下发。
        request.launchTarget.takeIf(catalog::containsProfile)
            ?.let { put(IkuraHostContract.EXTRA_LAUNCH_TARGET, it) }
    }

    /** 提前拦下宿主必定拒绝的路径。末尾空格原样保留，宿主不做 trim。 */
    internal fun isValidGameDirectory(folder: String): Boolean {
        if (!folder.startsWith('/') && !File(folder).isAbsolute) return false
        if (folder.any(Char::isISOControl)) return false
        val segments = folder.split('/', '\\').filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return false
        return segments.zipWithNext().withIndex().none { (index, pair) ->
            pair == ("android" to "obb") ||
                (pair == ("android" to "data") && segments.getOrNull(index + 2) != IkuraHostContract.PACKAGE)
        }
    }
}

/** 名称与 AGE 宿主共用 `com.tyranor.next.extra.` 前缀。宿主不读取的可选字段不下发。 */
internal object IkuraHostContract {
    const val ENGINE_ID = "ikuragdl"
    const val PACKAGE = IkuraGameCatalog.HOST_PACKAGE
    const val LAUNCH_ACTIVITY = "com.tyranor.next.ikuragdl.IkuraLaunchActivity"
    const val ACTION_LAUNCH = "com.tyranor.next.action.LAUNCH_IKURAGDL"
    const val PROTOCOL_VERSION = 1
    const val MINIMUM_VERSION_CODE = 1L

    const val EXTRA_PROTOCOL_VERSION = "com.tyranor.next.extra.PROTOCOL_VERSION"
    const val EXTRA_ENGINE = "com.tyranor.next.extra.ENGINE"
    const val EXTRA_GAME_DIR = "com.tyranor.next.extra.GAME_DIR"
    const val EXTRA_LAUNCH_TARGET = "com.tyranor.next.extra.LAUNCH_TARGET"
    const val EXTRA_LOCALE = "com.tyranor.next.extra.LOCALE"
}
