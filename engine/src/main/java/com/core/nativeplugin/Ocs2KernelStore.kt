package com.core.nativeplugin

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Stores a user-downloaded ocs2 runtime pair (`libcs2_player_android.so` + `libc++_shared.so`)
 * separately from the APK-bundled runtime pack. Restore retires both libraries together.
 *
 * 按 D12 不提供本地导入，按 D10/D13 不保存或校验宿主契约版本。
 */
object Ocs2KernelStore {
    private const val TAG = "Ocs2KernelStore"
    private const val ENGINE_LIBRARY = "libcs2_player_android.so"
    private const val CXX_LIBRARY = "libc++_shared.so"
    private const val META = "kernel.properties"
    private const val ACTIVE = "active"
    private val RELEASE_PATTERN = Regex("native-arm64-[0-9a-f]{7}-[0-9]+|v(?:0|[1-9][0-9]*)(?:[.](?:0|[1-9][0-9]*)){2}")

    fun isValidRelease(release: String): Boolean = RELEASE_PATTERN.matches(release)
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")

    data class Kernel(
        val release: String,
        val engineSha256: String,
        val cxxSha256: String,
        val active: Boolean,
    )

    internal val files = DownloadedKernelFiles(NativeRuntimePack.PACK_OCS2, ENGINE_LIBRARY, CXX_LIBRARY)

    fun inUse(context: Context): Boolean = files.inUse(context)

    private fun dir(context: Context) = files.dir(context)

    fun engineLibraryFile(context: Context): File = File(dir(context), ENGINE_LIBRARY)

    fun cxxLibraryFile(context: Context): File = File(dir(context), CXX_LIBRARY)

    /**
     * Currently active downloaded runtime, or null when meta is invalid, either library is
     * missing, or the active marker is absent. Digests are verified separately by [isIntact] /
     * [verifiedActive] and during launch preparation.
     */
    fun active(context: Context): Kernel? {
        val directory = dir(context)
        if (!File(directory, ACTIVE).isFile) return null
        val kernel = readMeta(directory) ?: return null
        if (!File(directory, ENGINE_LIBRARY).isFile || !File(directory, CXX_LIBRARY).isFile) return null
        return kernel.copy(active = true)
    }

    /** Installed pair, including legacy or deferred cleanup candidates. */
    fun installed(context: Context): Kernel? {
        val directory = dir(context)
        val kernel = readMeta(directory) ?: return null
        if (!File(directory, ENGINE_LIBRARY).isFile || !File(directory, CXX_LIBRARY).isFile) return null
        return kernel.copy(active = File(directory, ACTIVE).isFile)
    }

    /** APK-bundled ocs2 runtime identity resolved at build time. */
    fun bundled(): Kernel = Kernel(
        release = Ocs2RuntimeInfo.RELEASE,
        engineSha256 = Ocs2RuntimeInfo.ENGINE_SHA256,
        cxxSha256 = Ocs2RuntimeInfo.CXX_SHA256,
        active = false,
    )

    fun bundled(context: Context): Kernel = bundled()

    /** True when both downloaded libraries exist in [kernel] and match their recorded digests. */
    fun isIntact(context: Context, kernel: Kernel): Boolean {
        val directory = dir(context)
        return digestMatches(File(directory, ENGINE_LIBRARY), kernel.engineSha256) &&
            digestMatches(File(directory, CXX_LIBRARY), kernel.cxxSha256)
    }

    fun verifiedActive(context: Context): Kernel? = try {
        files.locked(context) { verifiedActiveLocked(context) }
    } catch (_: IOException) {
        null
    }

