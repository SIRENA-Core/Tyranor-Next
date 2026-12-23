package com.tyranor.next.core.game.launch

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.core.engine.LaunchContract
import com.tyranor.next.core.game.model.CmvsPaths
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.settings.ImmutableFontImport
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * CMVS launch-side file contract.  The engine only reads the top-level
 * `filesDir/launch.cfg`; the App is the sole writer and uses an atomic rename.
 */
object CmvsLaunchFiles {
    private const val TOKEN_PREFIX = "token="
    private val profileIdPattern = Regex("[a-z0-9_-]{1,128}")

    private const val DEFAULT_FONT = "DroidSansFallback.ttf"
    private const val FONT_SHA256 = "76aafe35ec7b42188704ac45c8e9cdcc023296c9fa1e786c8f14e0fc1b7c048f"

    internal data class Font(val path: String, val face: Int)

    internal fun ensureFont(context: Context, override: String?, global: String, face: Int): Font? {
        if (override != "") {
            for (path in listOfNotNull(override, global)) {
                val valid = fontPathOrNull { CmvsPaths.validatedFont(context.filesDir, path) }
                if (valid != null) return Font(valid, face)
            }
        }
        return fontPathOrNull { bundledFont(context) }?.let { Font(it, 0) }
    }

    private inline fun fontPathOrNull(resolve: () -> String?): String? = try {
        resolve()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun bundledFont(context: Context): String? {
        val directory = CmvsPaths.fontDir(context.filesDir.canonicalFile)
        if (directory.canonicalFile != directory) return null
        val target = File(directory, "cmvs-$DEFAULT_FONT")
        if (target.canonicalFile != target) return null
        if (target.isFile && target.canRead() && matchesAsset(target)) return target.path
        val staged = ImmutableFontImport.import(
            directory = directory,
            displayName = DEFAULT_FONT,
            input = { context.assets.open(DEFAULT_FONT) },
            validate = ::matchesAsset,
        )?.let(::File) ?: return null
        if (staged.renameTo(target)) return target.path
        staged.delete()
        return null
    }

    private fun matchesAsset(file: File): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHexString() == FONT_SHA256
    }

    fun write(
        context: Context,
        game: ScanGame,
        gameDirectory: File,
        fontPath: String,
        fontFace: Int,
        profileId: String?,
        token: String,
    ): Boolean {
        if (token.isBlank() || token.any { it == '\n' || it == '\r' }) return false
        if (profileId != null && !profileIdPattern.matches(profileId)) return false
        val filesDir = context.filesDir
        val font = File(fontPath).canonicalFile
        if (!font.startsWith(filesDir.canonicalFile)) {
            Log.e("CmvsLaunch", "write: font outside filesDir font=${font.absolutePath}")
            return false
        }
        val relativeFont = font.relativeTo(filesDir.canonicalFile).invariantSeparatorsPath
        if (relativeFont.startsWith("../") || relativeFont.contains("..")) {
            Log.e("CmvsLaunch", "write: font not under filesDir relative=$relativeFont")
            return false
        }
        val gamePath = gameDirectory.absolutePath
        if (gamePath.any { it == '\n' || it == '\r' }) {
            Log.e("CmvsLaunch", "write: game path contains newline")
            return false
        }
        val user = CmvsPaths.userDataDir(filesDir, game.uri).absoluteFile
        if (!user.isDirectory && !user.mkdirs()) return false
        if (user.absolutePath.any { it == '\n' || it == '\r' }) return false
        if (fontFace !in 0..1024) return false
        val config = buildString {
            append("game=").append(gamePath).append('\n')
            append("user=").append(user.absolutePath).append('\n')
            append("font=").append(relativeFont).append('\n')
            append("face=").append(fontFace).append('\n')
            if (profileId != null) append("profile=").append(profileId).append('\n')
            append(TOKEN_PREFIX).append(token).append('\n')
        }.toByteArray(StandardCharsets.UTF_8)
        if (config.size > LaunchContract.CMVS_LAUNCH_CONFIG_MAX_BYTES) return false
        val target = CmvsPaths.launchConfig(filesDir)
        val temporary = File(filesDir, "launch.cfg.tmp")
        return try {
            temporary.writeBytes(config)
            val installed = temporary.renameTo(target) || run {
                target.delete()
                temporary.renameTo(target)
            }
            if (!installed || !target.isFile || target.length() != config.size.toLong()) {
                Log.e("CmvsLaunch", "write: atomic rename failed target=$target")
                return false
            }
            File(filesDir, "launch-error.txt").delete()
            true
        } catch (t: Exception) {
            Log.e("CmvsLaunch", "write failed tmp=${temporary.absolutePath}", t)
            false
        } finally {
            temporary.delete()
        }
    }

    fun isRunning(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val expected = context.packageName + ":cmvs"
        return try {
            manager.runningAppProcesses.orEmpty().any {
                it.processName == expected && it.uid == android.os.Process.myUid()
            }
        } catch (_: Exception) {
            false
        }
    }
}

/** Launch-time validation that does not require the native engine. */
object CmvsPreflight {
    private const val MAX_KEY_CFG_BYTES = 65536

    fun check(
        context: Context,
        game: ScanGame,
        gameDirectory: File,
        fontPath: String?,
        fontFace: Int,
    ): LaunchResult.Failure? {
        val data = File(gameDirectory, "data")
        val pack = File(data, "pack")
        if (!data.isDirectory || !pack.isDirectory) return LaunchResult.Failure.CmvsGameLayoutInvalid
        if (!File(pack, "script.cpz").isFile) return LaunchResult.Failure.CmvsGameLayoutInvalid
        val start = CmvsPaths.startScriptNames.filter { File(pack, it).isFile }.singleOrNull()
            ?: return LaunchResult.Failure.CmvsGameLayoutInvalid
        if (start != CmvsPaths.CVNS_START_SCRIPT && !hasValidKeyConfig(gameDirectory)) {
            return LaunchResult.Failure.CmvsGameLayoutInvalid
        }
        if (fontPath.isNullOrBlank() || !File(fontPath).isFile) {
            return LaunchResult.Failure.CmvsFontUnavailable
        }
        if (fontFace !in 0..1024) return LaunchResult.Failure.CmvsFontUnavailable
        val user = CmvsPaths.userDataDir(context.filesDir, game.uri)
        if (!user.isDirectory && !user.mkdirs()) {
            return LaunchResult.Failure.CmvsUserDataDirUnavailable
        }
        val hasVulkan = context.packageManager.hasSystemFeature(
            PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL,
        )
        if (!hasVulkan) return LaunchResult.Failure.CmvsVulkanUnavailable
        return null
    }

    private fun hasValidKeyConfig(gameDirectory: File): Boolean {
        val exact = File(gameDirectory, "key.cfg")
        val keyConfig = if (exact.exists()) exact else {
            gameDirectory.listFiles()
                ?.filter { file ->
                    file.name.all { it.code <= 0x7f } && file.name.equals(exact.name, ignoreCase = true)
                }
                ?.minByOrNull { it.name }
                ?: return false
        }
        if (!keyConfig.isFile || keyConfig.length() > MAX_KEY_CFG_BYTES) return false
        return try {
            keyConfig.inputStream().buffered().use { input ->
                repeat(MAX_KEY_CFG_BYTES + 1) { offset ->
                    val byte = input.read()
                    if (byte == -1) return true
                    if (byte > 0x7f || offset == MAX_KEY_CFG_BYTES) return false
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }
}
