package com.tyranor.next.core.engine.mkxp

import android.content.Context
import android.os.Environment
import android.util.Log
import com.core.mkxp.MkxpErrorCode
import com.core.mkxp.MkxpLaunchSpec
import com.core.nativeplugin.MkxpKernelStore
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.settings.EngineSettingsStore
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Typed preparation failures for the built-in mkxp-z host launch. */
enum class MkxpPrepareFailure {
    GAME_DIR_UNRESOLVED,
    GAME_INI_MISSING,
    GAME_INI_UNREADABLE,
    RGSS_MODE_CONFLICT,
    RUNTIME_PACK_FAILED,
    RUNTIME_DATA_FAILED,
    OVERLAY_UNAVAILABLE,
    LAUNCH_SPEC_INVALID,
}

sealed interface MkxpPrepareResult {
    data class Ready(val prepared: MkxpPreparedLaunch) : MkxpPrepareResult
    data class Failure(val reason: MkxpPrepareFailure, val validationCode: Int? = null) : MkxpPrepareResult
}

/** Canonical inputs passed to com.core.mkxp.MkxpActivity via LaunchContract extras. */
data class MkxpPreparedLaunch(
    val sessionId: String,
    val gameRoot: File,
    val overlayRoot: File,
    val runtimeRoot: File,
    val rtpRoots: List<File>,
    /** RTP status for the resolved RGSS version in the app-private RTP directory. */
    val rtpStatus: RtpStatus,
    val fontRoots: List<File>,
    val preloadScripts: List<File>,
    val rubyLoadpaths: List<File>,
    val rgssMode: Int,
    val managedConfigJson: String,
    val windowTitle: String,
    val sdlLibrary: File,
    val mainLibrary: File,
    val mainLibrarySha256: String,
)

/**
 * Prepares all host-managed paths and resources for one mkxp-z launch.
 *
 * Runs in the app main process before dispatching the :mkxp host Activity.
 * The host validates the same paths again and never reads the game directory's
 * mkxp.json or user config for security-critical roots.
 */
object MkxpLaunchPreparation {
    private const val TAG = "MkxpPrepare"
    private const val OVERLAY_DIR = "mkxp_overlay"
    private const val FONT_ROOT_DIR = "mkxp_fonts"
    private const val MAX_FONT_BYTES = 64L * 1024L * 1024L
    private const val STALE_IMPORTED_FONT_AGE_MS = 24L * 60L * 60L * 1000L