    internal fun verifiedActiveLocked(context: Context): Kernel? {
        if (!hasActiveMarker(context)) return null
        val kernel = active(context)
        if (kernel != null) {
            // A transient read error does not establish corruption.
            val engine = sha256Hex(engineLibraryFile(context)) ?: return null
            val cxx = sha256Hex(cxxLibraryFile(context)) ?: return null
            if (engine == kernel.engineSha256 && cxx == kernel.cxxSha256) return kernel
        }
        // Clear only the generation we inspected, before another install can publish its marker.
        runCatching { Log.w(TAG, "Invalid downloaded ocs2 kernel, falling back to bundled") }
        files.restoreLocked(context)
        return null
    }

    fun sha256Hex(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (_: IOException) {
        null
    }

    fun digestMatches(file: File, expected: String): Boolean = sha256Hex(file) == expected

    /** Marks an installed, digest-verified downloaded pair as active without touching bundled data. */
    fun activate(
        context: Context,
        release: String,
        engineSha256: String,
        cxxSha256: String,
        beginCommit: () -> Unit = {},
    ): Boolean = try {
        files.locked(context) {
            val kernel = installed(context) ?: return@locked false
            if (kernel.release != release || kernel.engineSha256 != engineSha256 ||
                kernel.cxxSha256 != cxxSha256 || !isIntact(context, kernel)
            ) return@locked false
            beginCommit()
            File(dir(context), ACTIVE).writeText("")
            true
        }
    } catch (e: IOException) {
        Log.w(TAG, "Cannot activate downloaded ocs2 kernel", e)
        false
    }

    fun useBundled(context: Context): Boolean = try {
        files.locked(context) { files.restoreLocked(context) }
        true
    } catch (e: IOException) {
        Log.w(TAG, "Cannot switch ocs2 back to bundled kernel", e)
        false
    }

    fun hasActiveMarker(context: Context): Boolean = File(dir(context), ACTIVE).isFile

    /**
     * Installs a digest-verified pair and activates it atomically. Both libraries come from the
     * same release; the bundled runtime pack is never modified or deleted.
     *
     * The previous downloaded pair, meta and activation marker are backed up and restored if
     * staging, validation or the activation switch fails or is cancelled, so a failed/cancelled
     * attempt keeps the previously active runtime intact.
     */
    fun installDownloaded(
        context: Context,
        release: String,
        engineSha256: String,
        cxxSha256: String,
        sourceEngine: File,
        sourceCxx: File,
        beginCommit: () -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ) {
        require(isValidRelease(release)) { "Invalid ocs2 release: $release" }
        require(SHA256_PATTERN.matches(engineSha256)) { "Invalid ocs2 engine SHA-256: $engineSha256" }
        require(SHA256_PATTERN.matches(cxxSha256)) { "Invalid ocs2 libc++ SHA-256: $cxxSha256" }
        val directory = dir(context)
        val active = File(directory, ACTIVE)
        if (!sourceEngine.isFile) throw IOException("Missing downloaded ocs2 engine library")
        if (!sourceCxx.isFile) throw IOException("Missing downloaded ocs2 libc++ library")
        checkCancelled(isCancelled)
        if (!directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create ocs2 kernel directory: $directory")
        }
        val targetEngine = File(directory, ENGINE_LIBRARY)
        val targetCxx = File(directory, CXX_LIBRARY)
        val meta = File(directory, META)
        val targets = listOf(targetEngine, targetCxx, meta)
        var activeExisted = false
        val movedOld = linkedMapOf<File, File>()
        val installed = mutableListOf<File>()
        var engineTemp: File? = null
        var cxxTemp: File? = null
        var metaTemp: File? = null
        var committed = false
        fun rollback() {
            for (target in installed.asReversed()) {
                runCatching { deleteForce(target) }
            }
            for ((target, backup) in movedOld) {
                runCatching {
                    deleteForce(target)
                    Files.move(backup.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            runCatching {
                if (activeExisted) {
                    if (!active.isFile) Files.write(active.toPath(), ByteArray(0))
                } else {
                    Files.deleteIfExists(active.toPath())
                }
            }
        }
        try {
            engineTemp = File.createTempFile("libcs2_player_android.", ".tmp", directory)
            cxxTemp = File.createTempFile("libc++_shared.", ".tmp", directory)
            metaTemp = File.createTempFile("kernel.", ".tmp", directory)
            copyFile(sourceEngine, engineTemp, isCancelled)
            copyFile(sourceCxx, cxxTemp, isCancelled)
            checkCancelled(isCancelled)
            setReadOnly(engineTemp)
            setReadOnly(cxxTemp)
            if (!digestMatches(engineTemp, engineSha256)) {
                throw IOException("Downloaded ocs2 engine SHA-256 mismatch")
            }
            if (!digestMatches(cxxTemp, cxxSha256)) {
                throw IOException("Downloaded ocs2 libc++ SHA-256 mismatch")
            }
            checkCancelled(isCancelled)
            metaTemp.writeText(
                "release=$release\nsha256=$engineSha256\ncxx_sha256=$cxxSha256\n",
            )
            checkCancelled(isCancelled)
            files.locked(context) {
                if (!files.idleLocked(context)) throw KernelInUseException()
                activeExisted = active.isFile
                try {
                    // Move the previous targets aside before touching the active marker. A failure or
                    // cancellation at any point restores them via rollback().
                    for (target in targets) {
                        if (target.exists()) {
                            checkCancelled(isCancelled)
                            val backup = File(
                                directory,
                                "${target.name}.bak-${System.currentTimeMillis()}-${movedOld.size}",
                            )
                            Files.move(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                            movedOld[target] = backup
                        }
                    }
                    checkCancelled(isCancelled)
                    Files.deleteIfExists(active.toPath())
                    moveReplacing(engineTemp, targetEngine)
                    installed += targetEngine
                    moveReplacing(cxxTemp, targetCxx)
                    installed += targetCxx
                    moveReplacing(metaTemp, meta)
                    installed += meta
                    checkCancelled(isCancelled)
                    beginCommit()
                    Files.write(active.toPath(), ByteArray(0))
                    checkCancelled(isCancelled)
                    committed = true
                } finally {
                    if (!committed) rollback()
                }
            }
        } finally {
            runCatching { engineTemp?.let { deleteForce(it) } }
            runCatching { cxxTemp?.let { deleteForce(it) } }
            runCatching { metaTemp?.let { deleteForce(it) } }
            if (committed) {
                for (backup in movedOld.values) {
                    runCatching { deleteForce(backup) }
                }
            }
            // On failure rollback() moved backups back; if restoring a backup itself failed,
            // keep that backup file for recovery instead of deleting it here.
        }
    }

    class DownloadCancelledException : IOException("Download cancelled")

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw DownloadCancelledException()
    }

    private fun copyFile(source: File, target: File, isCancelled: () -> Boolean) {
        source.inputStream().use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkCancelled(isCancelled)
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private fun deleteForce(file: File) {
        if (!file.exists()) return
        if (!file.canWrite()) file.setWritable(true, false)
        Files.deleteIfExists(file.toPath())
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun setReadOnly(file: File) {
        file.setReadable(true, true)
        file.setExecutable(false, false)
        file.setWritable(false, false)
    }

    private fun readMeta(directory: File): Kernel? {
        val meta = File(directory, META)
        if (!meta.isFile) return null
        val values = HashMap<String, String>()
        return try {
            meta.readLines().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val separator = line.indexOf('=')
                if (separator <= 0) return null
                val key = line.substring(0, separator)
                if (values.put(key, line.substring(separator + 1)) != null) return null
            }
            if (values.size != 3) return null
            val release = values["release"] ?: return null
            val engineSha = values["sha256"] ?: return null
            val cxxSha = values["cxx_sha256"] ?: return null
            if (!isValidRelease(release) ||
                !SHA256_PATTERN.matches(engineSha) ||
                !SHA256_PATTERN.matches(cxxSha)
            ) {
                return null
            }
            Kernel(release, engineSha, cxxSha, active = false)
        } catch (_: IOException) {
            null
        }
    }
}
