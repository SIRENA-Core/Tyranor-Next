package com.tyranor.next.core.engine.mkxp

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import com.core.nativeplugin.MkxpKernelStore
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.net.MAX_JSON_CHARS
import com.tyranor.next.core.net.readTextCapped
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 一个可下载的 mkxp-z 正式内核：只替换主库 `libmkxp-z.so`，SDL2/libc++ 依赖摘要随清单记录。 */
data class MkxpKernelRelease(
    val tag: String,
    val sha256: String,
    val sdl2Sha256: String,
    val cxxSha256: String,
    val hostApiVersion: Int,
    val runtimeDataVersion: Int,
    val overlayFormatVersion: Int,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sumsUrl: String = "",
)

data class MkxpKernelState(
    val tag: String?,
    val sha256: String?,
    val local: Boolean = false,
    /** 候选声明的依赖摘要与内置不同且经显式放行。 */
    val dependencyOverride: Boolean = false,
)

/** 当前内核与最新正式发布不一致时给出的更新提示；版本文案由 UI 映射。 */
data class MkxpKernelUpdate(
    val current: MkxpKernelState,
    val latestVersion: String,
)

enum class MkxpKernelError {
    NETWORK,
    NO_RELEASES,
    DOWNLOAD_FAILED,
    CHECKSUM_MISMATCH,
    STORAGE,
    IMPORT_FAILED,
    /** 候选要求更新的宿主接口/运行资源/覆盖层格式，或 SDL2/libc++ 依赖组合未经验证：需要更新 APK。 */
    APP_UPDATE_REQUIRED,
}

sealed interface MkxpReleasesResult {
    data class Success(val releases: List<MkxpKernelRelease>) : MkxpReleasesResult
    data class Failed(val error: MkxpKernelError) : MkxpReleasesResult
}

sealed interface MkxpSwitchResult {
    data class Success(val tag: String) : MkxpSwitchResult
    data class Failed(val error: MkxpKernelError) : MkxpSwitchResult
}

sealed interface MkxpImportResult {
    data object Success : MkxpImportResult
    data class Failed(val error: MkxpKernelError) : MkxpImportResult
}

sealed interface MkxpDownloadStatus {
    data object Idle : MkxpDownloadStatus
    data class Downloading(
        val release: MkxpKernelRelease,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : MkxpDownloadStatus
    data class Completed(val tag: String) : MkxpDownloadStatus
    data class Failed(val tag: String, val error: MkxpKernelError) : MkxpDownloadStatus
}

/**
 * 查询 `SIRENA-Core/Tyranor-Next-mkxp` 的正式 Release（最近三个），下载并校验候选主库，
 * 经 [MkxpKernelStore] 发布到不可变版本目录并激活。APK 内置三库从不删除，可随时还原。
 *
 * 一期只更新 `libmkxp-z.so`：候选清单的 SDL2 / libc++ 摘要必须与随包一致，兼容版本三元组
 * 必须与宿主一致，否则以 [MkxpKernelError.APP_UPDATE_REQUIRED] 拒绝，提示需要更新 APK。
 */
object MkxpKernelManager {
    private const val TAG = "MkxpKernel"
    private const val RELEASES_API =
        "https://api.github.com/repos/SIRENA-Core/Tyranor-Next-mkxp/releases?per_page=20"
    private const val MAIN_LIBRARY = "libmkxp-z.so"
    private const val SDL2_LIBRARY = "libSDL2_mkxp.so"
    private const val CXX_LIBRARY = "libc++_shared.so"
    private const val MANIFEST_ASSET = "manifest.json"
    private const val SUMS_ASSET = "SHA256SUMS"
    private const val RELEASE_CACHE_MS = 30 * 60_000L
    private const val RETRY_DELAY_MS = 60_000L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 8 * 1024
    private const val MIN_FREE_MARGIN_BYTES = 16L * 1024 * 1024
    private const val MAX_DOWNLOAD_BYTES = 128L * 1024 * 1024
    private const val MAX_RELEASES = 3
    private const val MAX_RELEASE_CANDIDATES = 20
    private const val MAX_LOCAL_MANIFEST_BYTES = 1024L * 1024L
    private val TAG_PATTERN = Regex("(native|local)-arm64-[0-9a-f]{12}-[0-9]+")
    private val ONLINE_TAG_PATTERN = Regex("native-arm64-[0-9a-f]{12}-[0-9]+")
    private val SHA256_PATTERN = Regex("[0-9a-f]{64}")

