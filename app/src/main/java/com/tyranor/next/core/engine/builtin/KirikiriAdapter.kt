package com.tyranor.next.core.engine.builtin

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import bridge.KrSafMirror
import com.akira.tyranoemu.remote.Kirikiroid134
import com.akira.tyranoemu.remote.Kirikiroid139
import com.core.engine.KrkrStartupDialogPolicy
import com.core.engine.LaunchContract
import com.core.krkrwgpu3.KrkrWgpu3Activity
import com.core.nativeplugin.NativeRuntimePack
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.graphics.putGraphicsPolicyExtras
import com.tyranor.next.core.game.launch.EngineLauncher
import com.tyranor.next.core.game.launch.KrMirrorOverlayReader
import com.tyranor.next.core.game.launch.KrWgpu3Output
import com.tyranor.next.core.game.launch.LaunchFileCandidates
import com.tyranor.next.core.game.launch.LaunchResult
import com.tyranor.next.core.game.launch.MirrorPrepareStage
import com.tyranor.next.core.game.launch.krFontLaunchExtras
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.KrSaveDirectories
import com.tyranor.next.core.settings.EngineSettingsStore
import com.tyranor.next.core.settings.GraphicsCapabilities
import com.tyranor.next.core.settings.GraphicsFamily
import com.tyranor.next.core.settings.ImmutableFontImport
import com.tyranor.next.core.settings.PerGameSettingsStore
import com.tyranor.next.core.settings.ResolvedEngineSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "KirikiriAdapter"
private const val KR_LEGACY_PATCH_MARKER = "// TYRANOR_NEXT_KRKR_LEGACY_PATCH_V1"
private const val KR_FBF_STEAM_STUB_MARKER = "// TYRANOR_NEXT_FBF_STEAM_STUB_V1"

/** 内核优先于版本：krkrwgpu3 内核覆盖 1.3.4/1.3.9 选择，其余版本回落 Kirikiroid139。 */
internal fun krHostActivity(kernel: String, version: String): Class<*> = when {
    kernel == EngineSettingsStore.KERNEL_KRKRWGPU3 -> KrkrWgpu3Activity::class.java
    version == EngineSettingsStore.KR_134 -> Kirikiroid134::class.java
    else -> Kirikiroid139::class.java
}

internal fun krEngineVersionExtra(version: String): String = when (version) {
    EngineSettingsStore.KR_134 -> "1.3.4"
    else -> "1.3.9"
}

/**
 * krkrwgpu3 gameargs：首项为启动文件绝对路径，随后是渲染后端；存档目录已存在时追加
 * `-savedir`。传入 null 表示不追加，便于纯逻辑回归。
 */
internal fun buildKrkrWgpu3Args(
    launchEntry: String,
    output: KrWgpu3Output,
    saveDir: File?,
    filesDir: File? = null,
    fallbackFont: String = "",
    fontPercent: String = "100",
): ArrayList<String> {
    val args = arrayListOf(launchEntry, "-render=${output.renderer}")
    if (saveDir != null && saveDir.isDirectory) {
        args.add("-savedir=${saveDir.absolutePath}")
    }
    if (filesDir != null) {
        ImmutableFontImport.validatedWgpu3Font(filesDir, fallbackFont)?.let { args.add("-default-font=$it") }
    }
    val percent = EngineSettingsStore.resolveKrWgpu3FontPercent(fontPercent, "100").toInt()
    if (percent != 100) args.add("-font-scale=${percent / 100.0}")
    return args
}

internal val kirikiriAdapter = KirikiriAdapter()

/**
 * KIRIKIRI 宿主：吉里吉里2（1.3.4 / 1.3.9）与 krkrwgpu3 两个内核共用启动入口。
 * 可移动存储的 SAF 镜像与存档目录准备在 [prepareLaunch] 完成，本次尝试的镜像产物只通过
 * [BuiltinPrepareResult.krSafMirror] 传递；Intent 构建与 overlay/Steam 配置副作用在
 * [buildDispatchIntent] 内执行，不向适配器写入实例字段。
 */
