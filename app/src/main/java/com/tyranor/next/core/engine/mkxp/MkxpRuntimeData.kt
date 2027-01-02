package com.tyranor.next.core.engine.mkxp

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** Typed failures for the packaged mkxp-z runtime data installation. */
enum class MkxpRuntimeDataFailure {
    MANIFEST_INVALID,
    KERNEL_MISMATCH,
    ZIP_INVALID,
    ENTRY_INVALID,
    LIMIT_EXCEEDED,
    HASH_MISMATCH,
    IO_FAILED,
}

sealed interface MkxpRuntimeDataResult {
    data class Ready(
        val root: File,
        val preloadScripts: List<File>,
        val rubyLoadpaths: List<File>,
    ) : MkxpRuntimeDataResult

    data class Failure(val reason: MkxpRuntimeDataFailure) : MkxpRuntimeDataResult
}

/**
 * Installs the read-only mkxp-z runtime data (Ruby stdlib, preload scripts and
 * font resources) from the APK asset archive into app-private storage.
 *
 * The installer is deliberately independent of Android APIs so it can be
 * exercised by JVM regression tests. Every file is verified against the
 * packaged manifest (size + SHA-256), the manifest buildId is recomputed from
 * the file list, and the installed kernel hash must match the manifest before
 * a previously installed tree is reused or a new tree is published. A crash or
 * failed replacement leaves the old complete tree in place.
 */
internal object MkxpRuntimeDataInstaller {
    const val SCHEMA_VERSION = 1
    const val STAMP_NAME = ".stamp"
    const val MAX_FILES = 4096
    const val MAX_ENTRY_BYTES = 16L * 1024L * 1024L
    const val MAX_TOTAL_BYTES = 64L * 1024L * 1024L
    private const val BUFFER_SIZE = 64 * 1024

    data class FileEntry(val path: String, val sha256: String, val size: Long)

    data class Manifest(
        val buildId: String,
        val kernelSha256: String,
        val files: Map<String, FileEntry>,
        val preloadScripts: List<String>,
        val rubyLoadpaths: List<String>,
    )