    internal class ReleaseCache(
        private val now: () -> Long = SystemClock::elapsedRealtime,
        private val request: suspend () -> MkxpReleasesResult,
    ) {
        private val lock = Mutex()
        private var cached: MkxpReleasesResult? = null
        private var refreshAfter = 0L

        fun peek(): MkxpReleasesResult? = cached

        suspend fun load(retryFailure: Boolean = false): MkxpReleasesResult = lock.withLock {
            val previous = cached
            if (previous != null && now() < refreshAfter &&
                !(retryFailure && previous is MkxpReleasesResult.Failed)
            ) {
                return@withLock previous
            }
            val result = request()
            cached = result
            refreshAfter = now() + if (result is MkxpReleasesResult.Success) RELEASE_CACHE_MS else RETRY_DELAY_MS
            result
        }
    }

    private val releaseCache = ReleaseCache { fetchReleases() }
    private val _stateRevision = MutableStateFlow(0)
    val stateRevision: StateFlow<Int> = _stateRevision.asStateFlow()
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadLock = Any()
    @Volatile
    private var downloadJob: Job? = null
    @Volatile
    private var activeDownloadConnection: HttpURLConnection? = null
    @Volatile
    private var importActive: Boolean = false
    private val _downloadStatus = MutableStateFlow<MkxpDownloadStatus>(MkxpDownloadStatus.Idle)
    val downloadStatus: StateFlow<MkxpDownloadStatus> = _downloadStatus.asStateFlow()

    /** 与启动准备一致：下载内核损坏时以随包内置内核比较。成功缓存 30 分钟，失败后 60 秒重试。 */
    suspend fun checkUpdate(context: Context): MkxpKernelUpdate? = withContext(Dispatchers.IO) {
        val result = releaseCache.load()
        if (result !is MkxpReleasesResult.Success) return@withContext null
        val latest = result.releases.firstOrNull() ?: return@withContext null
        updateFrom(currentState(context), latest)
    }

    suspend fun currentState(context: Context): MkxpKernelState = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val kernel = MkxpKernelStore.verifiedActive(app)
        if (kernel != null) {
            MkxpKernelState(kernel.tag, kernel.sha256, kernel.local, kernel.dependencyOverride)
        } else {
            MkxpKernelState(null, MkxpKernelStore.bundled().sha256)
        }
    }

    internal fun updateFrom(
        current: MkxpKernelState,
        latest: MkxpKernelRelease,
    ): MkxpKernelUpdate? {
        if (current.sha256.isNullOrBlank() || current.sha256.equals(latest.sha256, ignoreCase = true)) return null
        return MkxpKernelUpdate(current, latest.tag)
    }

    private fun bumpStateRevision() {
        _stateRevision.update { it + 1 }
    }

