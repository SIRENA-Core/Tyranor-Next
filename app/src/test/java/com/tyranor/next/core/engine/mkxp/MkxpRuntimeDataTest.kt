package com.tyranor.next.core.engine.mkxp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MkxpRuntimeDataTest {
    private lateinit var temp: File
    private lateinit var kernel: File

    @Before
    fun setUp() {
        temp = Files.createTempDirectory("mkxp-runtime-data-test").toFile()
        kernel = File(temp, "libmkxp-z.so").apply { writeBytes("kernel-v1".toByteArray()) }
    }

    @After
    fun tearDown() {
        temp.deleteRecursively()
    }

    @Test
    fun installsVerifiedRuntimeAndReusesWithoutOpeningZip() {
        val files = linkedMapOf(
            "preload/ruby_classic_wrap.rb" to "preload".toByteArray(),
            "ruby/3.1.0/json.rb" to "stdlib".toByteArray(),
            "ruby/3.1.0/.keep" to ByteArray(0),
        )
        val manifest = manifest(kernel, files)
        val zip = zip(files)
        val root = File(temp, "mkxp_runtime")
        var opened = 0

        val first = MkxpRuntimeDataInstaller.install(
            manifest, { opened++; ByteArrayInputStream(zip) }, kernel, root,
        )
        assertTrue(first is MkxpRuntimeDataResult.Ready)
        val ready = first as MkxpRuntimeDataResult.Ready
        assertEquals(root.canonicalFile, ready.root.canonicalFile)
        assertEquals(listOf("preload/ruby_classic_wrap.rb"), ready.preloadScripts.map { it.relativeTo(root).invariantSeparatorsPath })
        assertEquals(listOf("ruby/3.1.0"), ready.rubyLoadpaths.map { it.relativeTo(root).invariantSeparatorsPath })
        assertEquals("preload", File(root, "preload/ruby_classic_wrap.rb").readText())
        assertEquals(1, opened)

        val second = MkxpRuntimeDataInstaller.install(
            manifest, { opened++; ByteArrayInputStream(zip) }, kernel, root,
        )
        assertTrue(second is MkxpRuntimeDataResult.Ready)
        assertEquals(1, opened)
        assertFalse(File(temp, "mkxp_runtime.staging-1").exists())
    }

    @Test
    fun rejectsKernelMismatchBeforeTouchingExistingTree() {
        val files = mapOf("preload/a.rb" to "a".toByteArray())
        val manifest = manifest(kernel, files, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        val root = File(temp, "mkxp_runtime")
        val ok = MkxpRuntimeDataInstaller.install(
            manifest, { ByteArrayInputStream(zip(files)) }, kernel, root,
        )
        assertTrue(ok is MkxpRuntimeDataResult.Ready)
        val old = File(root, "preload/a.rb").readText()
        val otherKernel = File(temp, "other.so").apply { writeBytes("kernel-v2".toByteArray()) }

        val result = MkxpRuntimeDataInstaller.install(
            manifest, { error("must not open zip") }, otherKernel, root,
        )
        assertEquals(MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH), result)
        assertEquals(old, File(root, "preload/a.rb").readText())
    }

    @Test
    fun rejectsMissingMalformedOrIncompatibleKernelContractsEvenOnCacheHit() {
        val files = mapOf("preload/a.rb" to "a".toByteArray())
        val valid = manifest(kernel, files, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        val root = File(temp, "mkxp_runtime")
        assertTrue(MkxpRuntimeDataInstaller.install(valid, { ByteArrayInputStream(zip(files)) }, kernel, root) is MkxpRuntimeDataResult.Ready)
        for (key in listOf("hostApiVersion", "runtimeDataVersion", "overlayFormatVersion")) {
            for (value in listOf(null, "1", 1.5, 0, 2)) {
                val invalid = JSONObject(valid).apply {
                    if (value == null) remove(key) else put(key, value)
                }
                assertEquals(
                    "$key=$value",
                    MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.MANIFEST_INVALID),
                    MkxpRuntimeDataInstaller.install(invalid.toString(), { error("must not open zip") }, kernel, root),
                )
            }
        }
        assertEquals("a", File(root, "preload/a.rb").readText())
    }

    @Test
    fun downloadedCandidateKernelKeepsManifestBoundToBundledKernelDigest() {
        val files = mapOf("preload/a.rb" to "a".toByteArray())
        val manifest = manifest(kernel, files, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        val bundledSha = sha256(kernel)
        val candidate = File(temp, "downloaded-libmkxp-z.so").apply { writeBytes("kernel-candidate-v2".toByteArray()) }
        val root = File(temp, "mkxp_runtime")

        // 候选主库（已由 MkxpKernelStore 校验）：manifest 仍绑定 APK 随包内置摘要。
        val ready = MkxpRuntimeDataInstaller.install(
            manifest,
            { ByteArrayInputStream(zip(files)) },
            kernelFile = null,
            targetRoot = root,
            expectedBundledKernelSha256 = bundledSha,
        )
        assertTrue(ready is MkxpRuntimeDataResult.Ready)
        assertEquals("a", File(root, "preload/a.rb").readText())

        // 缓存命中仍按 manifest 与随包摘要核对，不因候选主库不同而重装。
        val reused = MkxpRuntimeDataInstaller.install(
            manifest,
            { error("must reuse cached tree") },
            kernelFile = null,
            targetRoot = root,
            expectedBundledKernelSha256 = bundledSha,
        )
        assertTrue(reused is MkxpRuntimeDataResult.Ready)

        // 同时传入与随包摘要不符的 kernelFile 仍拒绝。
        val mismatchFile = MkxpRuntimeDataInstaller.install(
            manifest,
            { error("must not open zip") },
            kernelFile = candidate,
            targetRoot = root,
            expectedBundledKernelSha256 = bundledSha,
        )
        assertEquals(MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH), mismatchFile)

        // 随包摘要与 manifest 不一致时同样拒绝，且不动已有树。
        val mismatchBundled = MkxpRuntimeDataInstaller.install(
            manifest,
            { error("must not open zip") },
            kernelFile = null,
            targetRoot = root,
            expectedBundledKernelSha256 = "0".repeat(64),
        )
        assertEquals(MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.KERNEL_MISMATCH), mismatchBundled)
        assertEquals("a", File(root, "preload/a.rb").readText())
    }

    @Test
    fun rejectsBuildIdMismatch() {
        val files = mapOf("preload/a.rb" to "a".toByteArray())
        val manifest = JSONObject(manifest(kernel, files)).put("buildId", "0".repeat(64)).toString()
        val root = File(temp, "mkxp_runtime")
        val result = MkxpRuntimeDataInstaller.install(
            manifest, { ByteArrayInputStream(zip(files)) }, kernel, root,
        )
        assertEquals(MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.MANIFEST_INVALID), result)
        assertFalse(root.exists())
    }

    @Test
    fun rejectsPathTraversalInManifestAndZip() {
        val badManifest = JSONObject().put("schema", 1)
            .put("hostApiVersion", 1)
            .put("runtimeDataVersion", 1)
            .put("overlayFormatVersion", 1)
            .put("kernelSha256", sha256(kernel))
            .put("files", JSONArray().put(JSONObject().put("path", "../escape").put("sha256", "0".repeat(64)).put("size", 1)))
            .put("buildId", "0".repeat(64))
            .toString()
        val root = File(temp, "mkxp_runtime")
        assertEquals(
            MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.MANIFEST_INVALID),
            MkxpRuntimeDataInstaller.install(badManifest, { ByteArrayInputStream(ByteArray(0)) }, kernel, root),
        )

        val files = mapOf("preload/a.rb" to "a".toByteArray())
        val manifest = manifest(kernel, files, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        val evilZip = zip(mapOf("../escape" to "x".toByteArray()))
        assertEquals(
            MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ENTRY_INVALID),
            MkxpRuntimeDataInstaller.install(manifest, { ByteArrayInputStream(evilZip) }, kernel, root),
        )
        assertFalse(root.exists())
        assertFalse(File(temp.parentFile, "escape").exists())
    }

    @Test
    fun rejectsDuplicateAndMissingEntries() {
        val files = mapOf("preload/a.rb" to "a".toByteArray())
        val manifest = manifest(kernel, files, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        val root = File(temp, "mkxp_runtime")
        val duplicate = zipWithDuplicate(files)
        assertEquals(
            MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ENTRY_INVALID),
            MkxpRuntimeDataInstaller.install(manifest, { ByteArrayInputStream(duplicate) }, kernel, root),
        )
        assertFalse(root.exists())

        val missing = zip(mapOf("preload/a.rb" to "a".toByteArray(), "extra.rb" to "x".toByteArray()))
        assertEquals(
            MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.ENTRY_INVALID),
            MkxpRuntimeDataInstaller.install(manifest, { ByteArrayInputStream(missing) }, kernel, root),
        )
        assertFalse(root.exists())
    }

    @Test
    fun hashMismatchKeepsPreviousInstalledTree() {
        val v1 = mapOf("preload/a.rb" to "v1".toByteArray())
        val root = File(temp, "mkxp_runtime")
        val m1 = manifest(kernel, v1, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        assertTrue(MkxpRuntimeDataInstaller.install(m1, { ByteArrayInputStream(zip(v1)) }, kernel, root) is MkxpRuntimeDataResult.Ready)

        val v2 = mapOf("preload/a.rb" to "v2".toByteArray())
        val m2 = manifest(kernel, v2, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        val badZip = zip(mapOf("preload/a.rb" to "tampered".toByteArray()))
        assertEquals(
            MkxpRuntimeDataResult.Failure(MkxpRuntimeDataFailure.HASH_MISMATCH),
            MkxpRuntimeDataInstaller.install(m2, { ByteArrayInputStream(badZip) }, kernel, root),
        )
        assertEquals("v1", File(root, "preload/a.rb").readText())
    }

    @Test
    fun corruptedInstalledFileIsReinstalledAndBackupResidueRestored() {
        val files = mapOf("preload/a.rb" to "good".toByteArray())
        val manifest = manifest(kernel, files, preloads = listOf("preload/a.rb"), loadpaths = emptyList())
        val root = File(temp, "mkxp_runtime")
        assertTrue(MkxpRuntimeDataInstaller.install(manifest, { ByteArrayInputStream(zip(files)) }, kernel, root) is MkxpRuntimeDataResult.Ready)
        File(root, "preload/a.rb").writeText("corrupt")

        val repaired = MkxpRuntimeDataInstaller.install(manifest, { ByteArrayInputStream(zip(files)) }, kernel, root)
        assertTrue(repaired is MkxpRuntimeDataResult.Ready)
        assertEquals("good", File(root, "preload/a.rb").readText())

        // Simulate crash after old tree moved to backup and before staging was published.
        val backup = File(temp, "mkxp_runtime.backup")
        assertTrue(root.renameTo(backup))
        File(temp, "mkxp_runtime.staging-dead").mkdirs()
        val restored = MkxpRuntimeDataInstaller.install(manifest, { error("must reuse restored tree") }, kernel, root)
        assertTrue(restored is MkxpRuntimeDataResult.Ready)
        assertEquals("good", File(root, "preload/a.rb").readText())
        assertFalse(backup.exists())
        assertFalse(File(temp, "mkxp_runtime.staging-dead").exists())
    }

    private fun manifest(
        kernelFile: File,
        files: Map<String, ByteArray>,
        preloads: List<String> = listOf("preload/ruby_classic_wrap.rb"),
        loadpaths: List<String> = listOf("ruby/3.1.0"),
    ): String {
        val entries = files.map { (path, data) ->
            MkxpRuntimeDataInstaller.FileEntry(path, sha256(data), data.size.toLong())
        }.sortedBy { it.path }
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().put("path", entry.path).put("sha256", entry.sha256).put("size", entry.size))
        }
        val obj = JSONObject()
            .put("schema", MkxpRuntimeDataInstaller.SCHEMA_VERSION)
            .put("hostApiVersion", 1)
            .put("runtimeDataVersion", 1)
            .put("overlayFormatVersion", 1)
            .put("buildId", MkxpRuntimeDataInstaller.computeBuildId(entries))
            .put("kernelSha256", sha256(kernelFile))
            .put("files", array)
        if (preloads.isNotEmpty()) obj.put("preloadScripts", JSONArray(preloads))
        if (loadpaths.isNotEmpty()) obj.put("rubyLoadpaths", JSONArray(loadpaths))
        return obj.toString()
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            files.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun zipWithDuplicate(files: Map<String, ByteArray>): ByteArray {
        val entries = files.flatMap { (name, data) -> listOf(name to data, name to data) }
        return rawStoredZip(entries)
    }

    /** Builds a stored ZIP without ZipOutputStream's duplicate-name rejection. */
    private fun rawStoredZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        val crc = java.util.zip.CRC32()
        entries.forEach { (name, data) ->
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            crc.reset()
            crc.update(data)
            val offset = out.size()
            out.writeLe32(0x04034b50)
            out.writeLe16(20)
            out.writeLe16(0)
            out.writeLe16(0)
            out.writeLe16(0)
            out.writeLe16(0)
            out.writeLe32(crc.value.toInt())
            out.writeLe32(data.size)
            out.writeLe32(data.size)
            out.writeLe16(nameBytes.size)
            out.writeLe16(0)
            out.write(nameBytes)
            out.write(data)
            central.writeLe32(0x02014b50)
            central.writeLe16(20)
            central.writeLe16(20)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe32(crc.value.toInt())
            central.writeLe32(data.size)
            central.writeLe32(data.size)
            central.writeLe16(nameBytes.size)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe16(0)
            central.writeLe32(0)
            central.writeLe32(offset)
            central.write(nameBytes)
        }
        val centralOffset = out.size()
        val centralBytes = central.toByteArray()
        out.write(centralBytes)
        out.writeLe32(0x06054b50)
        out.writeLe16(0)
        out.writeLe16(0)
        out.writeLe16(entries.size)
        out.writeLe16(entries.size)
        out.writeLe32(centralBytes.size)
        out.writeLe32(centralOffset)
        out.writeLe16(0)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeLe16(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }

    private fun ByteArrayOutputStream.writeLe32(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
        write((value ushr 16) and 0xff)
        write((value ushr 24) and 0xff)
    }

    private fun sha256(file: File): String = sha256(file.readBytes())

    private fun sha256(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