    /**
     * Installs or reuses the runtime-data tree.
     *
     * [kernelFile] 是随包内置主库：manifest 的 `kernelSha256` 必须与它一致。
     * 当用户切换到独立下载的候选主库时，manifest 仍由 APK 随包（记录内置主库摘要），
     * 调用方传 `kernelFile = null` 并给出 [expectedBundledKernelSha256]（APK 来源记录里的
     * 内置主库摘要）；候选主库本身已由 `MkxpKernelStore` 校验摘要与兼容契约。
     */
    fun install(
        manifestJson: String,
        openZip: () -> InputStream,
        kernelFile: File?,
        targetRoot: File,
        expectedBundledKernelSha256: String? = null,
    ): MkxpRuntimeDataResult {
        val manifest = try {
            parseManifest(manifestJson)
        } catch (_: Exception) {
            return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.MANIFEST_INVALID)
        }
        val bundledDigest = expectedBundledKernelSha256
        if (bundledDigest != null) {
            if (!isSha256(bundledDigest)) return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH)
            if (!manifest.kernelSha256.equals(bundledDigest, ignoreCase = true)) {
                return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH)
            }
            if (kernelFile != null) {
                val kernelDigest = try {
                    if (!kernelFile.isFile) return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH)
                    sha256(kernelFile)
                } catch (_: IOException) {
                    return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
                }
                if (!kernelDigest.equals(bundledDigest, ignoreCase = true)) {
                    return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH)
                }
            }
        } else {
            val digestFile = kernelFile
                ?: return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH)
            val kernelDigest = try {
                if (!digestFile.isFile) return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH)
                sha256(digestFile)
            } catch (_: IOException) {
                return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
            }
            if (!kernelDigest.equals(manifest.kernelSha256, ignoreCase = true)) {
                return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH)
            }
        }

        val parent = targetRoot.parentFile
            ?: return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
        try {
            cleanupResidue(parent, targetRoot.name, targetRoot)
        } catch (_: IOException) {
            return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
        }
        if (isInstalled(targetRoot, manifest)) {
            return ready(targetRoot, manifest)
        }

        val staging = File(parent, "${targetRoot.name}.staging-${System.currentTimeMillis()}")
        val backup = File(parent, "${targetRoot.name}.backup")
        try {
            if (!staging.mkdirs()) return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
            val extracted = extractAndVerify(openZip(), staging, manifest)
            if (extracted != null) return extracted
            File(staging, STAMP_NAME).writeText(manifest.buildId + "\n")
            if (backup.exists() && !backup.deleteRecursively()) {
                return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
            }
            if (targetRoot.exists() && !targetRoot.renameTo(backup)) {
                return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
            }
            if (!staging.renameTo(targetRoot)) {
                // Best effort rollback; the old tree is preserved in backup if it existed.
                if (backup.exists() && !targetRoot.exists()) backup.renameTo(targetRoot)
                return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
            }
            if (backup.exists()) backup.deleteRecursively()
            return ready(targetRoot, manifest)
        } catch (_: IOException) {
            return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun ready(root: File, manifest: Manifest): MkxpRuntimeDataResult {
        val preloads = manifest.preloadScripts.map { File(root, it) }
        val loadpaths = manifest.rubyLoadpaths.map { File(root, it) }
        if (preloads.any { !it.isFile } || loadpaths.any { !it.isDirectory }) {
            return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.MANIFEST_INVALID)
        }
        return MkxpRuntimeDataResult.Ready(root, preloads, loadpaths)
    }

    private fun parseManifest(raw: String): Manifest {
        val obj = JSONObject(raw)
        if (obj.opt("schema") != SCHEMA_VERSION) throw IOException("unsupported schema")
        if (obj.opt("hostApiVersion") != 1 ||
            obj.opt("runtimeDataVersion") != 1 ||
            obj.opt("overlayFormatVersion") != 1
        ) {
            throw IOException("unsupported mkxp-z kernel contract")
        }
        val kernel = obj.optString("kernelSha256", "")
        if (!isSha256(kernel)) throw IOException("invalid kernel digest")
        val filesArray = obj.optJSONArray("files") ?: throw IOException("missing files")
        if (filesArray.length() > MAX_FILES) throw IOException("too many files")
        val files = LinkedHashMap<String, FileEntry>()
        var total = 0L
        for (i in 0 until filesArray.length()) {
            val item = filesArray.optJSONObject(i) ?: throw IOException("invalid file entry")
            val path = item.optString("path", "")
            validateRelativePath(path)
            if (files.containsKey(path)) throw IOException("duplicate manifest path")
            val digest = item.optString("sha256", "")
            if (!isSha256(digest)) throw IOException("invalid file digest")
            val size = item.optLong("size", -1L)
            if (size < 0 || size > MAX_ENTRY_BYTES) throw IOException("invalid file size")
            total += size
            if (total > MAX_TOTAL_BYTES) throw IOException("total size limit")
            files[path] = FileEntry(path, digest.lowercase(), size)
        }
        if (files.isEmpty()) throw IOException("empty manifest")
        val buildId = obj.optString("buildId", "")
        if (!isSha256(buildId) || buildId.lowercase() != computeBuildId(files.values)) {
            throw IOException("build id mismatch")
        }
        val preloads = stringList(obj, "preloadScripts")
        val loadpaths = stringList(obj, "rubyLoadpaths")
        if (preloads.any { !files.containsKey(it) } || loadpaths.any { !files.containsKey("$it/.keep") && files.keys.none { p -> p.startsWith("$it/") } }) {
            throw IOException("invalid runtime entrypoint")
        }
        return Manifest(buildId.lowercase(), kernel.lowercase(), files, preloads, loadpaths)
    }

    private fun stringList(obj: JSONObject, name: String): List<String> {
        val array = obj.optJSONArray(name) ?: return emptyList()
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i, "")
            validateRelativePath(value)
            result.add(value)
        }
        return result
    }

    private fun extractAndVerify(
        input: InputStream,
        staging: File,
        manifest: Manifest,
    ): MkxpRuntimeDataResult? {
        val seen = HashSet<String>()
        var totalBytes = 0L
        input.use { stream ->
            ZipInputStream(stream.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name ?: return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ZIP_INVALID)
                    if (entry.isDirectory) {
                        if (name.isNotEmpty() && !name.endsWith("/")) {
                            return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ZIP_INVALID)
                        }
                        continue
                    }
                    if (name.endsWith("/")) return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ZIP_INVALID)
                    try {
                        validateRelativePath(name)
                    } catch (_: IOException) {
                        return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ENTRY_INVALID)
                    }
                    val expected = manifest.files[name]
                        ?: return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ENTRY_INVALID)
                    if (!seen.add(name)) return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ENTRY_INVALID)
                    if (seen.size > MAX_FILES) return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.LIMIT_EXCEEDED)
                    val output = File(staging, name)
                    val canonicalRoot = staging.canonicalFile
                    val canonicalOutput = output.canonicalFile
                    if (!canonicalOutput.path.startsWith(canonicalRoot.path + File.separator)) {
                        return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ENTRY_INVALID)
                    }
                    val parentDir = canonicalOutput.parentFile
                    if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
                        return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.IO_FAILED)
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    var written = 0L
                    canonicalOutput.outputStream().use { sink ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = zip.read(buffer)
                            if (read <= 0) break
                            written += read
                            totalBytes += read
                            if (written > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                                return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.LIMIT_EXCEEDED)
                            }
                            digest.update(buffer, 0, read)
                            sink.write(buffer, 0, read)
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (written != expected.size || actual != expected.sha256) {
                        return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.HASH_MISMATCH)
                    }
                    zip.closeEntry()
                }
            }
        }
        if (seen.size != manifest.files.size) {
            return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ZIP_INVALID)
        }
        return null
    }

    private fun isInstalled(root: File, manifest: Manifest): Boolean {
        if (!root.isDirectory) return false
        val stamp = File(root, STAMP_NAME)
        if (!stamp.isFile) return false
        val stampValue = runCatching { stamp.readText().trim() }.getOrNull()
        if (stampValue != manifest.buildId) return false
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return false
        for (entry in manifest.files.values) {
            val file = File(canonicalRoot, entry.path)
            val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return false
            if (!canonical.path.startsWith(canonicalRoot.path + File.separator)) return false
            if (!canonical.isFile || canonical.length() != entry.size) return false
            val actual = runCatching { sha256(canonical) }.getOrNull() ?: return false
            if (!actual.equals(entry.sha256, ignoreCase = true)) return false
        }
        return true
    }

    private fun cleanupResidue(parent: File, rootName: String, targetRoot: File) {
        parent.listFiles()?.forEach { file ->
            if (!file.isDirectory) return@forEach
            if (file.name == "$rootName.backup") {
                // A crash after moving the old tree aside leaves the only complete
                // copy in backup. Restore it before considering a fresh install.
                if (!targetRoot.exists()) {
                    if (!file.renameTo(targetRoot)) throw IOException("cannot restore runtime backup")
                } else if (!file.deleteRecursively()) {
                    throw IOException("cannot remove runtime backup")
                }
            } else if (file.name.startsWith("$rootName.staging-")) {
                if (!file.deleteRecursively()) throw IOException("cannot remove staging residue")
            }
        }
    }

    private fun validateRelativePath(path: String) {
        if (path.isEmpty() || path.length > 512) throw IOException("invalid path")
        if (path.startsWith("/") || path.contains('\\') || path.contains('\u0000')) {
            throw IOException("invalid path")
        }
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) throw IOException("invalid path")
    }

    internal fun computeBuildId(files: Collection<FileEntry>): String {
        val sorted = files.sortedBy { it.path }
        val digest = MessageDigest.getInstance("SHA-256")
        for (entry in sorted) {
            digest.update(entry.path.toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(entry.sha256.toByteArray(Charsets.UTF_8))
            digest.update(':'.code.toByte())
            digest.update(entry.size.toString().toByteArray(Charsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isSha256(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Android entry point for installing and resolving packaged mkxp-z runtime data. */
object MkxpRuntimeData {
    private const val TAG = "MkxpRuntimeData"
    private const val ASSET_DIR = "mkxp"
    private const val MANIFEST_ASSET = "$ASSET_DIR/manifest.json"
    private const val ZIP_ASSET = "$ASSET_DIR/runtime-data.zip"

    @JvmStatic
    fun ensure(
        context: Context,
        kernelFile: File?,
        expectedBundledKernelSha256: String? = null,
    ): MkxpRuntimeDataResult {
        val app = context.applicationContext
        val manifest = try {
            app.assets.open(MANIFEST_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: IOException) {
            Log.w(TAG, "mkxp runtime manifest missing", e)
            return MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.MANIFEST_INVALID)
        }
        val root = File(app.filesDir, "mkxp_runtime")
        val result = MkxpRuntimeDataInstaller.install(
            manifestJson = manifest,
            openZip = { app.assets.open(ZIP_ASSET) },
            kernelFile = kernelFile,
            targetRoot = root,
            expectedBundledKernelSha256 = expectedBundledKernelSha256,
        )
        if (result is MkxpRuntimeDataResult.Failure) {
            Log.w(TAG, "mkxp runtime data install failed: ${result.reason}")
        }
        return result
    }
}