internal class KirikiriAdapter : BuiltinEngineAdapter(
    EngineType.KIRIKIRI,
    BuiltinLaunchPlan(Kirikiroid139::class.java),
    mapOf(
        EngineSettingsStore.KR_134 to BuiltinLaunchPlan(Kirikiroid134::class.java),
        EngineSettingsStore.KERNEL_KRKRWGPU3 to
            BuiltinLaunchPlan(KrkrWgpu3Activity::class.java, NativeRuntimePack.PACK_KRKRWGPU3),
    ),
) {
    override suspend fun prepareLaunch(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        request: BuiltinPrepareRequest,
    ): BuiltinPrepareResult {
        val safMirror = if (GamePathUtils.isRemovableStoragePath(path)) {
            try {
                withContext(Dispatchers.IO) {
                    KrSafMirror.prepare(context.applicationContext, game.uri, path)
                }
            } catch (ce: CancellationException) {
                throw ce // 取消不是启动失败，原样传播给调用方
            } catch (t: Throwable) {
                // 只把类型化阶段交给 UI：底层异常 message/名称可能含原始路径，不写入日志或文案。
                // 非 PrepareException 的未知异常一律按「创建失败」上报（名称留空，
                // UI 回落到「未知路径」），因为此时连失败发生在哪一步都无法断言
                val failure = t as? KrSafMirror.PrepareException
                val stage = when (failure?.stage) {
                    KrSafMirror.Stage.SOURCE_UNRESOLVED -> MirrorPrepareStage.SOURCE_UNRESOLVED
                    KrSafMirror.Stage.EMPTY_MIRROR -> MirrorPrepareStage.EMPTY_MIRROR
                    else -> MirrorPrepareStage.CREATE_FAILED
                }
                Log.e(TAG, "prepare KRKR SAF mirror failed stage=${stage.name} type=${t.javaClass.simpleName}")
                return BuiltinPrepareResult(
                    failure = LaunchResult.Failure.KrkrMirrorPrepareFailed(
                        stage = stage,
                        name = failure?.name,
                    ),
                )
            }
        } else {
            null
        }
        if (safMirror != null) {
            val saveDir = File(safMirror.mirrorRoot, "savedata")
            if (!saveDir.isDirectory && !saveDir.mkdirs()) {
                return BuiltinPrepareResult(
                    failure = LaunchResult.Failure.KrkrMirrorSaveDirFailed(saveDir.absolutePath),
                )
            }
        } else {
            withContext(Dispatchers.IO) { ensureKrSaveDir(context, game, path, settings) }?.let {
                return BuiltinPrepareResult(failure = it)
            }
        }
        return BuiltinPrepareResult(krSafMirror = safMirror)
    }

    /** 同步纯 Intent 构造入口：不执行 overlay/Steam 配置写盘；真实启动走 [buildDispatchIntent]。 */
    override fun buildIntent(
        context: Context,
        path: String,
        game: ScanGame,
        settings: ResolvedEngineSettings,
    ): Intent = buildKirikiriIntent(
        context = context,
        path = path,
        game = game,
        safMirror = null,
        settings = settings,
        prepareOverlays = false,
    )

    override suspend fun buildDispatchIntent(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
        patchChoice: EngineLauncher.ArtemisPatchChoice?,
        prepared: BuiltinPrepareResult,
    ): BuiltinDispatchIntent = BuiltinDispatchIntent(
        intent = buildKirikiriIntent(
            context = context,
            path = path,
            game = game,
            safMirror = prepared.krSafMirror,
            settings = settings,
            prepareOverlays = true,
        ),
    )

    /**
     * KRKR 启动：按设置页选择的内核（krkrwgpu3 / 吉里吉里2）与引擎版本（auto/1.3.9/1.3.4）
     * 路由到对应引擎宿主，并注入字体、独立存档与渲染/内存偏好。
     */
    private fun buildKirikiriIntent(
        context: Context,
        path: String,
        game: ScanGame,
        safMirror: KrSafMirror.Prepared?,
        settings: ResolvedEngineSettings,
        prepareOverlays: Boolean,
    ): Intent {
        val gid = game.uri
        val needsSafFallback = GamePathUtils.isRemovableStoragePath(path)
        val kernel = settings.krKernel
        val skipStartupDialogs = settings.krSkipStartupDialogs
        val engineRoot = safMirror?.mirrorRoot?.absolutePath ?: path
        val pickedLaunchEntry = pickKrActivateEntry(engineRoot, game)
        if (kernel == EngineSettingsStore.KERNEL_KRKRWGPU3) {
            val output = KrWgpu3Output.resolve(settings.krRenderer)
            val saveDir = KrSaveDirectories.location(context, game, path, settings.krScopedSaveDir, safMirror?.mirrorRoot)
            val args = buildKrkrWgpu3Args(
                pickedLaunchEntry, output, saveDir, context.filesDir, settings.krWgpu3Font, settings.krWgpu3FontPercent,
            )
            // krkrwgpu3 内核：gameargs 首项为启动文件绝对路径，后续为 TVP 命令行参数
            return Intent(context, KrkrWgpu3Activity::class.java).apply {
                putGraphicsPolicyExtras(settings.krGraphics, GraphicsCapabilities.forRuntime(GraphicsFamily.KR, kernel, settings.krEngineVersion))
                putStringArrayListExtra(LaunchContract.GAME_ARGS, args)
                putExtra(LaunchContract.PATH, path)
                putExtra(LaunchContract.GAME_PATH, pickedLaunchEntry)
                putExtra(LaunchContract.PROJECT_ROOT, engineRoot)
                putExtra(LaunchContract.GAME_DIR, engineRoot)
                safMirror?.let {
                    putExtra(LaunchContract.SAF_FILE_FALLBACK, true)
                    putExtra(LaunchContract.SCOPED_SAVE_DIR, true)
                    putExtra(LaunchContract.SCOPED_SAVE_ROOT, saveDir.absolutePath)
                    putExtra(LaunchContract.SAF_MIRROR_ROOT, it.mirrorRoot.absolutePath)
                    putExtra(LaunchContract.SAF_MIRROR_INDEX, it.indexFile.absolutePath)
                    putExtra(LaunchContract.BASE_DOC, game.uri)
                }
                putExtra(LaunchContract.ROOT_URI, game.uri)
                putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
                putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_KRKRWGPU3)
                putExtra(KrkrStartupDialogPolicy.EXTRA_ENABLED, skipStartupDialogs)
                putExtra(LaunchContract.FOCUS, "true")
            }
        }
        val version = settings.krEngineVersion
        val activity = krHostActivity(kernel, version)
        val launchEntry = pickedLaunchEntry
        val scoped = settings.krScopedSaveDir
        val actualSaveRoot = KrSaveDirectories.location(context, game, path, scoped, safMirror?.mirrorRoot)
        val effectiveScoped = scoped || safMirror != null
        // 字体值与其作用域由 EngineSettingsResolver 统一解析（ResolvedEngineSettings），
        // 启动链只消费结果：覆盖存在→game scope 写游戏目录 XML；跟随全局→不带 scope extra
        // （无 scope extra=引擎按全局落点，兼容旧版 App）。注意旧版引擎会忽略 scope extra
        // 仍写全局 XML：新 App + 旧引擎的组合会退化为旧的全局泄漏行为，scope 语义依赖
        // 引擎与 App 一同更新，注释在此写明以免被读成"双向安全"。
        val defaultFont = settings.krDefaultFont
        val forceFont = settings.krForceDefaultFont
        val defaultFontGameScope = settings.krDefaultFontGameScope
        val forceFontGameScope = settings.krForceFontGameScope
        val mirrorOverlayReader = if (!prepareOverlays ||
            settings.krPatchOverlayMode == EngineSettingsStore.KR_PATCH_OVERLAY_OFF
        ) {
            null
        } else {
            safMirror?.let { createKrMirrorOverlayReader(context, it) }
        }
        val patchOverlay = if (prepareOverlays) {
            prepareKrPatchOverlay(context, engineRoot, settings.krPatchOverlayMode, mirrorOverlayReader, isMirror = safMirror != null)
        } else {
            null
        }
        val steamConfigOverlay = if (prepareOverlays) {
            prepareKrSteamConfigOverlay(context, engineRoot, settings.krPatchOverlayMode, mirrorOverlayReader)
        } else {
            null
        }
        return Intent(context, activity).apply {
            // KR2 引擎把 path 视为“启动条目”，gamedir = path 的父目录。
            putExtra(LaunchContract.PATH, launchEntry)
            putExtra(LaunchContract.GAME_PATH, launchEntry)
            putExtra(LaunchContract.PROJECT_ROOT, engineRoot)
            putExtra(LaunchContract.GAME_DIR, engineRoot)
            putExtra(LaunchContract.ORIGINAL_PROJECT_ROOT, path)
            putExtra(LaunchContract.GAME_SAVE_ROOT, actualSaveRoot.absolutePath)
            putExtra(LaunchContract.ROOT_URI, game.uri)
            putExtra(LaunchContract.LAUNCH_TARGET, game.launchTarget)
            putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_KIRIKIROID2)
            putExtra(KrkrStartupDialogPolicy.EXTRA_ENABLED, skipStartupDialogs)
            putExtra(LaunchContract.SAF_FILE_FALLBACK, needsSafFallback)
            patchOverlay?.let {
                putExtra(LaunchContract.KR_PATCH_OVERLAY_TARGET, it.targetPatch.absolutePath)
                putExtra(LaunchContract.KR_PATCH_OVERLAY_PATH, it.overlayPatch.absolutePath)
                putExtra(LaunchContract.KR_PATCH_OVERLAY_MODE, it.mode)
            }
            steamConfigOverlay?.let {
                putExtra(LaunchContract.KR_STEAM_CONFIG_OVERLAY_TARGET, it.targetConfig.absolutePath)
                putExtra(LaunchContract.KR_STEAM_CONFIG_OVERLAY_PATH, it.overlayConfig.absolutePath)
            }
            safMirror?.let {
                putExtra(LaunchContract.BASE_DOC, game.uri)
                putExtra(LaunchContract.SAF_MIRROR_ROOT, it.mirrorRoot.absolutePath)
                putExtra(LaunchContract.SAF_MIRROR_INDEX, it.indexFile.absolutePath)
                putExtra(LaunchContract.SAF_MIRROR_FILES, it.fileCount)
            }
            putExtra(LaunchContract.SCOPED_SAVE_DIR, effectiveScoped)
            if (effectiveScoped) {
                putExtra(LaunchContract.SCOPED_SAVE_ROOT, actualSaveRoot.absolutePath)
            }
            putExtra(LaunchContract.FOCUS, "true")
            // 引擎版本
            putExtra(LaunchContract.KR_ENGINE_VERSION, krEngineVersionExtra(version))
            // 字体偏好：四个字体 extras（DEFAULT_FONT/FORCE_DEFAULT_FONT 与两个全局参照
            // FONT_GLOBAL_*）必须无条件注入。引擎侧 applyFontPreferences 仅在 hasExtra 时
            // 执行写入/按所有权标记清理——若仅在非空/为真时注入，用户关闭强制或清空字体
            // 后引擎 XML 里的旧值会永久残留（issue #74「换字体无法生效」的根因：残留的
            // force_default_font=1 一直压住新设置的字体）；全局参照的恒下发同样是引擎侧
            // hasExtra 回收门控的判据，按需下发会静默破坏升级自愈。
            // scope：单游戏覆盖（含 ""=内置字体）带 FONT_SCOPE_*="game" 写游戏目录 XML；
            // 跟随全局不带 scope extra=按全局落点（兼容旧版 App；旧版引擎忽略 scope extra
            // 会退化重泄漏，见上方说明）。
            // 装配逻辑抽为纯函数（见 krFontLaunchExtras），JVM 用例锚定 extra 组合与 Boolean 类型。
            krFontLaunchExtras(defaultFont, defaultFontGameScope, forceFont, forceFontGameScope,
                settings.krGlobalDefaultFont, settings.krGlobalForceFont)
                .forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putExtra(key, value)
                        is String -> putExtra(key, value)
                        // 新增 extra 类型必须同步此分支：静默丢弃会产出类型不匹配的启动契约
                        else -> error("krFontLaunchExtras: unexpected extra value type for $key")
                    }
                }
            putGraphicsPolicyExtras(settings.krGraphics, GraphicsCapabilities.forRuntime(GraphicsFamily.KR, kernel, settings.krEngineVersion))
            // 渲染/内存偏好 JSON：单游戏覆盖 与 全局 逐键合并；字段映射由 KrRenderPrefs 单一来源提供
            runCatching {
                putExtra(LaunchContract.KR_ENGINE_PREFS, EngineSettingsStore.buildKrEnginePrefsJson(context) { pref ->
                    PerGameSettingsStore.getStr(context, gid, pref.overrideField)?.trim()
                })
            }.onFailure { Log.w(TAG, "build krkr_engine_prefs failed", it) }
        }
    }

    private fun ensureKrSaveDir(
        context: Context,
        game: ScanGame,
        path: String,
        settings: ResolvedEngineSettings,
    ): LaunchResult.Failure? {
        val scoped = settings.krScopedSaveDir
        val saveDir = KrSaveDirectories.resolve(context, game, path, scoped)
            ?: return LaunchResult.Failure.KrkrSaveDirUnavailable(
                KrSaveDirectories.scoped(context.filesDir, game.uri).absolutePath, scoped,
            )
        if (saveDir.isDirectory) return null
        if (saveDir.exists()) return LaunchResult.Failure.KrkrSavePathNotDirectory(saveDir.absolutePath)
        if (saveDir.mkdirs() || saveDir.isDirectory) return null
        if (!scoped && ensureKrGameSaveDirViaSaf(context, game, path)) return null
        return LaunchResult.Failure.KrkrSaveDirUnavailable(saveDir.absolutePath, scoped)
    }

    private fun ensureKrGameSaveDirViaSaf(context: Context, game: ScanGame, path: String): Boolean {
        return try {
            val saveDir = DocumentFile.fromTreeUri(context.applicationContext, Uri.parse(game.uri))
                ?.takeIf { it.isDirectory }
                ?.findFile("savedata")
                ?: DocumentFile.fromTreeUri(context.applicationContext, Uri.parse(game.uri))
                    ?.takeIf { it.isDirectory }
                    ?.createDirectory("savedata")
            if (saveDir?.isDirectory == true) return true
            EngineLauncher.createSafDirectoryForStoragePath(context, "$path/savedata")
        } catch (_: Throwable) {
            EngineLauncher.createSafDirectoryForStoragePath(context, "$path/savedata")
        }
    }

    /**
     * 为 KR2 挑选“启动条目”路径（让 gamedir = path 的父目录 = 游戏目录）。优先：launchTarget
     * 指定的 xp3 → 目录内 data.xp3/startup.tjs 等常见启动条目 → 任意一个 xp3 → 目录本身。
     */
    private fun pickKrActivateEntry(path: String, game: ScanGame): String {
        val files = java.io.File(path).listFiles()
            ?.filter { it.isFile }
            .orEmpty()

        // 用户通过“启动文件”手动指定的入口优先（文件不存在时回退自动逻辑）
        game.launchFile?.takeIf { it.isNotBlank() }?.let { manual ->
            val exact = java.io.File(path, manual)
            val f = if (exact.isFile) exact else java.io.File(path, manual.lowercase(Locale.ROOT))
            if (f.isFile) return f.absolutePath
        }

        // 脚本/主启动归档优先（此类 xp3 内含 start.ks / FirstConductor 等启动脚本），
        // 避开 bgimage/bgm/video/voice 等纯素材档。
        LaunchFileCandidates.KR_PREFERRED_NAMES.forEach { name ->
            files.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it.absolutePath }
        }

        // launchTarget 若存在且非素材档，作为候选用
        val target = game.launchTarget.takeIf { LaunchFileCandidates.isLaunchTargetCandidate(it) }
        if (target != null) {
            val exact = java.io.File(path, target)
            val f = if (exact.isFile) exact else java.io.File(path, target.lowercase(Locale.ROOT))
            if (f.isFile) return f.absolutePath
        }

        // 兜底：任意非 bg* 的 xp3
        files.firstOrNull {
            it.name.lowercase().endsWith(".xp3") && !it.name.lowercase().startsWith("bg")
        }?.let { return it.absolutePath }

        return path
    }

    private data class KrPatchCleanupResult(
        val patchFile: File,
        val bytes: ByteArray,
        val hadUserContent: Boolean,
        val cleanedManagedBlock: Boolean,
        val hadManagedMarker: Boolean,
        /** 镜像占位的 patch.tjs 经 SAF 读取失败：真实内容不可判定，必须跳过 overlay 合成。 */
        val mirrorReadFailed: Boolean = false,
    )

    private data class KrPatchOverlay(
        val targetPatch: File,
        val overlayPatch: File,
        val mode: String,
    )

    private data class KrSteamConfigOverlay(
        val targetConfig: File,
        val overlayConfig: File,
    )

    /**
     * 生成 KRKR 虚拟 patch.tjs overlay。
     *
     * 不再直接向用户游戏目录写入兼容脚本；只在 app 私有目录生成合成 patch.tjs，
     * 再由 KRKR 文件 hook 在读取游戏 patch.tjs 时做只读重定向。
     *
     * SD 卡镜像游戏的本体 patch.tjs 在镜像里是 0 字节占位：用户 patch 检测必须经
     * SAF 索引读真实内容，否则会把游戏自带的 patch.tjs（含插件引导）误判为不存在、
     * 用基础 overlay 顶掉，游戏插件链失效（issue #129 的 GamepadPort 崩溃）。
     */
    private fun prepareKrPatchOverlay(context: Context, engineRoot: String, mode: String, mirrorReader: KrMirrorOverlayReader?, isMirror: Boolean): KrPatchOverlay? {
        if (mode == EngineSettingsStore.KR_PATCH_OVERLAY_OFF) {
            // Preserve legacy local managed-block cleanup when overlays are disabled.
            // Mirror placeholders must never be inspected as source patch contents here.
            if (!isMirror) cleanupTyranorManagedKrPatchScript(File(engineRoot), null)
            return null
        }
        val root = File(engineRoot)
        if (!root.isDirectory || engineRoot.startsWith("content://")) return null
        val cleanup = cleanupTyranorManagedKrPatchScript(root, mirrorReader)
        if (cleanup?.mirrorReadFailed == true) {
            Log.i(TAG, "KRKR patch overlay skipped: mirror patch.tjs unreadable via SAF")
            return null
        }
        val hasSteamPlugin = rootContainsFbfSteamPlugin(root)
        val force = mode == EngineSettingsStore.KR_PATCH_OVERLAY_FORCE
        val includeBasicPatch = force || cleanup?.hadUserContent != true
        val includeSteamStub = hasSteamPlugin && (force || mode == EngineSettingsStore.KR_PATCH_OVERLAY_AUTO)
        if (!includeBasicPatch && !includeSteamStub) {
            Log.i(TAG, "KRKR patch overlay skipped mode=$mode userPatch=true steam=false")
            return null
        }

        val additionsText = buildString {
            if (includeBasicPatch) append(krBasicPatchOverlayScript())
            if (includeSteamStub) append(krFbfSteamStubScript())
        }
        val baseBytes = if (force || includeSteamStub) cleanup?.bytes ?: ByteArray(0) else ByteArray(0)
        val patchCharset = detectKrPatchCharset(baseBytes)
        val additions = additionsText.toByteArray(patchCharset)
        if (additions.isEmpty()) return null

        val output = ByteArrayOutputStream(baseBytes.size + additions.size + 4).apply {
            if (baseBytes.isNotEmpty()) {
                write(baseBytes)
                write("\n".toByteArray(patchCharset))
            }
            write(additions)
        }.toByteArray()

        return runCatching {
            val overlayDir = File(File(context.filesDir, "krkr_patch_overlay"), GamePathUtils.safeSaveName(engineRoot))
            if (!overlayDir.isDirectory && !overlayDir.mkdirs()) {
                Log.w(TAG, "KRKR patch overlay directory unavailable")
                return null
            }
            val overlay = File(overlayDir, "patch.tjs")
            overlay.writeBytes(output)
            val target = File(root, "patch.tjs")
            Log.i(
                TAG,
                "KRKR patch overlay prepared mode=$mode basic=$includeBasicPatch steam=$includeSteamStub userPatch=${cleanup?.hadUserContent == true} bytes=${output.size}",
            )
            KrPatchOverlay(target, overlay, mode)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Log.w(TAG, "KRKR patch overlay prepare failed", error)
        }.getOrNull()
    }

    /**
     * 部分 Windows Steam 版 KRKR 移植包会带 ds.ini，并用 Language=xxx 决定 UI 语言。
     * 不直接修改用户游戏目录，只在 app 私有目录生成 schinese 版本并由 NativeBridge 只读映射。
     * SD 镜像下 ds.ini 是 0 字节占位：经 SAF 索引读真实内容做基底；读不到真实内容时
     * 不生成 overlay（最小配置会顶掉真实 ds.ini 的其余配置，比没有更糟）。
     */
    private fun prepareKrSteamConfigOverlay(
        context: Context,
        engineRoot: String,
        mode: String,
        mirrorReader: KrMirrorOverlayReader?,
    ): KrSteamConfigOverlay? {
        val root = File(engineRoot)
        if (!root.isDirectory || engineRoot.startsWith("content://") || !rootContainsFbfSteamPlugin(root)) return null
        if (mode == EngineSettingsStore.KR_PATCH_OVERLAY_OFF) return null

        val config = File(root, "ds.ini")
        if (!config.isFile && mirrorReader == null) return null
        return runCatching {
            val localSize = if (config.isFile) config.length() else 0L
            val mirrored = if (localSize == 0L && mirrorReader != null) {
                mirrorReader.read("ds.ini", 1024 * 1024)
            } else {
                null
            }
            when (mirrored) {
                KrMirrorOverlayReader.Result.Absent -> return null
                KrMirrorOverlayReader.Result.Unavailable -> {
                    Log.w(TAG, "KRKR ds.ini source unreadable, skipping steam config overlay")
                    return null
                }
                else -> Unit
            }
            val bytes = (mirrored as? KrMirrorOverlayReader.Result.Content)?.bytes ?: config.readBytes()
            val charset = detectKrPatchCharset(bytes)
            val text = bytes.toString(charset)
            val languageRegex = Regex("(?im)^(\\s*Language\\s*=\\s*)[^\\r\\n]*")
            val patched = if (languageRegex.containsMatchIn(text)) {
                languageRegex.replace(text) { match ->
                    "${match.groupValues[1]}schinese"
                }
            } else {
                text.trimEnd() + "\nLanguage=schinese\n"
            }
            if (patched == text) return null
            val overlayDir = File(File(context.filesDir, "krkr_config_overlay"), GamePathUtils.safeSaveName(engineRoot))
            if (!overlayDir.isDirectory && !overlayDir.mkdirs()) {
                Log.w(TAG, "KRKR Steam config overlay directory unavailable")
                return null
            }
            val overlay = File(overlayDir, "ds.ini")
            overlay.writeText(patched, charset)
            Log.i(TAG, "KRKR Steam config overlay prepared")
            KrSteamConfigOverlay(config, overlay)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Log.w(TAG, "KRKR Steam config overlay prepare failed", error)
        }.getOrNull()
    }

    /**
     * 清理历史版本向游戏目录 patch.tjs 写入的精确托管块，并返回清理后的原始 patch
     * 内容供 overlay 合成。
     */
    private fun cleanupTyranorManagedKrPatchScript(root: File, mirrorReader: KrMirrorOverlayReader?): KrPatchCleanupResult? {
        val patch = File(root, "patch.tjs")
        if (!patch.isFile && mirrorReader == null) return null
        return runCatching {
            // A missing placeholder is not proof that the source bootstrap is absent.
            // Only a successful SAF absence probe permits synthesis of the basic patch.
            val localSize = if (patch.isFile) patch.length() else 0L
            val mirrored = if (localSize == 0L && mirrorReader != null) {
                mirrorReader.read("patch.tjs", 4 * 1024 * 1024)
            } else {
                null
            }
            if (mirrored == KrMirrorOverlayReader.Result.Absent) return null
            if (mirrored == KrMirrorOverlayReader.Result.Unavailable) {
                Log.w(TAG, "KRKR patch.tjs source unreadable, skipping overlay synthesis")
                return KrPatchCleanupResult(
                    patchFile = patch,
                    bytes = ByteArray(0),
                    hadUserContent = false,
                    cleanedManagedBlock = false,
                    hadManagedMarker = false,
                    mirrorReadFailed = true,
                )
            }
            val safBytes = (mirrored as? KrMirrorOverlayReader.Result.Content)?.bytes
            val original = safBytes ?: patch.readBytes()
            val blocks = listOf(
                krLegacyPatchScript(fontScale = 1.0f),
                krFbfSteamStubScript(),
            )
            var cleaned = original
            blocks.forEach { block ->
                cleaned = removeAllByteSequences(cleaned, block.toByteArray(Charsets.UTF_8))
                cleaned = removeAllByteSequences(cleaned, block.toByteArray(Charsets.UTF_16LE))
            }
            if (safBytes == null && !cleaned.contentEquals(original)) {
                patch.writeBytes(cleaned)
                Log.i(TAG, "KRKR managed patch.tjs block cleaned bytes=${original.size - cleaned.size}")
            } else if (
                original.containsByteSequence(KR_LEGACY_PATCH_MARKER.toByteArray(Charsets.UTF_8)) ||
                original.containsByteSequence(KR_FBF_STEAM_STUB_MARKER.toByteArray(Charsets.UTF_8)) ||
                original.containsByteSequence(KR_LEGACY_PATCH_MARKER.toByteArray(Charsets.UTF_16LE)) ||
                original.containsByteSequence(KR_FBF_STEAM_STUB_MARKER.toByteArray(Charsets.UTF_16LE))
            ) {
                Log.w(TAG, "KRKR managed patch.tjs marker found but exact block did not match; left untouched")
            }
            KrPatchCleanupResult(
                patchFile = patch,
                bytes = cleaned,
                hadUserContent = EngineLauncher.hasMeaningfulPatchContent(cleaned),
                cleanedManagedBlock = !cleaned.contentEquals(original),
                hadManagedMarker = original.containsByteSequence(KR_LEGACY_PATCH_MARKER.toByteArray(Charsets.UTF_8)) ||
                    original.containsByteSequence(KR_FBF_STEAM_STUB_MARKER.toByteArray(Charsets.UTF_8)) ||
                    original.containsByteSequence(KR_LEGACY_PATCH_MARKER.toByteArray(Charsets.UTF_16LE)) ||
                    original.containsByteSequence(KR_FBF_STEAM_STUB_MARKER.toByteArray(Charsets.UTF_16LE)),
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Log.w(TAG, "KRKR managed patch.tjs cleanup failed", error)
        }.getOrNull()
    }

    /** Build the bounded reader from the engine payload without reparsing the resource index. */
    private fun createKrMirrorOverlayReader(context: Context, prepared: KrSafMirror.Prepared): KrMirrorOverlayReader =
        KrMirrorOverlayReader.fromPrepared(prepared) { uri -> context.contentResolver.openInputStream(Uri.parse(uri)) }

    private fun rootContainsFbfSteamPlugin(root: File): Boolean {
        val files = root.listFiles() ?: return false
        return files.any { file ->
            file.isFile && file.name.equals("FBFSteamPlugin.dll", ignoreCase = true)
        }
    }

    private fun krBasicPatchOverlayScript(): String = """
        |
        |
        |// TYRANOR_NEXT_KRKR_PATCH_OVERLAY_V1
        |System.setArgument("-debugwin","no");
        |Plugins.link("kirikiroid2.dll");
        |
    """.trimMargin()

    private fun krLegacyPatchScript(fontScale: Float): String = """
        |
        |
        |$KR_LEGACY_PATCH_MARKER
        |System.setArgument("-debugwin","no");
        |Plugins.link("kirikiroid2.dll");
        |with(Font) {
        |global._origFontHeightProp = &.height;
        |property hook_font_height {
        |setter(v) { global._origFontHeightProp = v * $fontScale; }
        |getter { return global._origFontHeightProp; }
        |}
        |&.height = &(hook_font_height incontextof null);
        |}
        |
    """.trimMargin()

    private fun detectKrPatchCharset(bytes: ByteArray): Charset {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return Charsets.UTF_16LE
            if (b0 == 0xFE && b1 == 0xFF) return Charsets.UTF_16BE
        }
        val sampleSize = bytes.size.coerceAtMost(512)
        if (sampleSize >= 16) {
            var evenZeros = 0
            var oddZeros = 0
            for (i in 0 until sampleSize) {
                if (bytes[i].toInt() == 0) {
                    if (i % 2 == 0) evenZeros++ else oddZeros++
                }
            }
            if (oddZeros > sampleSize / 4 && oddZeros > evenZeros * 2) return Charsets.UTF_16LE
            if (evenZeros > sampleSize / 4 && evenZeros > oddZeros * 2) return Charsets.UTF_16BE
        }
        return Charsets.UTF_8
    }

    private fun krFbfSteamStubScript(): String = """
        |
        |
        |$KR_FBF_STEAM_STUB_MARKER
        |class CFBFSteam {
        |function CFBFSteam() {}
        |function finalize() {}
        |function Init() { return true; }
        |function Shutdown() { return true; }
        |function RestartAppIfNecessary(appId) { return false; }
        |function IsSteamRunning() { return true; }
        |function IsSubscribed() { return true; }
        |function IsSubscribedApp(appId) { return true; }
        |function IsDLCInstalled(appId) { return true; }
        |function GetUserLanguage() { return "schinese"; }
        |function GetCurrentGameLanguage() { return "schinese"; }
        |function GetAvailableGameLanguages() { return "schinese,english,japanese"; }
        |function GetPersonaName() { return "Tyranor"; }
        |function GetAppID() { return 0; }
        |function GetSteamID() { return "0"; }
        |function SetAchievement(name) { return true; }
        |function ClearAchievement(name) { return true; }
        |function GetAchievement(name) { return false; }
        |function IndicateAchievementProgress(name, current, max) { return true; }
        |function StoreStats() { return true; }
        |function ResetAllStats(achievementsToo) { return true; }
        |function SetStat(name, value) { return true; }
        |function GetStat(name) { return 0; }
        |function IsOverlayEnabled() { return false; }
        |function ActivateGameOverlay(dialog) { return false; }
        |function ActivateGameOverlayToWebPage(url) { return false; }
        |}
        |global.FBFSteam = new CFBFSteam();
        |
    """.trimMargin()

    private fun removeAllByteSequences(source: ByteArray, needle: ByteArray): ByteArray {
        if (source.isEmpty() || needle.isEmpty()) return source
        var index = source.indexOfByteSequence(needle, startIndex = 0)
        if (index < 0) return source
        val out = ByteArrayOutputStream(source.size)
        var cursor = 0
        while (index >= 0) {
            out.write(source, cursor, index - cursor)
            cursor = index + needle.size
            index = source.indexOfByteSequence(needle, startIndex = cursor)
        }
        out.write(source, cursor, source.size - cursor)
        return out.toByteArray()
    }

    private fun ByteArray.containsByteSequence(needle: ByteArray): Boolean =
        indexOfByteSequence(needle, startIndex = 0) >= 0

    private fun ByteArray.indexOfByteSequence(needle: ByteArray, startIndex: Int): Int {
        if (needle.isEmpty()) return startIndex.coerceIn(0, size)
        val max = size - needle.size
        var i = startIndex.coerceAtLeast(0)
        while (i <= max) {
            var j = 0
            while (j < needle.size && this[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }
}