    /** 后台下载，离开页面不取消。 */
    fun startDownload(context: Context, release: MkxpKernelRelease) {
        val app = context.applicationContext
        synchronized(downloadLock) {
            val existing = downloadJob
            if ((existing != null && existing.isActive) || importActive) return
            downloadJob = null
            _downloadStatus.value = MkxpDownloadStatus.Downloading(release, 0L, release.sizeBytes)
            val job = downloadScope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    val result = try {
                        downloadAndSwitch(app, release) { downloaded, total ->
                            synchronized(downloadLock) {
                                if (downloadJob === self && _downloadStatus.value.let {
                                        it is MkxpDownloadStatus.Downloading && it.release.tag == release.tag
                                    }
                                ) {
                                    _downloadStatus.value = MkxpDownloadStatus.Downloading(release, downloaded, total)
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Unexpected mkxp-z kernel download failure", error)
                        AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_DOWNLOAD", error = error)
                        MkxpSwitchResult.Failed(MkxpKernelError.DOWNLOAD_FAILED)
                    }
                    synchronized(downloadLock) {
                        if (downloadJob === self) {
                            _downloadStatus.value = when (result) {
                                is MkxpSwitchResult.Success -> MkxpDownloadStatus.Completed(result.tag)
                                is MkxpSwitchResult.Failed -> if (self?.isActive == true) {
                                    MkxpDownloadStatus.Failed(release.tag, result.error)
                                } else {
                                    _downloadStatus.value
                                }
                            }
                        }
                    }
                } finally {
                    synchronized(downloadLock) {
                        if (downloadJob === self) downloadJob = null
                    }
                }
            }
            downloadJob = job
            job.start()
        }
    }

    fun cancelDownload() {
        synchronized(downloadLock) {
            val job = downloadJob ?: return
            _downloadStatus.value = MkxpDownloadStatus.Idle
            job.cancel()
        }
        activeDownloadConnection?.disconnect()
    }

    fun clearFinishedStatus() {
        synchronized(downloadLock) {
            if (downloadJob?.isActive != true) _downloadStatus.value = MkxpDownloadStatus.Idle
        }
    }

    suspend fun loadReleases(): MkxpReleasesResult = withContext(Dispatchers.IO) {
        releaseCache.load(retryFailure = true)
    }

    private fun fetchReleases(): MkxpReleasesResult {
        val raw = try {
            fetchReleasesJson()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Cannot fetch mkxp-z releases", error)
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_RELEASES", error = error)
            return MkxpReleasesResult.Failed(MkxpKernelError.NETWORK)
        } ?: return MkxpReleasesResult.Failed(MkxpKernelError.NETWORK)
        val candidates = try {
            parseReleaseCandidates(raw)
        } catch (error: Exception) {
            Log.w(TAG, "Cannot parse mkxp-z releases", error)
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_RELEASES", reason = "PARSE", error = error)
            return MkxpReleasesResult.Failed(MkxpKernelError.NETWORK)
        }
        if (candidates.isEmpty()) return MkxpReleasesResult.Failed(MkxpKernelError.NO_RELEASES)
        val releases = ArrayList<MkxpKernelRelease>()
        for (candidate in candidates) {
            if (releases.size >= MAX_RELEASES) break
            val manifestText = try {
                fetchAssetText(candidate.manifestUrl)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: continue
            val release = try {
                parseKernelRelease(candidate.tag, candidate.publishedAt, manifestText, candidate.downloadUrl, candidate.sizeBytes, candidate.sumsUrl)
            } catch (_: Exception) {
                null
            } ?: continue
            if (!compatibleWithBundled(release)) continue
            val sumsText = try {
                fetchAssetText(candidate.sumsUrl)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: continue
            if (!verifySums(sumsText, manifestText, release)) continue
            releases += release
        }
        if (releases.isEmpty()) return MkxpReleasesResult.Failed(MkxpKernelError.NO_RELEASES)
        return MkxpReleasesResult.Success(releases)
    }

    /** 候选是否与当前宿主兼容：契约三元组与 SDL2/libc++ 依赖摘要都必须与随包一致。 */
    internal fun compatibleWithBundled(release: MkxpKernelRelease): Boolean =
        MkxpKernelStore.compatibleContract(
            release.hostApiVersion,
            release.runtimeDataVersion,
            release.overlayFormatVersion,
        ) && MkxpKernelStore.dependencyMatchesBundled(release.sdl2Sha256, release.cxxSha256)

    internal fun parseKernelRelease(
        tag: String,
        publishedAt: String,
        manifestText: String,
        downloadUrl: String,
        sizeBytes: Long,
        sumsUrl: String = "",
    ): MkxpKernelRelease? {
        if (!TAG_PATTERN.matches(tag) || !downloadUrl.startsWith("https://")) return null
        val json = JSONObject(manifestText)
        // 契约版本必须是 JSON 整数；字符串 "1" 或浮点数不视为兼容。
        val host = json.opt("hostApiVersion") as? Int ?: return null
        val runtime = json.opt("runtimeDataVersion") as? Int ?: return null
        val overlay = json.opt("overlayFormatVersion") as? Int ?: return null
        if (host < 1 || runtime < 1 || overlay < 1) return null
        if (json.optInt("schema", -1) != 1) return null
        if (json.optString("abi") != "arm64-v8a") return null
        if (json.optInt("api", 0) < 26) return null
        if (json.optString("library") != MAIN_LIBRARY) return null
        val sha = json.optString("sha256", "").lowercase()
        if (!SHA256_PATTERN.matches(sha)) return null
        val declaredSize = json.optLong("size", -1L)
        if (sizeBytes > 0 && declaredSize > 0 && declaredSize != sizeBytes) return null
        val libraries = json.optJSONArray("libraries") ?: return null
        if (libraries.length() != 3) return null
        val seen = HashSet<String>()
        var mainSize = -1L
        var sdl: String? = null
        var cxx: String? = null
        for (index in 0 until libraries.length()) {
            val entry = libraries.optJSONObject(index) ?: return null
            val name = entry.optString("name")
            if (!seen.add(name)) return null
            val digest = entry.optString("sha256", "").lowercase()
            if (!SHA256_PATTERN.matches(digest)) return null
            when (name) {
                SDL2_LIBRARY -> sdl = digest
                CXX_LIBRARY -> cxx = digest
                MAIN_LIBRARY -> {
                    if (digest != sha) return null
                    mainSize = entry.optLong("size", -1L)
                }
                else -> return null
            }
        }
        if (sdl == null || cxx == null || mainSize < 0L) return null
        if (declaredSize >= 0 && mainSize != declaredSize) return null
        return MkxpKernelRelease(
            tag = tag,
            sha256 = sha,
            sdl2Sha256 = sdl,
            cxxSha256 = cxx,
            hostApiVersion = host,
            runtimeDataVersion = runtime,
            overlayFormatVersion = overlay,
            downloadUrl = downloadUrl,
            sizeBytes = sizeBytes,
            sumsUrl = sumsUrl,
        )
    }

    /**
     * Verifies a release's SHA256SUMS covers manifest.json and the main library
     * with the exact digests declared by the manifest, and that declared
     * dependency digests (if listed) match too.
     */
    internal fun verifySums(sumsText: String, manifestText: String, release: MkxpKernelRelease): Boolean {
        val sums = LinkedHashMap<String, String>()
        for (rawLine in sumsText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size != 2) return false
            val digest = parts[0].lowercase()
            if (!SHA256_PATTERN.matches(digest)) return false
            val name = parts[1].trim().removePrefix("*").substringAfterLast('/')
            if (name.isEmpty()) return false
            if (sums.put(name, digest) != null) return false
        }
        val manifestDigest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(manifestText.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        if (sums[MANIFEST_ASSET] != manifestDigest) return false
        if (sums[MAIN_LIBRARY] != release.sha256) return false
        val sdl = sums[SDL2_LIBRARY] ?: return false
        val cxx = sums[CXX_LIBRARY] ?: return false
        return sdl == release.sdl2Sha256 && cxx == release.cxxSha256
    }

    internal data class ReleaseCandidate(
        val tag: String,
        val publishedAt: String,
        val downloadUrl: String,
        val manifestUrl: String,
        val sizeBytes: Long,
        val sumsUrl: String,
    )

    internal fun parseReleaseCandidates(raw: String): List<ReleaseCandidate> {
        val releases = JSONArray(raw)
        val result = mutableListOf<Pair<Instant, ReleaseCandidate>>()
        for (index in 0 until releases.length()) {
            val release = releases.optJSONObject(index) ?: continue
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
            val tag = release.optString("tag_name").trim()
            if (!ONLINE_TAG_PATTERN.matches(tag)) continue
            val assets = release.optJSONArray("assets") ?: continue
            val byName = (0 until assets.length())
                .mapNotNull { assets.optJSONObject(it) }
                .associateBy { it.optString("name") }
            val library = byName[MAIN_LIBRARY] ?: continue
            val manifest = byName[MANIFEST_ASSET] ?: continue
            val sums = byName[SUMS_ASSET] ?: continue
            if (byName[SDL2_LIBRARY] == null || byName[CXX_LIBRARY] == null) continue
            val downloadUrl = library.optString("browser_download_url").trim()
            val manifestUrl = manifest.optString("browser_download_url").trim()
            val sumsUrl = sums.optString("browser_download_url").trim()
            if (!downloadUrl.startsWith("https://") || !manifestUrl.startsWith("https://") || !sumsUrl.startsWith("https://")) continue
            val publishedAt = release.optString("published_at")
            val published = try {
                Instant.parse(publishedAt)
            } catch (_: DateTimeParseException) {
                Instant.MIN
            }
            result += published to ReleaseCandidate(
                tag = tag,
                publishedAt = publishedAt,
                downloadUrl = downloadUrl,
                manifestUrl = manifestUrl,
                sizeBytes = library.optLong("size", 0L),
                sumsUrl = sumsUrl,
            )
        }
        return result.sortedByDescending { it.first }.take(MAX_RELEASE_CANDIDATES).map { it.second }
    }

    suspend fun downloadAndSwitch(
        context: Context,
        release: MkxpKernelRelease,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): MkxpSwitchResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!TAG_PATTERN.matches(release.tag) || !SHA256_PATTERN.matches(release.sha256) ||
            !release.downloadUrl.startsWith("https://")
        ) {
            return@withContext MkxpSwitchResult.Failed(MkxpKernelError.DOWNLOAD_FAILED)
        }
        if (!compatibleWithBundled(release)) {
            return@withContext MkxpSwitchResult.Failed(MkxpKernelError.APP_UPDATE_REQUIRED)
        }
        val candidate = MkxpKernelStore.Candidate(
            tag = release.tag,
            sha256 = release.sha256,
            sdl2Sha256 = release.sdl2Sha256,
            cxxSha256 = release.cxxSha256,
            hostApiVersion = release.hostApiVersion,
            runtimeDataVersion = release.runtimeDataVersion,
            overlayFormatVersion = release.overlayFormatVersion,
        )
        val installed = MkxpKernelStore.verifiedActive(app)
        if (installed != null && installed.tag == release.tag && installed.sha256 == release.sha256) {
            return@withContext if (MkxpKernelStore.activate(app, candidate, local = false)) {
                bumpStateRevision()
                MkxpSwitchResult.Success(release.tag)
            } else {
                MkxpSwitchResult.Failed(MkxpKernelError.STORAGE)
            }
        }
        val downloadDir = File(app.cacheDir, "mkxp-kernel").apply { mkdirs() }
        if (release.sizeBytes > 0) {
            val available = runCatching { StatFs(downloadDir.absolutePath).availableBytes }.getOrNull()
            // Peak usage: cache .part + immutable version copy (~2x) + margin.
            if (available != null && available < release.sizeBytes * 2 + MIN_FREE_MARGIN_BYTES) {
                return@withContext MkxpSwitchResult.Failed(MkxpKernelError.STORAGE)
            }
        }
        downloadDir.listFiles { file -> file.name.endsWith(".part") }?.forEach { it.delete() }
        val temp = try {
            File.createTempFile("mkxp_", ".part", downloadDir)
        } catch (error: Exception) {
            Log.w(TAG, "Cannot create mkxp-z temp file", error)
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_DOWNLOAD", reason = "TEMP_FILE", error = error)
            return@withContext MkxpSwitchResult.Failed(MkxpKernelError.STORAGE)
        }
        try {
            if (release.sumsUrl.startsWith("https://")) {
                val sumsText = fetchAssetText(release.sumsUrl)
                    ?: return@withContext MkxpSwitchResult.Failed(MkxpKernelError.CHECKSUM_MISMATCH)
                val manifestText = fetchAssetText(
                    release.sumsUrl.substringBeforeLast('/') + "/" + MANIFEST_ASSET,
                )
                // When the manifest is not co-located, verify the main library digest only.
                if (manifestText != null) {
                    val manifestDigest = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(manifestText.toByteArray(Charsets.UTF_8))
                        .joinToString("") { "%02x".format(it) }
                    val entries = sumsText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
                        .associate { line ->
                            val parts = line.split(Regex("\\s+"), limit = 2)
                            if (parts.size != 2) return@withContext MkxpSwitchResult.Failed(MkxpKernelError.CHECKSUM_MISMATCH)
                            parts[1].trim().removePrefix("*").substringAfterLast('/') to parts[0].lowercase()
                        }
                    if (entries[MANIFEST_ASSET] != manifestDigest || entries[MAIN_LIBRARY] != release.sha256) {
                        return@withContext MkxpSwitchResult.Failed(MkxpKernelError.CHECKSUM_MISMATCH)
                    }
                } else if (!sumsText.contains(release.sha256)) {
                    return@withContext MkxpSwitchResult.Failed(MkxpKernelError.CHECKSUM_MISMATCH)
                }
            }
            downloadTo(temp, release, onProgress)
            coroutineContext.ensureActive()
            if (!MkxpKernelStore.digestMatches(temp, release.sha256)) {
                AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_DOWNLOAD", reason = "CHECKSUM_MISMATCH")
                return@withContext MkxpSwitchResult.Failed(MkxpKernelError.CHECKSUM_MISMATCH)
            }
            coroutineContext.ensureActive()
            try {
                MkxpKernelStore.installDownloaded(
                    app,
                    candidate,
                    temp,
                    isCancelled = { coroutineContext[Job]?.isActive == false },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: MkxpKernelStore.DownloadCancelledException) {
                throw CancellationException("Download cancelled")
            } catch (error: Exception) {
                Log.w(TAG, "Cannot install downloaded mkxp-z kernel", error)
                AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_INSTALL", error = error)
                return@withContext MkxpSwitchResult.Failed(MkxpKernelError.STORAGE)
            } finally {
                bumpStateRevision()
            }
            pruneOldVersions(app, keepTags = setOf(release.tag) + cachedReleaseTags())
            MkxpSwitchResult.Success(release.tag)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            coroutineContext.ensureActive()
            Log.w(TAG, "Cannot download mkxp-z kernel ${release.tag}", error)
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_DOWNLOAD", error = error)
            MkxpSwitchResult.Failed(MkxpKernelError.DOWNLOAD_FAILED)
        } finally {
            temp.delete()
        }
    }

    fun useBundled(context: Context): Boolean {
        val app = context.applicationContext
        if (MkxpKernelStore.verifiedActive(app) == null) {
            // Already bundled: clearing a stale/corrupt marker is a successful no-op.
            MkxpKernelStore.useBundled(app)
            bumpStateRevision()
            return true
        }
        val restored = MkxpKernelStore.useBundled(app)
        if (restored) bumpStateRevision()
        return restored
    }

    /**
     * 导入本地测试内核：仅隔离 Debug 包开放（[isLocalImportAllowed]），需配套可信清单文本
     * （格式与 Release `manifest.json` 相同）；校验摘要、兼容契约与 SDL2/libc++ 依赖后激活。
     */
    suspend fun importLocalKernel(
        context: Context,
        libraryUri: Uri,
        manifestText: String,
    ): MkxpImportResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!isLocalImportAllowed(app)) {
            return@withContext MkxpImportResult.Failed(MkxpKernelError.IMPORT_FAILED)
        }
        synchronized(downloadLock) {
            val existing = downloadJob
            if ((existing != null && existing.isActive) || importActive) {
                return@withContext MkxpImportResult.Failed(MkxpKernelError.IMPORT_FAILED)
            }
            importActive = true
        }
        val importDir = File(app.cacheDir, "mkxp-kernel").apply { mkdirs() }
        var temp: File? = null
        try {
            val tag = try {
                localTag(manifestText)
            } catch (_: Exception) {
                null
            }
            val release = if (tag == null) null else try {
                parseKernelRelease(
                    tag = tag,
                    publishedAt = "",
                    manifestText = manifestText,
                    downloadUrl = "https://local.invalid/libmkxp-z.so",
                    sizeBytes = 0L,
                )
            } catch (_: Exception) {
                null
            }
            if (release == null) {
                synchronized(downloadLock) { importActive = false }
                return@withContext MkxpImportResult.Failed(MkxpKernelError.IMPORT_FAILED)
            }
            if (!compatibleWithBundled(release)) {
                return@withContext MkxpImportResult.Failed(MkxpKernelError.APP_UPDATE_REQUIRED).also {
                    synchronized(downloadLock) { importActive = false }
                }
            }
            temp = try {
                File.createTempFile("mkxp_import_", ".part", importDir)
            } catch (error: Exception) {
                Log.w(TAG, "Cannot create local kernel temp file", error)
                return@withContext MkxpImportResult.Failed(MkxpKernelError.IMPORT_FAILED).also {
                    synchronized(downloadLock) { importActive = false }
                }
            }
            val input = app.contentResolver.openInputStream(libraryUri)
                ?: throw IOException("Cannot open local kernel source")
            input.use { source ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        if (copied > MAX_DOWNLOAD_BYTES) throw IOException("mkxp-z local kernel exceeds size limit")
                        output.write(buffer, 0, read)
                    }
                }
            }
            val candidate = MkxpKernelStore.Candidate(
                tag = release.tag,
                sha256 = release.sha256,
                sdl2Sha256 = release.sdl2Sha256,
                cxxSha256 = release.cxxSha256,
                hostApiVersion = release.hostApiVersion,
                runtimeDataVersion = release.runtimeDataVersion,
                overlayFormatVersion = release.overlayFormatVersion,
            )
            if (!MkxpKernelStore.digestMatches(temp, release.sha256)) {
                return@withContext MkxpImportResult.Failed(MkxpKernelError.CHECKSUM_MISMATCH)
            }
            try {
                MkxpKernelStore.installDownloaded(
                    app,
                    candidate,
                    temp,
                    local = release.tag.startsWith("local-"),
                    isCancelled = { coroutineContext[Job]?.isActive == false },
                )
            } catch (error: MkxpKernelStore.DownloadCancelledException) {
                throw CancellationException("Import cancelled")
            } finally {
                bumpStateRevision()
            }
            pruneOldVersions(app, keepTags = setOf(release.tag))
            MkxpImportResult.Success
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Cannot import local mkxp-z kernel", error)
            AppDiagnostics.record(AppDiagnosticOperation.UPDATE, "MKXP_KERNEL_IMPORT", error = error)
            MkxpImportResult.Failed(MkxpKernelError.IMPORT_FAILED)
        } finally {
            temp?.delete()
            synchronized(downloadLock) { importActive = false }
        }
    }

    /** 本地测试导入只在隔离 Debug 包开放（包名带 `.debug` 或包含 `.probe`/`.mkxptest`）。 */
    internal fun isLocalImportAllowed(context: Context): Boolean {
        val packageName = context.packageName
        val debugBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return debugBuild && (packageName.endsWith(".debug") || packageName.contains(".mkxpprobe") || packageName.contains(".mkxptest") || packageName.contains(".probe"))
    }

    private fun localTag(manifestText: String): String {
        val json = JSONObject(manifestText)
        val commit = json.optString("sourceCommit", "").take(12).lowercase()
        if (Regex("[0-9a-f]{12}").matches(commit)) return "local-arm64-$commit-0"
        // No commit metadata: derive a stable unique suffix from the manifest digest
        // so distinct local kernels do not overwrite the same immutable tag directory.
        val sha = json.optString("sha256", "").lowercase()
        if (!SHA256_PATTERN.matches(sha)) throw IOException("missing manifest sha256")
        return "local-arm64-${sha.take(12)}-0"
    }

    private fun cachedReleaseTags(): Set<String> {
        val result = releaseCacheSnapshot() as? MkxpReleasesResult.Success ?: return emptySet()
        return result.releases.mapTo(LinkedHashSet()) { it.tag }
    }

    private fun releaseCacheSnapshot(): MkxpReleasesResult? {
        // Access only a previously loaded cache entry; never triggers network here.
        return releaseCache.peek()
    }

    private fun pruneOldVersions(context: Context, keepTags: Set<String>) {
        try {
            MkxpKernelStore.pruneVersions(context, keepTags)
        } catch (_: Exception) {
            // Cleanup is best-effort and must never fail an already successful switch.
        }
    }

    private fun fetchReleasesJson(): String? {
        val connection = openHttps(
            RELEASES_API,
            mapOf("Accept" to "application/vnd.github+json", "Cache-Control" to "no-cache"),
        )
        try {
            return connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                reader.readTextCapped(MAX_JSON_CHARS)
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchAssetText(url: String): String? {
        val connection = openHttps(url, mapOf("Cache-Control" to "no-cache"))
        try {
            return connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                reader.readTextCapped(MAX_JSON_CHARS)
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun downloadTo(
        target: File,
        release: MkxpKernelRelease,
        onProgress: (Long, Long) -> Unit,
    ) {
        val connection = openHttps(release.downloadUrl) { activeDownloadConnection = it }
        try {
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
            val byteLimit = if (release.sizeBytes > 0) release.sizeBytes else MAX_DOWNLOAD_BYTES
            var downloaded = 0L
            var lastReportAt = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        downloaded += read
                        if (downloaded > byteLimit || downloaded > MAX_DOWNLOAD_BYTES) {
                            throw IOException("mkxp-z kernel exceeds expected size")
                        }
                        output.write(buffer, 0, read)
                        val now = System.currentTimeMillis()
                        if (now - lastReportAt >= 100 || (total > 0 && downloaded >= total)) {
                            lastReportAt = now
                            onProgress(downloaded, total)
                        }
                    }
                }
            }
            if (release.sizeBytes > 0 && downloaded != release.sizeBytes) {
                throw IOException("Unexpected mkxp-z kernel size: $downloaded != ${release.sizeBytes}")
            }
            onProgress(downloaded, if (total > 0) total else downloaded)
        } finally {
            if (activeDownloadConnection === connection) activeDownloadConnection = null
            connection.disconnect()
        }
    }

    private fun openHttps(
        location: String,
        headers: Map<String, String> = emptyMap(),
        onConnection: ((HttpURLConnection?) -> Unit)? = null,
    ): HttpURLConnection {
        var current = location
        for (redirects in 0..5) {
            val uri = try {
                URI.create(current)
            } catch (error: IllegalArgumentException) {
                throw IOException("Invalid URL: $current", error)
            }
            if (!"https".equals(uri.scheme, ignoreCase = true)) {
                throw IOException("Refusing non-HTTPS URL")
            }
            val connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", "TyranorNext/1.0")
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            onConnection?.invoke(connection)
            val code = try {
                connection.responseCode
            } catch (error: IOException) {
                connection.disconnect()
                onConnection?.invoke(null)
                throw error
            }
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val next = connection.getHeaderField("Location")
                connection.disconnect()
                onConnection?.invoke(null)
                if (next.isNullOrBlank()) throw IOException("Redirect has no Location")
                current = uri.resolve(next.trim()).toString()
                continue
            }
            if (code !in 200..299) {
                connection.disconnect()
                onConnection?.invoke(null)
                throw IOException("HTTP $code")
            }
            return connection
        }
        throw IOException("Too many redirects")
    }
}
