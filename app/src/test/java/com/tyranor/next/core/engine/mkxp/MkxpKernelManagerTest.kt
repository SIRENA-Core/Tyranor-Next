package com.tyranor.next.core.engine.mkxp

import com.core.nativeplugin.MkxpKernelStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MkxpKernelManagerTest {
    private val bundled = MkxpKernelStore.bundled()

    private fun manifest(
        sha: String = "a".repeat(64),
        sdl: String = bundled.sdl2Sha256,
        cxx: String = bundled.cxxSha256,
        host: Int = 1,
        runtime: Int = 1,
        overlay: Int = 1,
        library: String = "libmkxp-z.so",
    ): String = JSONObject()
        .put("schema", 1)
        .put("abi", "arm64-v8a")
        .put("api", 26)
        .put("library", library)
        .put("sha256", sha)
        .put("size", 100)
        .put("hostApiVersion", host)
        .put("runtimeDataVersion", runtime)
        .put("overlayFormatVersion", overlay)
        .put("libraries", JSONArray()
            .put(JSONObject().put("name", "libmkxp-z.so").put("sha256", sha).put("size", 100))
            .put(JSONObject().put("name", "libSDL2_mkxp.so").put("sha256", sdl).put("size", 10))
            .put(JSONObject().put("name", "libc++_shared.so").put("sha256", cxx).put("size", 10)))
        .toString()

    private fun releaseJson(tag: String, publishedAt: String, manifestUrl: String = "https://example.invalid/manifest.json"): JSONObject =
        JSONObject()
            .put("tag_name", tag)
            .put("draft", false)
            .put("prerelease", false)
            .put("published_at", publishedAt)
            .put("assets", JSONArray()
                .put(JSONObject().put("name", "libmkxp-z.so").put("size", 100).put("browser_download_url", "https://example.invalid/$tag/libmkxp-z.so"))
                .put(JSONObject().put("name", "libSDL2_mkxp.so").put("size", 10).put("browser_download_url", "https://example.invalid/$tag/libSDL2_mkxp.so"))
                .put(JSONObject().put("name", "libc++_shared.so").put("size", 10).put("browser_download_url", "https://example.invalid/$tag/libc++_shared.so"))
                .put(JSONObject().put("name", "manifest.json").put("size", 100).put("browser_download_url", manifestUrl))
                .put(JSONObject().put("name", "SHA256SUMS").put("size", 100).put("browser_download_url", "https://example.invalid/$tag/SHA256SUMS")))

    @Test
    fun parseReleaseCandidatesKeepsLatestThreeFormalTags() {
        val raw = JSONArray()
            .put(releaseJson("native-arm64-000000000001-1", "2026-12-01T00:00:00Z"))
            .put(releaseJson("native-arm64-000000000004-4", "2026-12-04T00:00:00Z"))
            .put(releaseJson("native-arm64-000000000002-2", "2026-12-02T00:00:00Z"))
            .put(releaseJson("native-arm64-000000000003-3", "2026-12-03T00:00:00Z"))
            .put(releaseJson("tyn-dev", "2026-12-05T00:00:00Z"))
            .put(JSONObject(releaseJson("native-arm64-000000000005-5", "2026-12-05T00:00:00Z").toString()).put("draft", true))
            .put(JSONObject(releaseJson("native-arm64-000000000006-6", "2026-12-06T00:00:00Z").toString()).put("prerelease", true))
            .toString()
        val candidates = MkxpKernelManager.parseReleaseCandidates(raw)
        // Candidate parsing keeps all formal tags sorted newest-first (up to 20) so
        // the caller can skip incompatible/failed manifests and still fill 3 slots.
        assertEquals(
            listOf(
                "native-arm64-000000000004-4",
                "native-arm64-000000000003-3",
                "native-arm64-000000000002-2",
                "native-arm64-000000000001-1",
            ),
            candidates.map { it.tag },
        )
    }

    @Test
    fun onlineCandidatesExcludeLocalTags() {
        val raw = JSONArray()
            .put(releaseJson("local-arm64-000000000001-1", "2026-12-01T00:00:00Z"))
            .put(releaseJson("native-arm64-000000000002-2", "2026-12-02T00:00:00Z"))
            .toString()
        assertEquals(
            listOf("native-arm64-000000000002-2"),
            MkxpKernelManager.parseReleaseCandidates(raw).map { it.tag },
        )
    }

    @Test
    fun verifySumsRequiresManifestAndAllThreeLibraryDigests() {
        val sha = "a".repeat(64)
        val sdl = bundled.sdl2Sha256
        val cxx = bundled.cxxSha256
        val text = manifest(sha = sha)
        val manifestDigest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val release = MkxpKernelManager.parseKernelRelease(
            "native-arm64-000000000001-1", "", text, "https://example.invalid/libmkxp-z.so", 100L,
        )!!
        val sums = listOf(
            "$manifestDigest  manifest.json",
            "$sha *libmkxp-z.so",
            "$sdl  libSDL2_mkxp.so",
            "$cxx  libc++_shared.so",
        ).joinToString("\n")
        assertTrue(MkxpKernelManager.verifySums(sums, text, release))
        assertFalse(MkxpKernelManager.verifySums(sums.replace(sha, "b".repeat(64)), text, release))
        assertFalse(MkxpKernelManager.verifySums(sums.replace(manifestDigest, "c".repeat(64)), text, release))
        assertFalse(MkxpKernelManager.verifySums(sums.replace("  libc++_shared.so", ""), text, release))
        assertFalse(MkxpKernelManager.verifySums(sums + "\n$sha  libmkxp-z.so", text, release))
    }

    @Test
    fun releaseRequiresManifestSumsAndAllThreeLibraries() {
        val raw = JSONArray()
            .put(releaseJson("native-arm64-000000000001-1", "2026-12-01T00:00:00Z"))
            .toString()
        assertEquals(1, MkxpKernelManager.parseReleaseCandidates(raw).size)
        val missing = JSONObject(releaseJson("native-arm64-000000000002-2", "2026-12-02T00:00:00Z").toString())
        val assets = missing.getJSONArray("assets")
        val filtered = JSONArray()
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            if (asset.getString("name") != "manifest.json") filtered.put(asset)
        }
        missing.put("assets", filtered)
        val none = MkxpKernelManager.parseReleaseCandidates(JSONArray().put(missing).toString())
        assertTrue(none.isEmpty())
    }

    @Test
    fun parseKernelReleaseAcceptsCompatibleManifestAndRejectsOthers() {
        val tag = "native-arm64-000000000001-1"
        val release = MkxpKernelManager.parseKernelRelease(
            tag, "2026-12-01T00:00:00Z", manifest(), "https://example.invalid/libmkxp-z.so", 100L,
        )
        assertNotNull(release)
        assertEquals(bundled.sdl2Sha256, release!!.sdl2Sha256)
        assertEquals(bundled.cxxSha256, release.cxxSha256)
        assertEquals(1, release.hostApiVersion)
        assertTrue(MkxpKernelManager.compatibleWithBundled(release))

        // 字符串版本 / 过新接口 / 覆盖层格式变化 / 依赖摘要不同 / 库名不符都拒绝或判定不兼容。
        assertNull(MkxpKernelManager.parseKernelRelease(tag, "", manifest(host = 1).replace("\"hostApiVersion\":1", "\"hostApiVersion\":\"1\""), "https://example.invalid/x.so", 100L))
        val tooNew = MkxpKernelManager.parseKernelRelease(tag, "", manifest(host = 2), "https://example.invalid/x.so", 100L)
        assertNotNull(tooNew)
        assertFalse(MkxpKernelManager.compatibleWithBundled(tooNew!!))
        val runtimeNew = MkxpKernelManager.parseKernelRelease(tag, "", manifest(runtime = 2), "https://example.invalid/x.so", 100L)
        assertFalse(MkxpKernelManager.compatibleWithBundled(runtimeNew!!))
        val overlayNew = MkxpKernelManager.parseKernelRelease(tag, "", manifest(overlay = 2), "https://example.invalid/x.so", 100L)
        assertFalse(MkxpKernelManager.compatibleWithBundled(overlayNew!!))
        val sdlDiff = MkxpKernelManager.parseKernelRelease(tag, "", manifest(sdl = "b".repeat(64)), "https://example.invalid/x.so", 100L)
        assertNotNull(sdlDiff)
        assertFalse(MkxpKernelManager.compatibleWithBundled(sdlDiff!!))
        val cxxDiff = MkxpKernelManager.parseKernelRelease(tag, "", manifest(cxx = "c".repeat(64)), "https://example.invalid/x.so", 100L)
        assertFalse(MkxpKernelManager.compatibleWithBundled(cxxDiff!!))
        assertNull(MkxpKernelManager.parseKernelRelease(tag, "", manifest(library = "libother.so"), "https://example.invalid/x.so", 100L))
        assertNull(MkxpKernelManager.parseKernelRelease(tag, "", manifest(sha = "not-a-sha"), "https://example.invalid/x.so", 100L))
        // schema / ABI / API / 重复或缺失库条目均拒绝。
        assertNull(MkxpKernelManager.parseKernelRelease(tag, "", manifest().replace("\"schema\":1", "\"schema\":2"), "https://example.invalid/x.so", 100L))
        assertNull(MkxpKernelManager.parseKernelRelease(tag, "", manifest().replace("\"abi\":\"arm64-v8a\"", "\"abi\":\"armeabi-v7a\""), "https://example.invalid/x.so", 100L))
        assertNull(MkxpKernelManager.parseKernelRelease(tag, "", manifest().replace("\"api\":26", "\"api\":21"), "https://example.invalid/x.so", 100L))
        val duplicated = JSONObject(manifest()).put("libraries", JSONArray()
            .put(JSONObject().put("name", "libmkxp-z.so").put("sha256", "a".repeat(64)).put("size", 100))
            .put(JSONObject().put("name", "libmkxp-z.so").put("sha256", "a".repeat(64)).put("size", 100))
            .put(JSONObject().put("name", "libSDL2_mkxp.so").put("sha256", bundled.sdl2Sha256).put("size", 10))
            .put(JSONObject().put("name", "libc++_shared.so").put("sha256", bundled.cxxSha256).put("size", 10))).toString()
        assertNull(MkxpKernelManager.parseKernelRelease(tag, "", duplicated, "https://example.invalid/x.so", 100L))
    }

    @Test
    fun updateFromIgnoresSameDigestAndReportsDifferentBundledOrDownloaded() {
        val latest = MkxpKernelRelease(
            tag = "native-arm64-000000000001-1",
            sha256 = "a".repeat(64),
            sdl2Sha256 = bundled.sdl2Sha256,
            cxxSha256 = bundled.cxxSha256,
            hostApiVersion = 1,
            runtimeDataVersion = 1,
            overlayFormatVersion = 1,
            downloadUrl = "https://example.invalid/libmkxp-z.so",
            sizeBytes = 100,
        )
        val bundledState = MkxpKernelState(null, bundled.sha256)
        val update = MkxpKernelManager.updateFrom(bundledState, latest)
        assertNotNull(update)
        assertEquals(latest.tag, update!!.latestVersion)
        assertNull(MkxpKernelManager.updateFrom(MkxpKernelState(null, latest.sha256), latest))
        assertNull(MkxpKernelManager.updateFrom(MkxpKernelState(null, null), latest))
        val downloaded = MkxpKernelState("native-arm64-000000000000-1", "b".repeat(64))
        assertEquals(latest.tag, MkxpKernelManager.updateFrom(downloaded, latest)?.latestVersion)
    }

    @Test
    fun releaseCacheCachesSuccessAndRetriesFailureAfterDelay() {
        var now = 0L
        var calls = 0
        val cache = MkxpKernelManager.ReleaseCache(now = { now }) {
            calls++
            if (calls == 1) MkxpReleasesResult.Failed(MkxpKernelError.NETWORK)
            else MkxpReleasesResult.Success(emptyList())
        }
        runBlockingTest {
            assertTrue(cache.load() is MkxpReleasesResult.Failed)
            // 失败后 60 秒内普通 load 不重试，retryFailure 立即重试。
            now = 30_000L
            assertEquals(1, calls)
            assertTrue(cache.load() is MkxpReleasesResult.Failed)
            assertEquals(1, calls)
            assertTrue(cache.load(retryFailure = true) is MkxpReleasesResult.Success)
            assertEquals(2, calls)
            // 成功缓存 30 分钟。
            now = 30_000L + 30 * 60_000L - 1
            assertTrue(cache.load() is MkxpReleasesResult.Success)
            assertEquals(2, calls)
            now += 1
            cache.load()
            assertEquals(3, calls)
        }
    }

    private fun runBlockingTest(block: suspend () -> Unit) {
        kotlinx.coroutines.runBlocking { block() }
    }
}