    fun prepare(
        context: Context,
        gameDir: File,
        gameKey: String,
        title: String,
        metadataHint: MkxpRgssVersion?,
        settings: EngineSettingsStore.Mkxp,
        extraFontRoots: List<File> = emptyList(),
    ): MkxpPrepareResult {
        if (!gameDir.isDirectory) return MkxpPrepareResult.Failure(MkxpPrepareFailure.GAME_DIR_UNRESOLVED)
        val detection = MkxpRgssMode.detect(gameDir, metadataHint)
        val version = when (detection) {
            is MkxpRgssDetection.Resolved -> detection.version
            MkxpRgssDetection.MissingGameIni -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.GAME_INI_MISSING)
            MkxpRgssDetection.Unreadable -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.GAME_INI_UNREADABLE)
            is MkxpRgssDetection.Conflict -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.RGSS_MODE_CONFLICT)
        }

        // 在运行库锁内一次性完成：确保内置分片、解析当前内核身份与主库路径。
        val snapshot = NativeRuntimePack.mkxpLaunchSnapshot(context)
            ?: return MkxpPrepareResult.Failure(MkxpPrepareFailure.RUNTIME_PACK_FAILED)
        val mainLibrary = snapshot.first
        val activeKernel = snapshot.second
        val sdlLibrary = NativeRuntimePack.libraryPath(
            context, NativeRuntimePack.PACK_MKXP, "libSDL2_mkxp.so",
        )?.let(::File)
        if (!mainLibrary.isFile || sdlLibrary == null || !sdlLibrary.isFile) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.RUNTIME_PACK_FAILED)
        }
        // 独立下载的候选主库已在 MkxpKernelStore 校验摘要与兼容契约；运行资源清单仍绑定 APK 随包内置主库摘要。
        // 即使激活下载内核，也显式校验内置主库文件仍与随包摘要一致，避免跳过内置文件校验。
        val bundledKernelSha = MkxpKernelStore.bundled().sha256
        val bundledFile = MkxpKernelStore.bundledFile(context)
        if (!bundledFile.isFile || !MkxpKernelStore.digestMatches(bundledFile, bundledKernelSha)) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.RUNTIME_PACK_FAILED)
        }
        val runtime = when (
            val result = MkxpRuntimeData.ensure(
                context,
                kernelFile = if (activeKernel.downloaded) null else mainLibrary,
                expectedBundledKernelSha256 = bundledKernelSha,
            )
        ) {
            is MkxpRuntimeDataResult.Ready -> result
            is MkxpRuntimeDataResult.Failure -> return MkxpPrepareResult.Failure(MkxpPrepareFailure.RUNTIME_DATA_FAILED)
        }

        val overlayRoot = overlayRootFor(context.filesDir, gameKey)
        if (!overlayRoot.isDirectory && !overlayRoot.mkdirs()) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.OVERLAY_UNAVAILABLE)
        }
        if (!overlayRoot.canWrite()) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.OVERLAY_UNAVAILABLE)
        }
        // An overlay created by the old folder importer has non-empty upper/ without
        // meta/format/state; the native host rejects it. Repair it before launch.
        try {
            MkxpOverlaySaveStore.repairLegacyOverlayIfNeeded(overlayRoot)
        } catch (_: com.tyranor.next.core.game.save.GameSaveException) {
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.OVERLAY_UNAVAILABLE)
        }

        val rtpBaseRoot = MkxpRuntimeEnvironment.rtpBaseDir(context)
        val rtpStatus = rtpStatusFor(version, rtpBaseRoot)
        val rtpRoots = selectRtpRoots(version, rtpBaseRoot)
        val fontRoots = prepareFontRoots(
            filesDir = context.filesDir,
            customFontSetting = settings.customFont,
            extraFontRoots = extraFontRoots,
            externalRoot = Environment.getExternalStorageDirectory(),
        )
        // The selected font has been copied into the managed Fonts root (or none was
        // selected). Drop stale unreferenced files from the private import folder, but
        // only against the complete persisted reference set (global + every per-game
        // override); if references cannot be read reliably nothing is deleted.
        runCatching {
            MkxpRuntimeEnvironment.cleanupImportedFonts(
                context = context,
                extraKeepPaths = listOf(settings.customFont),
            )
        }

        val spec = MkxpLaunchSpec()
        spec.sessionId = UUID.randomUUID().toString()
        spec.gameRoot = gameDir.absolutePath
        spec.overlayRoot = overlayRoot.absolutePath
        spec.runtimeRoot = runtime.root.absolutePath
        spec.rtpRoots.addAll(rtpRoots.map { it.absolutePath })
        spec.fontRoots.addAll(fontRoots.map { it.absolutePath })
        spec.preloadScripts.addAll(runtime.preloadScripts.map { it.absolutePath })
        spec.rubyLoadpaths.addAll(runtime.rubyLoadpaths.map { it.absolutePath })
        spec.rgssMode = version.mode
        spec.managedConfigJson = MkxpManagedConfig.from(
            settings,
            deviceDisplay = MkxpManagedConfig.deviceDisplaySize(context),
        )
        spec.windowTitle = title.trim().ifEmpty { "mkxp-z" }
        spec.width = 0
        spec.height = 0
        val validation = spec.validate()
        if (validation != MkxpErrorCode.OK) {
            Log.w(TAG, "mkxp launch spec rejected code=${MkxpErrorCode.nameOf(validation)}")
            return MkxpPrepareResult.Failure(MkxpPrepareFailure.LAUNCH_SPEC_INVALID, validation)
        }
        return MkxpPrepareResult.Ready(
            MkxpPreparedLaunch(
                sessionId = spec.sessionId,
                gameRoot = File(spec.gameRoot),
                overlayRoot = File(spec.overlayRoot),
                runtimeRoot = File(spec.runtimeRoot),
                rtpRoots = spec.rtpRoots.map(::File),
                rtpStatus = rtpStatus,
                fontRoots = spec.fontRoots.map(::File),
                preloadScripts = spec.preloadScripts.map(::File),
                rubyLoadpaths = spec.rubyLoadpaths.map(::File),
                rgssMode = spec.rgssMode,
                managedConfigJson = spec.managedConfigJson,
                windowTitle = spec.windowTitle,
                sdlLibrary = sdlLibrary,
                mainLibrary = mainLibrary,
                mainLibrarySha256 = activeKernel.sha256,
            ),
        )
    }

    internal fun rtpType(version: MkxpRgssVersion): String = when (version) {
        MkxpRgssVersion.RGSS1 -> "rpgmxp"
        MkxpRgssVersion.RGSS2 -> "rpgmvx"
        MkxpRgssVersion.RGSS3 -> "rpgmvxace"
    }

    /**
     * Only the RTP matching the game's RGSS version is mounted. The engine mounts
     * the game directory as lower priority than its own files (PhysFS adds `.`
     * first and then `conf.rtps`), so game-bundled resources take precedence.
     * Reads from the app-private RTP root (`<externalFilesDir or filesDir>/mkxp_rtp`),
     * never from the legacy `/sdcard/JoiPlay/RTP` path.
     * Returns an empty list when no usable RTP exists; the game still launches
     * and shows the engine's own missing-asset errors, while [MkxpPreparedLaunch.rtpStatus]
     * lets the UI warn the user first.
     */
    internal fun selectRtpRoots(version: MkxpRgssVersion, rtpBaseRoot: File): List<File> {
        val root = MkxpRuntimeEnvironment.rtpDirAt(rtpBaseRoot, rtpDirNameFor(version))
        val dir = MkxpRuntimeEnvironment.rtpAppDirIfReady(root) ?: return emptyList()
        if (!dir.isDirectory || !dir.canRead()) return emptyList()
        return if (dir.listFiles()?.isNotEmpty() == true) listOf(dir) else emptyList()
    }

    /** RTP status for the resolved RGSS version under the app-private RTP root. */
    internal fun rtpStatusFor(version: MkxpRgssVersion, rtpBaseRoot: File): RtpStatus {
        val root = MkxpRuntimeEnvironment.rtpDirAt(rtpBaseRoot, rtpDirNameFor(version))
        return MkxpRuntimeEnvironment.classifyRtpStatus(root)
    }

    /**
     * Pre-launch RTP inspection result for UI: resolved RGSS version and its private RTP status.
     */
    data class MkxpRtpInspection(val version: MkxpRgssVersion, val status: RtpStatus)

    /**
     * Pre-launch RTP inspection helper for UI (must run on an IO thread: reads Game.ini and RTP directories).
     *
     * Returns null when the RGSS version cannot be resolved (missing/unreadable Game.ini or conflict);
     * in that case launch preparation reports its own typed failure.
     */
    fun inspectRtp(context: Context, gameDir: File, metadataHint: MkxpRgssVersion?): MkxpRtpInspection? {
        val version = (MkxpRgssMode.detect(gameDir, metadataHint) as? MkxpRgssDetection.Resolved)?.version
            ?: return null
        return MkxpRtpInspection(version, rtpStatusFor(version, MkxpRuntimeEnvironment.rtpBaseDir(context)))
    }

    /**
     * Pre-launch RTP inspection helper for UI (must run on an IO thread: reads Game.ini and RTP directories).
     *
     * Returns null when the RGSS version cannot be resolved (missing/unreadable Game.ini or conflict);
     * in that case launch preparation reports its own typed failure.
     */
    fun inspectRtpStatus(context: Context, gameDir: File, metadataHint: MkxpRgssVersion?): RtpStatus? =
        inspectRtp(context, gameDir, metadataHint)?.status

    private fun rtpDirNameFor(version: MkxpRgssVersion): String =
        MkxpRuntimeEnvironment.rtpDirName(rtpType(version))

    /**
     * Canonical per-game overlay key shared by launch preparation and the
     * per-game legacy-save import entry: the stable game URI when present,
     * otherwise the resolved game directory path. Both callers must use this
     * function so imported saves land in the same overlay the host mounts.
     */
    fun overlayGameKey(uri: String?, gameDirPath: String): String {
        val trimmed = uri?.trim().orEmpty()
        if (trimmed.isEmpty()) return canonicalPathOrSelf(gameDirPath)
        // A URI that resolves to the same local directory (file://, SAF document URI,
        // or a plain path) is normalized to that canonical directory path so records
        // imported from the old app or rescanned via a different URI keep one overlay.
        if (trimmed.startsWith('/')) return canonicalPathOrSelf(trimmed)
        if (trimmed.startsWith("file://")) {
            val path = trimmed.removePrefix("file://").replace('\\', '/')
            if (path.startsWith('/') || (path.length >= 2 && path[1] == ':')) {
                return canonicalPathOrSelf(path)
            }
        }
        val resolved = runCatching { GamePathUtils.safUriToPath(trimmed) }.getOrNull()
        return if (resolved != null && resolved.startsWith('/')) canonicalPathOrSelf(resolved) else trimmed
    }

    private fun canonicalPathOrSelf(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(path)

    /** Per-game overlay upper root resolved from the game record (same key as launch). */
    fun overlayUpperRootForGame(filesDir: File, uri: String?, gameDirPath: String): File =
        overlayUpperRootFor(filesDir, overlayGameKey(uri, gameDirPath))

    /** Canonical per-game overlay root shared by launch preparation and save import. */
    internal fun overlayRootFor(filesDir: File, gameKey: String): File =
        File(filesDir, "$OVERLAY_DIR/${sha256Hex(gameKey)}")

    /**
     * The writable upper layer of the per-game overlay. The native overlay keeps
     * metadata beside it (`meta/`, `tx/`, `state/`, `journal/`); user-visible
     * saves live under `upper/` using game-relative paths.
     */
    fun overlayUpperRootFor(filesDir: File, gameKey: String): File =
        File(overlayRootFor(filesDir, gameKey), "upper")

    /**
     * The engine scans `<fontRoot>/Fonts/` through PhysFS. New imports live under
     * the app-private `files/mkxp_fonts/imported/` folder; legacy paths under
     * `JoiPlay/fonts` stay readable. Copy the selected font into an app-private
     * managed `Fonts` folder without deleting the source file.
     */
    internal fun prepareFontRoots(
        filesDir: File,
        customFontSetting: String,
        extraFontRoots: List<File>,
        externalRoot: File,
    ): List<File> {
        val roots = mutableListOf<File>()
        extraFontRoots.filter { it.isDirectory && it.canRead() }.forEach { roots.add(it) }
        val managedRoot = File(filesDir, FONT_ROOT_DIR)
        val managedFonts = File(managedRoot, "Fonts")
        val source = resolveLegacyFont(customFontSetting, externalRoot)
        if (source == null) {
            // No custom font selected: do not keep mounting previously copied fonts.
            pruneManagedFonts(managedFonts, keep = null)
            return roots
        }
        val fileName = MkxpRuntimeEnvironment.customFontFileName(source.absolutePath)
        if (fileName.isEmpty() || fileName.contains('/') || fileName.contains('\\')) {
            pruneManagedFonts(managedFonts, keep = null)
            return roots
        }
        if (!managedFonts.isDirectory && !managedFonts.mkdirs()) return roots
        val destination = File(managedFonts, fileName)
        try {
            val validSize = source.length() in 1..MAX_FONT_BYTES
            if (!validSize) {
                // Selected font is empty or oversized: do not mount a stale copy either.
                pruneManagedFonts(managedFonts, keep = null)
                return roots
            }
            if (needsFontCopy(source, destination)) {
                val temp = File(managedFonts, ".$fileName.tmp-${System.nanoTime()}")
                try {
                    source.inputStream().use { input ->
                        temp.outputStream().use { output ->
                            val copied = input.copyTo(output, 64 * 1024)
                            if (copied <= 0L || copied > MAX_FONT_BYTES) throw IOException("invalid font size")
                        }
                    }
                    if (destination.exists() && !destination.delete()) throw IOException("cannot replace font")
                    if (!temp.renameTo(destination)) throw IOException("cannot publish font")
                } finally {
                    if (temp.exists()) temp.delete()
                }
            }
            if (destination.isFile) {
                pruneManagedFonts(managedFonts, keep = fileName)
                roots.add(managedRoot)
            }
        } catch (_: IOException) {
            // Font import is optional; never block launch because a font is unreadable.
            // A failed copy must not keep mounting an older private font.
            pruneManagedFonts(managedFonts, keep = null)
        }
        return roots
    }

    /** Same-length fonts with different bytes must still be replaced (compare SHA-256, not size). */
    private fun needsFontCopy(source: File, destination: File): Boolean {
        if (!destination.isFile) return true
        if (destination.length() != source.length()) return true
        return runCatching { sha256HexBytes(source.readBytes()) != sha256HexBytes(destination.readBytes()) }
            .getOrDefault(true)
    }

    /**
     * Keeps only the currently selected font in the private managed Fonts
     * folder; older selections would otherwise stay mounted alongside it.
     * Only touches the app-private copy, never the font source (private
     * `mkxp_fonts/imported` or legacy read-only `JoiPlay/fonts`).
     */
    private fun pruneManagedFonts(managedFonts: File, keep: String?) {
        val children = managedFonts.listFiles() ?: return
        for (child in children) {
            if (child.name == keep) continue
            runCatching { child.delete() }
        }
    }

    internal fun resolveLegacyFont(setting: String, externalRoot: File): File? {
        val value = setting.trim()
        if (value.isEmpty()) return null
        val direct = File(value)
        if (direct.isFile) return direct
        val external = File(externalRoot, "JoiPlay/fonts/$value")
        return external.takeIf { it.isFile }
    }

    internal fun sha256Hex(value: String): String = sha256HexBytes(value.toByteArray(Charsets.UTF_8))

    private fun sha256HexBytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
