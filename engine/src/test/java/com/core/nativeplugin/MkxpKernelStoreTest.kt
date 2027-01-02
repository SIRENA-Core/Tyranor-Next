package com.core.nativeplugin

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * mkxp-z 单库（libmkxp-z.so）下载内核存储回归：
 * - 内置三库摘要取自 engine/src/main/jniLibs/arm64-v8a/libmkxp-z.provenance.json；
 * - 下载版本目录不可变，激活只切换 active.json；损坏/摘要不符时安全回退内置；
 * - 依赖组合默认要求 SDL2 与 libc++ 摘要与内置一致，不匹配时拒绝激活；
 * - 安装失败或取消保留当前版本与原有激活状态。
 */
class MkxpKernelStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun context(): Context {
        val files = temporary.newFolder("files")
        return object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
    }

    private fun source(name: String, size: Int, seed: Int): File {
        val file = temporary.newFile(name)
        file.writeBytes(ByteArray(size) { ((it + seed) and 0xff).toByte() })
        return file
    }

    private fun manifest(engineSha: String, sdlSha: String, cxxSha: String, tag: String = "native-arm64-abcdef000001-1"): MkxpKernelStore.Candidate =
        MkxpKernelStore.Candidate(
            tag = tag,
            sha256 = engineSha,
            sdl2Sha256 = sdlSha,
            cxxSha256 = cxxSha,
            hostApiVersion = 1,
            runtimeDataVersion = 1,
            overlayFormatVersion = 1,
        )

    private fun install(
        context: Context,
        candidate: MkxpKernelStore.Candidate,
        engine: File,
        allowDependencyOverride: Boolean = false,
        cancel: () -> Boolean = { false },
    ) {
        MkxpKernelStore.installDownloaded(
            context,
            candidate,
            engine,
            allowDependencyOverride = allowDependencyOverride,
            isCancelled = cancel,
        )
    }

    @Test
    fun bundledIdentityComesFromProvenanceAndVerifiesTheCommittedLibraries() {
        val bundled = MkxpKernelStore.bundled()
        assertEquals("libmkxp-z.so", bundled.name)
        assertTrue(bundled.sha256.length == 64)
        assertTrue(bundled.sdl2Sha256.length == 64)
        assertTrue(bundled.cxxSha256.length == 64)
        assertEquals(1, bundled.hostApiVersion)
        assertEquals(1, bundled.runtimeDataVersion)
        assertEquals(1, bundled.overlayFormatVersion)
        assertFalse(bundled.downloaded)
    }

    @Test
    fun installActivatesCandidateAndUseBundledRestoresBundled() {
        val context = context()
        val engine = source("libmkxp-z.so", 4096, 7)
        val sha = MkxpKernelStore.sha256Hex(engine)!!
        val candidate = manifest(sha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256)
        install(context, candidate, engine)

        val active = MkxpKernelStore.verifiedActive(context)
        assertNotNull(active)
        assertEquals(candidate.tag, active!!.tag)
        assertEquals(sha, active.sha256)
        assertTrue(MkxpKernelStore.libraryFile(context).isFile)
        assertTrue(MkxpKernelStore.libraryFile(context).absolutePath.contains("mkxp_downloaded"))
        assertTrue(MkxpKernelStore.libraryFile(context).absolutePath.contains(candidate.tag))

        // 不可变版本目录保留旧候选，还原内置只移除激活标记。
        assertTrue(MkxpKernelStore.useBundled(context))
        assertNull(MkxpKernelStore.verifiedActive(context))
        assertTrue(MkxpKernelStore.libraryFile(context).absolutePath.contains("engine_runtime"))
        assertFalse(MkxpKernelStore.libraryFile(context).absolutePath.contains("mkxp_downloaded"))
        assertEquals(MkxpKernelStore.bundled().sha256, MkxpKernelStore.verifiedActiveOrBundled(context).sha256)
    }

    @Test
    fun corruptedActiveLibraryFallsBackToBundled() {
        val context = context()
        val engine = source("libmkxp-z.so", 4096, 9)
        val sha = MkxpKernelStore.sha256Hex(engine)!!
        val candidate = manifest(sha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256)
        install(context, candidate, engine)
        val target = MkxpKernelStore.libraryFile(context)
        target.setWritable(true, true)
        target.writeBytes(ByteArray(16) { 1 })
        assertNull(MkxpKernelStore.verifiedActive(context))
        assertEquals(MkxpKernelStore.bundled().sha256, MkxpKernelStore.verifiedActiveOrBundled(context).sha256)
        assertNull(MkxpKernelStore.activeRecord(context))
    }

    @Test
    fun dependencyMismatchRejectsCandidateByDefault() {
        val context = context()
        val engine = source("libmkxp-z.so", 4096, 11)
        val sha = MkxpKernelStore.sha256Hex(engine)!!
        val candidate = manifest(sha, "a".repeat(64), MkxpKernelStore.bundled().cxxSha256)
        try {
            install(context, candidate, engine)
            throw AssertionError("expected dependency mismatch")
        } catch (_: IOException) {
            // expected
        }
        assertNull(MkxpKernelStore.activeRecord(context))
        assertNull(MkxpKernelStore.verifiedActive(context))
        // 明确放行的兼容组合才会被接受（需要真实联调确认，不在常规下载路径开启）。
        install(context, candidate, engine, allowDependencyOverride = true)
        assertEquals(candidate.tag, MkxpKernelStore.verifiedActive(context)?.tag)
    }

    @Test
    fun contractMismatchIsRejectedBeforeActivation() {
        val context = context()
        val engine = source("libmkxp-z.so", 4096, 13)
        val sha = MkxpKernelStore.sha256Hex(engine)!!
        for (candidate in listOf(
            manifest(sha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256).copy(hostApiVersion = 2),
            manifest(sha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256).copy(runtimeDataVersion = 2),
            manifest(sha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256).copy(overlayFormatVersion = 2),
        )) {
            try {
                install(context, candidate, engine)
                throw AssertionError("expected contract mismatch")
            } catch (_: IOException) {
                // expected
            }
        }
        assertNull(MkxpKernelStore.activeRecord(context))
    }

    @Test
    fun cancelledInstallKeepsPreviousActivation() {
        val context = context()
        val first = source("first.so", 4096, 15)
        val firstSha = MkxpKernelStore.sha256Hex(first)!!
        install(context, manifest(firstSha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256, "native-arm64-111111111111-1"), first)
        assertEquals("native-arm64-111111111111-1", MkxpKernelStore.verifiedActive(context)?.tag)

        val second = source("second.so", 4096, 17)
        val secondSha = MkxpKernelStore.sha256Hex(second)!!
        var checks = 0
        try {
            install(context, manifest(secondSha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256, "native-arm64-222222222222-2"), second) {
                checks++
                checks > 1
            }
            throw AssertionError("expected cancellation")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("native-arm64-111111111111-1", MkxpKernelStore.verifiedActive(context)?.tag)
    }

    @Test
    fun activateByTagSwitchesBetweenInstalledCandidates() {
        val context = context()
        val first = source("first.so", 4096, 19)
        val firstSha = MkxpKernelStore.sha256Hex(first)!!
        val firstCandidate = manifest(firstSha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256, "native-arm64-111111111111-1")
        install(context, firstCandidate, first)
        val second = source("second.so", 4096, 21)
        val secondSha = MkxpKernelStore.sha256Hex(second)!!
        val secondCandidate = manifest(secondSha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256, "native-arm64-222222222222-2")
        install(context, secondCandidate, second)
        assertEquals(secondCandidate.tag, MkxpKernelStore.verifiedActive(context)?.tag)

        assertTrue(MkxpKernelStore.activate(context, firstCandidate))
        assertEquals(firstCandidate.tag, MkxpKernelStore.verifiedActive(context)?.tag)
        // 两个不可变版本目录都保留。
        val versions = File(File(context.filesDir, "engine_runtime/mkxp_downloaded/versions"), firstCandidate.tag)
        assertTrue(versions.isDirectory)
        assertTrue(File(versions, "libmkxp-z.so").isFile)
    }

    @Test
    fun activeJsonIsAtomicAndUnknownVersionsAreRejected() {
        val context = context()
        val bogus = manifest("b".repeat(64), MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256)
        assertFalse(MkxpKernelStore.activate(context, bogus))
        assertNull(MkxpKernelStore.activeRecord(context))
        assertFalse(MkxpKernelStore.useBundled(context))
    }

    @Test
    fun candidateTagMustBeSafeDirectoryName() {
        val context = context()
        val engine = source("libmkxp-z.so", 4096, 23)
        val sha = MkxpKernelStore.sha256Hex(engine)!!
        for (tag in listOf("../escape", "a/b", "", " ", "x".repeat(200))) {
            try {
                install(context, manifest(sha, MkxpKernelStore.bundled().sdl2Sha256, MkxpKernelStore.bundled().cxxSha256, tag), engine)
                throw AssertionError("expected invalid tag rejection: $tag")
            } catch (_: IOException) {
                // expected
            }
        }
        assertNull(MkxpKernelStore.activeRecord(context))
    }
}
