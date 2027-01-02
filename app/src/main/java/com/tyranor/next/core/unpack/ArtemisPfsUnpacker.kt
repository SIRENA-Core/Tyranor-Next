package com.tyranor.next.core.unpack

import android.util.Log
import com.core.diagnostics.DiagnosticCode
import com.core.diagnostics.DiagnosticDetails
import com.core.diagnostics.DiagnosticSeverity
import com.core.diagnostics.DiagnosticSource
import com.core.diagnostics.Diagnostics
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.text.Charsets.UTF_8

/**
 * Artemis base patcher for titles whose required startup files are packed in .pfs archives.
 *
 * Some Artemis games ship without loose Android startup files. The native engine expects a few
 * bootstrap entries such as system.ini and the BOOT script to exist on disk, so we extract only
 * those small required entries and let the engine continue streaming the rest from the archive.
 */
object ArtemisPfsUnpacker {
    private const val TAG = "ArtemisPfsUnpacker"

    /** 条目表长度上限（表本身很小，50MB 足够）。 */
    private const val MAX_ENTRY_BYTES = 50L * 1024 * 1024

    /** 单条目数据上限：原版补丁无上限，OP 视频常见 300MB~1GB；保留 3GB 兜底防损坏封包。 */
    private const val MAX_ENTRY_DATA_BYTES = 3L * 1024 * 1024 * 1024

    /** 单次补丁写出总量上限：视频全部解出可能到数 GB（原版无限制）。 */
    private const val MAX_TOTAL_BYTES = 8L * 1024 * 1024 * 1024
    private const val MAX_ENTRY_COUNT = 10_000
    private const val MAX_NAME_BYTES = 4096

    /** 流式解包缓冲：大视频不再整块进内存，避免 OOM。 */
    private const val COPY_BUFFER_BYTES = 1 * 1024 * 1024
    private val PFS_ARCHIVE_NAME_RE = Regex("^(.+)\\.pfs(\\.\\d{3})?$")
    private const val NORMALIZE_JOURNAL_NAME = ".tyranor-artemis-pfs-normalize.journal"
    private const val NORMALIZE_JOURNAL_TEMP_PREFIX = ".tyranor-pfs-journal-"
    private const val NORMALIZE_JOURNAL_HEADER = "v1"
    private const val MAX_NORMALIZE_JOURNAL_BYTES = 64L * 1024
    private const val STALE_JOURNAL_TEMP_AGE_MS = 5L * 60 * 1000
    private val normalizeLock = Any()

    private val GAME_OS_LINE_RE = Regex("""[\t\s]+?game\.os[\s\t]+?=[^=].+""")

    private const val MANAGED_BLOCK_BEGIN = "; TYRANOR_NEXT_ARTEMIS_SETTINGS_BEGIN"
    private const val MANAGED_BLOCK_END = "; TYRANOR_NEXT_ARTEMIS_SETTINGS_END"
    private val MANAGED_ANDROID_KEYS = setOf(
        "WIDTH",
        "HEIGHT",
        "SIDECUT",
        "SURFACE_CACHE_SIZE",
        "FONT_CACHE_SIZE",
        "POWER_SAVING",
    )
    private val MANAGED_RESOLUTIONS = setOf(1920 to 1080, 1280 to 720, 960 to 540)
    private val MANAGED_SURFACE_CACHE_VALUES = setOf("67108864", "134217728", "268435456")
    private val MANAGED_FONT_CACHE_VALUES = setOf("8388608", "16777216", "33554432", "67108864")

    data class AndroidSettings(
        val resolution: String = "",
        val sideCut: String = "",
        val surfaceCacheSize: String = "",
        val fontCacheSize: String = "",
        val powerSaving: String = "",
    ) {
        fun hasOverrides(): Boolean =
            resolution.isNotBlank() ||
                sideCut.isNotBlank() ||
                surfaceCacheSize.isNotBlank() ||
                fontCacheSize.isNotBlank() ||
                powerSaving.isNotBlank()
    }

    fun needsBasePatch(rootPath: String?): Boolean {
        if (rootPath.isNullOrBlank() || rootPath.startsWith("content://")) return false
        val dir = File(rootPath)
        if (!dir.isDirectory) return false
        if (runCatching { hasPendingNormalizationJournal(dir) }.getOrDefault(false)) return true
        val pfsFiles = listPfsFiles(dir)
        if (pfsFiles.isEmpty()) return false
        if (runCatching { planRootPfsNormalization(dir, pfsFiles, logReasons = false).isNotEmpty() }.getOrDefault(false)) {
            return true
        }
        val systemIni = File(dir, "system.ini")
        if (!systemIni.isFile) return true
        return hasMissingStartupFile(dir, systemIni)
    }

    fun applyBasePatch(rootPath: String?, force: Boolean = false): Boolean {
        if (!force && !needsBasePatch(rootPath)) return true
        val dir = File(rootPath.orEmpty())
        var totalBytes = 0L
        return synchronized(normalizeLock) {
            try {
                if (!normalizeSinglePfsFamilyToRoot(dir)) return@synchronized false
                if (!force) {
                    val systemIni = File(dir, "system.ini")
                    if (systemIni.isFile && !hasMissingStartupFile(dir, systemIni)) {
                        return@synchronized true
                    }
                }
                for (pfs in listPfsFiles(dir)) {
                    totalBytes += unpackPfs(dir, pfs)
                    if (totalBytes > MAX_TOTAL_BYTES) {
                        logWarn("base patch total bytes exceed limit, abort")
                        return@synchronized false
                    }
                }
                ensureSystemIni(dir)
                ensureBootFileAvailable(dir)
                true
            } catch (error: Exception) {
                logWarn("apply base patch failed root=$rootPath", error)
                false
            }
        }
    }

    /**
     * Windows 环境补丁（对齐原版 Tyranor `F.K`）：从 PFS 解出 `system.lua`/`init.lua`，
     * 并把其中 `game.os = ...` 行强制改写为 `game.os = "windows"`（幂等：已改写行不再命中）。
     *
     * 无 PFS 封包（已解包目录）时，对目录内既有的同名 lua 文件做兜底改写。
     */
    fun applyWindowsEnvPatch(rootPath: String?): Boolean {
        if (rootPath.isNullOrBlank() || rootPath.startsWith("content://")) return false
        val dir = File(rootPath)
        if (!dir.isDirectory) return false
        return synchronized(normalizeLock) {
            try {
                if (!normalizeSinglePfsFamilyToRoot(dir)) return@synchronized false
                for (pfs in listPfsFiles(dir)) {
                    unpackPfs(dir, pfs, ::shouldExtractWindowsEnvEntry, rewriteWindowsEnv = true)
                }
                for (file in windowsEnvCandidateFiles(dir)) {
                    forceGameOsWindows(file)
                }
                true
            } catch (error: Exception) {
                logWarn("apply Windows env patch failed root=$rootPath", error)
                false
            }
        }
    }

    private fun shouldExtractWindowsEnvEntry(relPath: String): Boolean {
        val baseName = relPath.lowercase(Locale.ROOT).substringAfterLast('/')
        return baseName == "system.lua" || baseName == "init.lua"
    }

    /** 无封包场景的兜底位置（目录直放 / system 子目录）。 */
    private fun windowsEnvCandidateFiles(dir: File): List<File> = listOf(
        File(dir, "system.lua"),
        File(dir, "init.lua"),
        File(dir, "system/system.lua"),
        File(dir, "system/init.lua"),
    )

    /** 原版正则：整行匹配 `[\t\s]+?game\.os[\s\t]+?=[^=].+`，命中即整行替换。 */
    private fun forceGameOsWindows(file: File): Boolean {
        if (!file.isFile) return false
        return try {
            val original = file.readText(Charsets.UTF_8)
            val lines = original.split('\n')
            val rewritten = buildString {
                lines.forEachIndexed { index, line ->
                    val hasCr = line.endsWith('\r')
                    val body = if (hasCr) line.dropLast(1) else line
                    append(
                        if (GAME_OS_LINE_RE.matches(body)) {
                            if (hasCr) "game.os = \"windows\"\r" else "game.os = \"windows\""
                        } else {
                            line
                        },
                    )
                    if (index != lines.lastIndex) append('\n')
                }
            }
            if (rewritten == original) return false
            if (!writeBytesAtomically(file, rewritten.toByteArray(Charsets.UTF_8))) {
                logWarn("patch Windows env failed ${file.name}")
                return false
            }
            logInfo("patched Windows env ${file.name}")
            true
        } catch (error: Exception) {
            logWarn("patch Windows env failed ${file.name}", error)
            false
        }
    }

    enum class AndroidSettingsResult { APPLIED, UNAVAILABLE, NORMALIZATION_BLOCKED }

    fun applyAndroidSettings(rootPath: String?, settings: AndroidSettings): AndroidSettingsResult {
        if (rootPath.isNullOrBlank() || rootPath.startsWith("content://")) return AndroidSettingsResult.UNAVAILABLE
        val dir = File(rootPath)
        if (!dir.isDirectory) return AndroidSettingsResult.UNAVAILABLE
        return synchronized(normalizeLock) {
            if (hasPendingNormalizationJournal(dir)) {
                return@synchronized AndroidSettingsResult.NORMALIZATION_BLOCKED
            }
            val systemIni = File(dir, "system.ini")
            if (!systemIni.isFile) {
                if (!settings.hasOverrides()) return@synchronized AndroidSettingsResult.APPLIED
                if (!extractSystemIniIfMissing(dir)) {
                    logWarn("skip Artemis Android settings: system.ini missing root=$rootPath")
                    return@synchronized AndroidSettingsResult.UNAVAILABLE
                }
            }
            try {
                val bytes = systemIni.readBytes()
                val charset = detectSystemIniCharset(bytes)
                val text = decodeSystemIni(bytes, charset)
                val patched = if (settings.hasOverrides()) {
                    ensureAndroidCompatibilityDefaults(patchAndroidSection(text, settings))
                } else {
                    restoreAndroidSectionDefaults(text)
                }
                if (patched != text) {
                    val encoded = (if (hasUtf8Bom(bytes)) "\uFEFF$patched" else patched).toByteArray(charset)
                    if (!writeBytesAtomically(systemIni, encoded)) {
                        logWarn("apply Artemis Android settings failed root=$rootPath")
                        return@synchronized AndroidSettingsResult.UNAVAILABLE
                    }
                    logInfo("applied Artemis Android settings root=$rootPath settings=$settings")
                }
                AndroidSettingsResult.APPLIED
            } catch (error: Exception) {
                logWarn("apply Artemis Android settings failed root=$rootPath", error)
                AndroidSettingsResult.UNAVAILABLE
            }
        }
    }

    private fun extractSystemIniIfMissing(dir: File): Boolean {
        val systemIni = File(dir, "system.ini")
        if (systemIni.isFile) return true
        return runCatching {
            for (pfs in listPfsFiles(dir)) {
                val written = unpackPfs(
                    gameDir = dir,
                    pfs = pfs,
                    shouldExtractEntry = { relPath -> relPath.equals("system.ini", ignoreCase = true) },
                )
                if (written > 0 && systemIni.isFile) {
                    logInfo("extracted system.ini from ${pfs.name}")
                    return true
                }
            }
            systemIni.isFile
        }.getOrElse { error ->
            logWarn("extract system.ini failed dir=${dir.path}", error)
            false
        }
    }

    private fun listPfsFilesOrNull(dir: File): List<File>? =
        runCatching { dir.listFiles()?.filter { it.isFile && isPfsName(it.name) } }
            .getOrNull()
            ?.sortedBy { it.name.lowercase(Locale.ROOT) }

    private fun listPfsFiles(dir: File): List<File> = listPfsFilesOrNull(dir).orEmpty()

    private data class PfsNameParts(val stem: String, val suffix: String)

    private fun parsePfsName(name: String): PfsNameParts? {
        val lower = name.lowercase(Locale.ROOT)
        val match = PFS_ARCHIVE_NAME_RE.matchEntire(lower) ?: return null
        val stem = match.groupValues[1]
        if (stem.isBlank() || stem.endsWith(".pfs") || stem.contains(".pfs.")) return null
        val volumeSuffix = match.groupValues[2]
        return PfsNameParts(stem = stem, suffix = ".pfs$volumeSuffix")
    }

    internal fun isPfsArchiveName(name: String): Boolean = parsePfsName(name) != null

    internal fun isNormalizationArtifactName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower == NORMALIZE_JOURNAL_NAME ||
            (lower.startsWith(NORMALIZE_JOURNAL_TEMP_PREFIX) && lower.endsWith(".tmp"))
    }

    private fun isPfsName(name: String): Boolean = isPfsArchiveName(name)

    /**
     * 仅在目录内存在唯一非 `root` 的 PFS 家族（含多点前缀，排除 `.pfs.bak`、双 `.pfs` 后缀与符号链接）
     * 且所有目标名互不冲突、目标路径不存在（含悬空符号链接）时，产出 `root.pfs` / `root.pfs.NNN` 改名计划。
     * `needsBasePatch` 与实际重命名共用此函数，避免冲突场景陷入重复提示/失败循环。
     */
    private fun planRootPfsNormalization(
        dir: File,
        pfsFiles: List<File>,
        logReasons: Boolean,
    ): List<Pair<File, File>> {
        if (pfsFiles.isEmpty()) return emptyList()
        val parsed = pfsFiles.mapNotNull { file -> parsePfsName(file.name)?.let { file to it } }
        if (parsed.size != pfsFiles.size) return emptyList()
        val stems = parsed.mapTo(linkedSetOf()) { it.second.stem }
        if (stems.any { it == "root" }) return emptyList()
        if (stems.size != 1) {
            if (logReasons) {
                recordNormalizationDiagnostic("PLAN", "MULTIPLE_FAMILIES", count = stems.size)
            }
            return emptyList()
        }
        val planned = mutableListOf<Pair<File, File>>()
        val targetLowerNames = mutableSetOf<String>()
        for ((source, parts) in parsed) {
            if (Files.isSymbolicLink(source.toPath())) {
                if (logReasons) {
                    recordNormalizationDiagnostic("PLAN", "SOURCE_SYMLINK")
                }
                return emptyList()
            }
            val targetName = "root${parts.suffix}"
            if (!isSafeJournalFileName(source.name) || !isSafeJournalFileName(targetName)) {
                if (logReasons) {
                    recordNormalizationDiagnostic("PLAN", "UNSAFE_NAME")
                }
                return emptyList()
            }
            if (!targetLowerNames.add(targetName)) {
                if (logReasons) {
                    recordNormalizationDiagnostic("PLAN", "DUPLICATE_TARGET")
                }
                return emptyList()
            }
            val target = File(dir, targetName)
            if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                if (logReasons) {
                    recordNormalizationDiagnostic("PLAN", "TARGET_EXISTS")
                }
                return emptyList()
            }
            planned += source to target
        }
        if (buildNormalizationJournalBytes(planned).size.toLong() > MAX_NORMALIZE_JOURNAL_BYTES) {
            if (logReasons) {
                recordNormalizationDiagnostic("PLAN", "JOURNAL_TOO_LARGE", count = planned.size)
            }
            return emptyList()
        }
        return planned
    }

    private fun normalizationJournalFile(dir: File): File = File(dir, NORMALIZE_JOURNAL_NAME)

    internal fun hasPendingNormalizationJournal(rootPath: String?): Boolean {
        if (rootPath.isNullOrBlank() || rootPath.startsWith("content://")) return false
        val dir = File(rootPath)
        if (!dir.isDirectory) return false
        return synchronized(normalizeLock) {
            runCatching { hasPendingNormalizationJournal(dir) }.getOrDefault(false)
        }
    }

    private fun hasPendingNormalizationJournal(dir: File): Boolean =
        Files.exists(normalizationJournalFile(dir).toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun buildNormalizationJournalBytes(planned: List<Pair<File, File>>): ByteArray =
        buildString {
            append(NORMALIZE_JOURNAL_HEADER).append('\n')
            for ((source, target) in planned) {
                append(source.name).append('\t').append(target.name).append('\n')
            }
        }.toByteArray(UTF_8)

    private fun syncParentDirectory(dir: File, stage: String = "WRITE"): Boolean {
        val dirPath = dir.toPath()
        if (!dirPath.fileSystem.supportedFileAttributeViews().contains("posix")) {
            return true
        }
        return try {
            FileChannel.open(dirPath, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use {
                it.force(true)
            }
            true
        } catch (error: Exception) {
            recordNormalizationDiagnostic(
                stage,
                "DIR_SYNC_FAILED",
                severity = DiagnosticSeverity.ERROR,
                error = error,
            )
            false
        }
    }

    private fun writeNormalizationJournal(dir: File, planned: List<Pair<File, File>>): Boolean {
        if (!planned.all { (source, target) ->
                isSafeJournalFileName(source.name) && isSafeJournalFileName(target.name)
            }
        ) {
            recordNormalizationDiagnostic("WRITE", "UNSAFE_NAME", severity = DiagnosticSeverity.ERROR)
            return false
        }
        val bytes = buildNormalizationJournalBytes(planned)
        if (bytes.size.toLong() > MAX_NORMALIZE_JOURNAL_BYTES) {
            recordNormalizationDiagnostic(
                "WRITE",
                "JOURNAL_TOO_LARGE",
                severity = DiagnosticSeverity.ERROR,
                count = planned.size,
            )
            return false
        }
        val journal = normalizationJournalFile(dir)
        val temp = dir.toPath().resolve("$NORMALIZE_JOURNAL_TEMP_PREFIX${UUID.randomUUID()}.tmp")
        var createdTemp = false
        return try {
            FileChannel.open(
                temp,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS,
            ).use { channel ->
                createdTemp = true
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    channel.write(buffer)
                }
                channel.force(true)
            }
            Files.move(temp, journal.toPath())
            if (!syncParentDirectory(dir)) {
                runCatching { Files.deleteIfExists(journal.toPath()) }
                return false
            }
            true
        } catch (error: Exception) {
            recordNormalizationDiagnostic(
                "WRITE",
                "PERSIST_FAILED",
                severity = DiagnosticSeverity.ERROR,
                error = error,
            )
            false
        } finally {
            if (createdTemp) {
                runCatching { Files.deleteIfExists(temp) }
            }
        }
    }

    private fun isSafeJournalFileName(name: String): Boolean =
        name.isNotEmpty() &&
            name != "." &&
            name != ".." &&
            !name.contains('/') &&
            !name.contains('\\') &&
            !name.contains('\t') &&
            !name.contains('\r') &&
            !name.contains('\n') &&
            !name.contains('\u0000')

    private fun readNormalizationJournal(dir: File): List<Pair<File, File>>? {
        val journal = normalizationJournalFile(dir)
        val path = journal.toPath()
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            recordNormalizationDiagnostic("READ", "NOT_REGULAR_FILE")
            return null
        }
        val bytes = try {
            val out = ByteArrayOutputStream()
            val buffer = ByteBuffer.allocate(COPY_BUFFER_BYTES)
            FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
                while (true) {
                    buffer.clear()
                    val read = channel.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (out.size().toLong() + read > MAX_NORMALIZE_JOURNAL_BYTES) {
                        recordNormalizationDiagnostic("READ", "TOO_LARGE")
                        return null
                    }
                    out.write(buffer.array(), 0, read)
                }
            }
            out.toByteArray()
        } catch (error: Exception) {
            recordNormalizationDiagnostic(
                "READ",
                "IO_FAILED",
                severity = DiagnosticSeverity.ERROR,
                error = error,
            )
            return null
        }
        val text = runCatching {
            UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrElse { error ->
            recordNormalizationDiagnostic("READ", "INVALID_UTF8", error = error)
            return null
        }
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').dropLastWhile { it.isEmpty() }
        if (lines.size < 2 || lines.first() != NORMALIZE_JOURNAL_HEADER) {
            recordNormalizationDiagnostic("READ", "BAD_HEADER")
            return null
        }
        val entries = mutableListOf<Pair<File, File>>()
        val sources = mutableSetOf<String>()
        val targets = mutableSetOf<String>()
        var expectedStem: String? = null
        for (rawLine in lines.drop(1)) {
            val cols = rawLine.split('\t')
            if (cols.size != 2) {
                recordNormalizationDiagnostic("READ", "BAD_ENTRY")
                return null
            }
            val sourceName = cols[0]
            val targetName = cols[1]
            if (!isSafeJournalFileName(sourceName) || !isSafeJournalFileName(targetName)) {
                recordNormalizationDiagnostic("READ", "UNSAFE_NAME")
                return null
            }
            val sourceParts = parsePfsName(sourceName) ?: return null
            val targetParts = parsePfsName(targetName) ?: return null
            if (sourceParts.stem == "root" || targetParts.stem != "root") {
                recordNormalizationDiagnostic("READ", "INVALID_STEM_TRANSITION")
                return null
            }
            if (sourceParts.suffix != targetParts.suffix || targetName != "root${sourceParts.suffix}") {
                recordNormalizationDiagnostic("READ", "INVALID_TARGET_NAME")
                return null
            }
            if (expectedStem == null) {
                expectedStem = sourceParts.stem
            } else if (sourceParts.stem != expectedStem) {
                recordNormalizationDiagnostic("READ", "MULTIPLE_STEMS")
                return null
            }
            if (!sources.add(sourceName.lowercase(Locale.ROOT)) ||
                !targets.add(targetName.lowercase(Locale.ROOT))
            ) {
                recordNormalizationDiagnostic("READ", "DUPLICATE_ENTRY")
                return null
            }
            entries += File(dir, sourceName) to File(dir, targetName)
        }
        return entries
    }

    private fun deleteNormalizationJournal(dir: File): Boolean {
        val journal = normalizationJournalFile(dir)
        return runCatching {
            Files.deleteIfExists(journal.toPath())
            true
        }.getOrElse { error ->
            recordNormalizationDiagnostic(
                "DELETE",
                "FAILED",
                severity = DiagnosticSeverity.ERROR,
                error = error,
            )
            false
        }
    }

    private fun allAtOriginalSources(entries: List<Pair<File, File>>): Boolean =
        entries.all { (source, target) ->
            Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)
        }

    private fun allAtTargets(entries: List<Pair<File, File>>): Boolean =
        entries.all { (source, target) ->
            !Files.exists(source.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS)
        }

    private fun hasUnexpectedPfsFiles(dir: File, allowedNames: Set<String>): Boolean {
        val files = listPfsFilesOrNull(dir) ?: return true
        return files.any { it.name.lowercase(Locale.ROOT) !in allowedNames }
    }

    private fun hasUnexpectedPfsFilesAfterMove(dir: File, expectedNames: Set<String>): Boolean {
        val files = listPfsFilesOrNull(dir) ?: return true
        return files.any { file ->
            if (file.name in expectedNames) {
                false
            } else {
                val caseInsensitiveMatch = expectedNames.firstOrNull {
                    it.equals(file.name, ignoreCase = true)
                }
                caseInsensitiveMatch == null || !runCatching {
                    Files.isSameFile(file.toPath(), File(dir, caseInsensitiveMatch).toPath())
                }.getOrDefault(false)
            }
        }
    }

    internal fun resumePendingNormalization(dir: File, beforeMove: () -> Unit = {}): Boolean {
        val entries = readNormalizationJournal(dir) ?: return false
        val journalNames = entries.flatMapTo(mutableSetOf()) { (source, target) ->
            listOf(source.name.lowercase(Locale.ROOT), target.name.lowercase(Locale.ROOT))
        }
        if (hasUnexpectedPfsFiles(dir, journalNames)) {
            recordNormalizationDiagnostic(
                "RESUME",
                "UNEXPECTED_PFS",
                severity = DiagnosticSeverity.ERROR,
                count = listPfsFiles(dir).size,
            )
            return false
        }
        val pending = mutableListOf<Pair<File, File>>()
        for ((source, target) in entries) {
            val sourcePath = source.toPath()
            val targetPath = target.toPath()
            val sourceExists = Files.exists(sourcePath, LinkOption.NOFOLLOW_LINKS)
            val targetExists = Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)
            val sourceRegular = Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS)
            val targetRegular = Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)
            when {
                !sourceExists && targetRegular -> Unit
                sourceRegular && !targetExists -> pending += source to target
                else -> {
                    recordNormalizationDiagnostic(
                        "RESUME",
                        "CONFLICT",
                        severity = DiagnosticSeverity.ERROR,
                        count = entries.size,
                    )
                    return false
                }
            }
        }
        for ((source, target) in pending) {
            if (!movePfsNoReplace(source, target, beforeMove)) {
                recordNormalizationDiagnostic("RESUME", "RENAME_FAILED", severity = DiagnosticSeverity.ERROR)
                return false
            }
        }
        if (!allAtTargets(entries)) {
            recordNormalizationDiagnostic("RESUME", "POST_CHECK_FAILED", severity = DiagnosticSeverity.ERROR)
            return false
        }
        val targetNames = entries.mapTo(mutableSetOf()) { it.second.name }
        if (hasUnexpectedPfsFilesAfterMove(dir, targetNames)) {
            recordNormalizationDiagnostic(
                "RESUME",
                "UNEXPECTED_PFS",
                severity = DiagnosticSeverity.ERROR,
                count = listPfsFiles(dir).size,
            )
            return false
        }
        if (!syncParentDirectory(dir, stage = "RESUME")) {
            return false
        }
        if (!deleteNormalizationJournal(dir)) {
            return false
        }
        recordNormalizationDiagnostic("RESUME", "COMPLETED", severity = DiagnosticSeverity.INFO, count = entries.size)
        return true
    }

    /**
     * 官方 Artemis 内核只打开 `root.pfs` 家族（`root.pfs` / `root.pfs.NNN`）。
     * 若存在未完成的归一化日志，先按日志恢复或续做；否则按 [planRootPfsNormalization] 预检并写入日志后再逐项重命名。
     * 全部完成或完整回滚后才清除日志，部分中断/回滚失败时保留日志供后续恢复。
     */
    internal fun normalizeSinglePfsFamilyToRoot(dir: File, beforeMove: () -> Unit = {}): Boolean = synchronized(normalizeLock) {
        cleanupStaleJournalTemps(dir)
        if (hasPendingNormalizationJournal(dir)) {
            return@synchronized resumePendingNormalization(dir)
        }
        val planned = planRootPfsNormalization(dir, listPfsFiles(dir), logReasons = true)
        if (planned.isEmpty()) return@synchronized true
        if (!writeNormalizationJournal(dir, planned)) return@synchronized false
        val renamed = mutableListOf<Pair<File, File>>()
        for ((source, target) in planned) {
            if (!movePfsNoReplace(source, target, beforeMove)) {
                recordNormalizationDiagnostic("RENAME", "FAILED", severity = DiagnosticSeverity.ERROR)
                for ((orig, dest) in renamed.asReversed()) {
                    if (!Files.exists(orig.toPath(), LinkOption.NOFOLLOW_LINKS) && !movePfsNoReplace(dest, orig)) {
                        recordNormalizationDiagnostic("ROLLBACK", "RESTORE_FAILED", severity = DiagnosticSeverity.ERROR)
                    }
                }
                if (allAtOriginalSources(planned)) {
                    if (syncParentDirectory(dir, stage = "ROLLBACK")) {
                        deleteNormalizationJournal(dir)
                    }
                } else {
                    recordNormalizationDiagnostic(
                        "ROLLBACK",
                        "INCOMPLETE",
                        severity = DiagnosticSeverity.ERROR,
                        count = renamed.size,
                    )
                }
                return@synchronized false
            }
            renamed += source to target
        }
        if (!allAtTargets(planned)) {
            recordNormalizationDiagnostic("RENAME", "POST_CHECK_FAILED", severity = DiagnosticSeverity.ERROR)
            return@synchronized false
        }
        val targetNames = planned.mapTo(mutableSetOf()) { it.second.name }
        if (hasUnexpectedPfsFilesAfterMove(dir, targetNames)) {
            recordNormalizationDiagnostic(
                "RENAME",
                "UNEXPECTED_PFS",
                severity = DiagnosticSeverity.ERROR,
                count = listPfsFiles(dir).size,
            )
            return@synchronized false
        }
        if (!syncParentDirectory(dir, stage = "RENAME")) {
            return@synchronized false
        }
        if (!deleteNormalizationJournal(dir)) {
            return@synchronized false
        }
        recordNormalizationDiagnostic("RENAME", "COMPLETED", severity = DiagnosticSeverity.INFO, count = renamed.size)
        true
    }

    /**
     * 以不覆盖调用前已存在目标的方式重命名 PFS 文件。
     *
     * 使用不带 `REPLACE_EXISTING` 的 `Files.move`，应用内归一化由 [normalizeLock] 串行；但
     * Unix/Android 上 `Files.move` 并非原子 `renameat2(RENAME_NOREPLACE)`，存在检查与重命名间仍有
     * TOCTOU 窗口。补丁假定游戏目录内没有外部进程并发写入冲突的 `root.pfs` / `root.pfs.NNN`，
     * 不承诺在此类并发写入下绝对不覆盖目标。
     */
    internal fun movePfsNoReplace(source: File, target: File, beforeMove: () -> Unit = {}): Boolean =
        try {
            beforeMove()
            Files.move(source.toPath(), target.toPath())
            true
        } catch (_: Exception) {
            false
        }

    private fun cleanupStaleJournalTemps(dir: File) {
        val cutoff = System.currentTimeMillis() - STALE_JOURNAL_TEMP_AGE_MS
        val pending = ArrayDeque<Pair<File, Int>>()
        pending.add(dir to 0)
        while (pending.isNotEmpty()) {
            val (directory, depth) = pending.removeFirst()
            val files = runCatching { directory.listFiles() }.getOrNull() ?: continue
            for (file in files) {
                val path = file.toPath()
                if (Files.isSymbolicLink(path)) continue
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    if (depth < 8) pending.add(file to depth + 1)
                    continue
                }
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue
                val lower = file.name.lowercase(Locale.ROOT)
                val staleTemp = lower.endsWith(".tmp") && (
                    lower.startsWith(NORMALIZE_JOURNAL_TEMP_PREFIX) ||
                        lower.startsWith(".tyranor-extract-") ||
                        lower.startsWith(".tyranor-write-")
                    )
                if (staleTemp && file.lastModified() < cutoff) {
                    runCatching { Files.deleteIfExists(path) }
                }
            }
        }
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray): Boolean {
        val parent = target.parentFile ?: return false
        val temp = try {
            Files.createTempFile(parent.toPath(), ".tyranor-write-", ".tmp")
        } catch (error: Exception) {
            recordNormalizationDiagnostic("WRITE", "TEMP_CREATE_FAILED", severity = DiagnosticSeverity.ERROR, error = error)
            return false
        }
        var published = false
        return try {
            FileOutputStream(temp.toFile()).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            moveReplacing(temp, target.toPath())
            published = true
            true
        } catch (error: Exception) {
            recordNormalizationDiagnostic("WRITE", "ATOMIC_WRITE_FAILED", severity = DiagnosticSeverity.ERROR, error = error)
            false
        } finally {
            if (!published) runCatching { Files.deleteIfExists(temp) }
        }
    }

    private fun moveReplacing(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun recordNormalizationDiagnostic(
        stage: String,
        reason: String,
        severity: DiagnosticSeverity = DiagnosticSeverity.WARN,
        count: Int? = null,
        error: Throwable? = null,
    ) {
        runCatching {
            val details = if (error != null) {
                runCatching { DiagnosticDetails.fromException(error) }.getOrElse { DiagnosticDetails() }
            } else {
                DiagnosticDetails(count = count)
            }
            Diagnostics.record(
                code = DiagnosticCode(
                    "APP_ARTEMIS_NORMALIZE_${stage}_$reason",
                    DiagnosticSource.APP,
                    "ARTEMIS_NORMALIZE",
                    stage,
                    severity,
                ),
                details = details,
            )
        }
    }

    private fun unpackPfs(
        gameDir: File,
        pfs: File,
        shouldExtractEntry: (String) -> Boolean = ::shouldExtract,
        rewriteWindowsEnv: Boolean = false,
    ): Long {
        var written = 0L
        var entries = 0
        RandomAccessFile(pfs, "r").use { raf ->
            if (raf.read() != 0x70 || raf.read() != 0x66) {
                return written
            }
            // 第 3 字节是版本字符（'8' 等）：原版以版本号 >= 8 判定数据是否 XOR 加密
            val versionChar = raf.read()
            val version = if (versionChar in '0'.code..'9'.code) versionChar - '0'.code else 8
            val encryptedData = version >= 8
            val tableLen = readM(raf)
            if (tableLen <= 0 || tableLen > MAX_ENTRY_BYTES) {
                logWarn("invalid pfs table length $tableLen")
                return written
            }
            val tableStart = raf.filePointer
            val table = ByteArray(tableLen)
            raf.readFully(table)
            val key = MessageDigest.getInstance("SHA-1").digest(table)
            raf.seek(tableStart)
            val entryCount = readM(raf)
            if (entryCount < 0 || entryCount > MAX_ENTRY_COUNT) {
                logWarn("invalid pfs entry count $entryCount")
                return written
            }
            val fileLength = raf.length()
            for (i in 0 until entryCount) {
                val nameLen = readM(raf)
                if (nameLen < 0 || nameLen > MAX_NAME_BYTES) {
                    logWarn("invalid pfs entry name length $nameLen")
                    return written
                }
                val nameBytes = ByteArray(nameLen)
                raf.readFully(nameBytes)
                val rawName = String(nameBytes, UTF_8)
                readM(raf)
                val offset = readM(raf).toLong()
                val dataLen = readM(raf).toLong()
                val relPath = rawName.replace('\\', '/')
                if (!shouldExtractEntry(relPath)) continue
                if (offset < 0 || dataLen < 0 || offset + dataLen > fileLength || dataLen > MAX_ENTRY_DATA_BYTES) {
                    logWarn("invalid pfs entry bounds name=$rawName offset=$offset len=$dataLen")
                    continue
                }
                val target = safeTarget(gameDir, relPath) ?: continue
                val writtenBytes = writeEntryStream(raf, offset, dataLen, key, encryptedData, target) ?: continue
                written += writtenBytes
                entries++
                postProcessEntry(target, relPath, rewriteWindowsEnv)
            }
        }
        logInfo("unpacked ${pfs.name}: entries=$entries bytes=$written")
        return written
    }

    private fun shouldExtract(relPath: String): Boolean {
        val lower = relPath.lowercase(Locale.ROOT)
        if (lower == "system.ini") return true
        if (isArtemisStartupSystemFile(lower)) return true
        if (!lower.contains("movie")) return false
        return lower.endsWith(".dat") || lower.endsWith(".mp4") || lower.endsWith(".ogv") ||
            lower.endsWith(".wmv") || lower.endsWith(".mpg") || lower.endsWith(".webm")
    }

    private fun isArtemisStartupSystemFile(lowerRelPath: String): Boolean {
        if (!lowerRelPath.startsWith("system/")) return false
        if (lowerRelPath.contains("/../")) return false
        return lowerRelPath.endsWith(".iet") ||
            lowerRelPath.endsWith(".lua") ||
            lowerRelPath.endsWith(".asb") ||
            lowerRelPath.endsWith(".tbl") ||
            lowerRelPath.endsWith(".glsl") ||
            lowerRelPath.endsWith(".ini") ||
            lowerRelPath.endsWith(".json") ||
            lowerRelPath.endsWith(".txt")
    }

    /**
     * 流式解出条目到目标文件：按 [COPY_BUFFER_BYTES] 分块读 + XOR（index 为条目内绝对偏移），
     * 避免大视频（数百 MB）一次性分配内存导致 OOM。返回写出字节数；失败返回 null。
     */
    private fun writeEntryStream(
        raf: RandomAccessFile,
        offset: Long,
        dataLen: Long,
        key: ByteArray,
        encrypted: Boolean,
        target: File,
    ): Long? {
        val parent = target.parentFile ?: return null
        if (!parent.exists() && !parent.mkdirs()) {
            logWarn("cannot create directory ${parent.name}")
            return null
        }
        val temp = try {
            Files.createTempFile(parent.toPath(), ".tyranor-extract-", ".tmp")
        } catch (error: Exception) {
            recordNormalizationDiagnostic("EXTRACT", "TEMP_CREATE_FAILED", severity = DiagnosticSeverity.ERROR, error = error)
            return null
        }
        val saved = raf.filePointer
        var published = false
        return try {
            raf.seek(offset)
            var remaining = dataLen
            var index = 0L
            FileOutputStream(temp.toFile()).use { out ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (remaining > 0) {
                    val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                    val read = raf.read(buffer, 0, toRead)
                    if (read <= 0) {
                        logWarn("unexpected EOF while extracting ${target.name}")
                        return null
                    }
                    if (encrypted) {
                        for (i in 0 until read) {
                            buffer[i] = (buffer[i].toInt() xor key[((index + i) % key.size).toInt()].toInt()).toByte()
                        }
                    }
                    out.write(buffer, 0, read)
                    index += read
                    remaining -= read
                }
                out.flush()
                out.fd.sync()
            }
            moveReplacing(temp, target.toPath())
            published = true
            dataLen
        } catch (error: Exception) {
            logWarn("write entry failed ${target.name}", error)
            null
        } finally {
            if (!published) runCatching { Files.deleteIfExists(temp) }
            raf.seek(saved)
        }
    }

    private fun safeTarget(gameDir: File, relPath: String): File? {
        if (relPath.isBlank()) return null
        val root = runCatching { gameDir.canonicalFile }.getOrElse { gameDir.absoluteFile }
        val target = File(root, relPath)
        val canonical = runCatching { target.canonicalFile }.getOrElse { return null }
        if (canonical != root && !canonical.path.startsWith(root.path + File.separator)) {
            logWarn("blocked path traversal entry=$relPath")
            return null
        }
        return canonical
    }

    private fun postProcessEntry(target: File, relPath: String, rewriteWindowsEnv: Boolean) {
        val lower = relPath.lowercase(Locale.ROOT)
        val baseName = lower.substringAfterLast('/')
        when {
            lower == "system.ini" -> patchSystemIni(target)
            baseName.startsWith("list_windows") -> renameListWindows(target)
            rewriteWindowsEnv && (baseName == "system.lua" || baseName == "init.lua") ->
                forceGameOsWindows(target)
        }
    }

    /**
     * 基础补丁的 system.ini 处理：对齐原版 `F.J` —— **整体重写**为最小 `[ANDROID]` 段
     * （丢弃原文件其余段与注释），WIDTH/HEIGHT 继承 `[WINDOWS]`（缺省 1280x720），
     * 原文件出现过 CHARSET 才输出 `CHARSET = UTF-8`。
     * 引擎设置中的分辨率/裁切等覆盖由启动链的 [applyAndroidSettings] 再次注入。
     */
    private fun patchSystemIni(file: File) {
        try {
            val bytes = file.readBytes()
            val charset = detectSystemIniCharset(bytes)
            val text = decodeSystemIni(bytes, charset)
            val rewritten = buildAndroidOnlySystemIni(text)
            if (!writeBytesAtomically(file, rewritten.toByteArray(Charsets.UTF_8))) return
            logInfo("patched system.ini (Android-only) ${file.name}")
        } catch (error: Exception) {
            logWarn("patch system.ini failed ${file.name}", error)
        }
    }

    private fun buildAndroidOnlySystemIni(text: String): String {
        var hasCharset = false
        var inWindowsSection = false
        var widthLine = "WIDTH = 1280"
        var heightLine = "HEIGHT = 720"
        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                inWindowsSection = line.substring(1, line.length - 1).trim().equals("WINDOWS", ignoreCase = true)
                continue
            }
            if (line.contains("CHARSET", ignoreCase = true)) hasCharset = true
            if (inWindowsSection) {
                if (line.startsWith("WIDTH", ignoreCase = true)) widthLine = line
                if (line.startsWith("HEIGHT", ignoreCase = true)) heightLine = line
            }
        }
        return buildString {
            append("[ANDROID]\n")
            append(widthLine).append('\n')
            append(heightLine).append('\n')
            append("SIDECUT = 0\n")
            append("BOOT = system/first.iet\n")
            append("FONT_CACHE_SIZE = 8388608")
            if (hasCharset) append("\nCHARSET = UTF-8")
        }
    }

    /**
     * 对齐原版：`list_windows*` → `list_android*`，目标已存在时**覆盖**（原版为 rename 覆盖语义）；
     * 重命名后的 `list_android.tbl` 再翻转 tablet 开关。
     */
    private fun renameListWindows(file: File) {
        try {
            val target = File(file.parentFile, file.name.replace("list_windows", "list_android"))
            if (target.exists()) target.delete()
            if (file.exists() && file.renameTo(target)) {
                logInfo("renamed ${file.name} -> ${target.name} (overwrite)")
                if (target.name.equals("list_android.tbl", ignoreCase = true)) {
                    flipListAndroidTblConfig(target)
                }
            }
        } catch (error: Exception) {
            logWarn("rename list_windows failed ${file.path}", error)
        }
    }

    private fun flipListAndroidTblConfig(file: File) {
        try {
            val out = buildString {
                file.readLines(UTF_8).forEach { raw ->
                    val key = raw.trim().lowercase(Locale.ROOT)
                    when {
                        key.contains("config_tablet=0") -> append("config_tablet=1,\n")
                        key.contains("config_tabletui=0") -> append("config_tabletui=1,\n")
                        else -> {
                            append(raw)
                            append("\n")
                        }
                    }
                }
            }
            writeBytesAtomically(file, out.toByteArray(UTF_8))
        } catch (error: Exception) {
            logWarn("flip list_android.tbl config failed ${file.name}", error)
        }
    }

    private fun ensureSystemIni(dir: File) {
        val file = File(dir, "system.ini")
        if (file.exists()) return
        try {
            val text = buildString {
                appendLine("[SYSTEM]")
                appendLine("WIDTH = 1280")
                appendLine("HEIGHT = 720")
                appendLine("CHARSET = UTF-8")
                appendLine()
                appendLine("[ANDROID]")
                appendLine("SIDECUT = 0")
                appendLine("BOOT = system/first.iet")
                appendLine("FONT_CACHE_SIZE = 8388608")
            }
            if (writeBytesAtomically(file, text.toByteArray(UTF_8))) {
                logInfo("generated fallback system.ini at ${file.name}")
            }
        } catch (error: Exception) {
            logWarn("generate system.ini failed ${file.name}", error)
        }
    }

    private fun ensureBootFileAvailable(dir: File) {
        val systemIni = File(dir, "system.ini")
        val bootPath = readBootPath(systemIni) ?: DEFAULT_ANDROID_BOOT
        val bootFile = safeTarget(dir, bootPath)
        if (bootFile?.isFile == true) return
        logWarn("Artemis BOOT script still missing after base patch: $bootPath")
    }

    private fun hasMissingStartupFile(dir: File, systemIni: File): Boolean {
        val bootPath = readBootPath(systemIni) ?: DEFAULT_ANDROID_BOOT
        val bootFile = safeTarget(dir, bootPath)
        if (bootFile?.isFile != true) return true

        // Android Artemis 启动脚本通常立刻 include system/init.lua，随后 init.lua 再挂载
        // system/adv、system/ui、system/table 等基础系统脚本/表。若这些仍留在 PFS 内，
        // 部分 native revision 首屏会只完成窗口初始化但无法进入标题画面。
        if (!File(dir, "system/init.lua").isFile) return true
        if (!File(dir, "system/table/list_android.tbl").isFile &&
            !File(dir, "system/table/list_android_ja.tbl").isFile
        ) return true
        return false
    }

    private fun readBootPath(systemIni: File): String? {
        if (!systemIni.isFile) return null
        val bytes = runCatching { systemIni.readBytes() }.getOrNull() ?: return null
        val text = decodeSystemIni(bytes, detectSystemIniCharset(bytes))
        var section = ""
        var androidBoot: String? = null
        var firstBoot: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore(';').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length - 1).trim().uppercase(Locale.ROOT)
                continue
            }
            val equals = line.indexOf('=')
            if (equals <= 0) continue
            val key = line.substring(0, equals).trim().uppercase(Locale.ROOT)
            if (key != "BOOT") continue
            val value = line.substring(equals + 1)
                .trim()
                .trim('"')
                .replace('\\', '/')
                .takeIf { it.isNotBlank() }
                ?: continue
            if (firstBoot == null) firstBoot = value
            if (section == "ANDROID") androidBoot = value
        }
        return androidBoot ?: firstBoot
    }

    private fun ensureAndroidCompatibilityDefaults(text: String): String {
        val lines = text.split('\n').toMutableList()
        var androidBounds = findSectionBounds(lines, "ANDROID")
        if (androidBounds == null) {
            if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines += ""
            lines += "[ANDROID]"
            androidBounds = findSectionBounds(lines, "ANDROID") ?: return text
        }

        val androidRange = androidBounds.contentStart until androidBounds.contentEndExclusive
        val updates = linkedMapOf<String, String>()
        val inheritedResolution = readResolutionFromSections(
            lines,
            listOf("ANDROID", "SYSTEM", "WINDOWS", "IOS", "WASM"),
        ) ?: (1280 to 720)
        if (readSectionValue(lines, androidRange, "WIDTH").isNullOrBlank()) {
            updates["WIDTH"] = inheritedResolution.first.toString()
        }
        if (readSectionValue(lines, androidRange, "HEIGHT").isNullOrBlank()) {
            updates["HEIGHT"] = inheritedResolution.second.toString()
        }
        if (readSectionValue(lines, androidRange, "SIDECUT").isNullOrBlank()) {
            updates["SIDECUT"] = "0"
        }
        if (readSectionValue(lines, androidRange, "BOOT").isNullOrBlank()) {
            updates["BOOT"] = readFirstValueFromSections(
                lines,
                listOf("ANDROID", "SYSTEM", "WINDOWS", "IOS", "WASM"),
                "BOOT",
            ) ?: DEFAULT_ANDROID_BOOT
        }
        // 官方 V1 读取脚本时可能忽略 SYSTEM 段的字符集。只继承显式声明，不从 ini 编码推断。
        if (readSectionValue(lines, androidRange, "CHARSET") == null) {
            readFirstValueFromSections(lines, listOf("SYSTEM"), "CHARSET")?.let {
                updates["CHARSET"] = it
            }
        }
        if (readSectionValue(lines, androidRange, "FONT_CACHE_SIZE").isNullOrBlank()) {
            updates["FONT_CACHE_SIZE"] = "8388608"
        }
        if (updates.isEmpty()) return text

        val insertion = updates.map { (key, value) -> "$key = $value" }
        lines.addAll(androidBounds.contentEndExclusive, insertion)
        return lines.joinToString("\n")
    }

    private fun patchAndroidSection(text: String, settings: AndroidSettings): String {
        val updates = linkedMapOf<String, String>()
        parseResolution(settings.resolution)?.let { (width, height) ->
            updates["WIDTH"] = width.toString()
            updates["HEIGHT"] = height.toString()
        }
        if (settings.sideCut.isNotBlank()) updates["SIDECUT"] = settings.sideCut
        if (settings.surfaceCacheSize.isNotBlank()) updates["SURFACE_CACHE_SIZE"] = settings.surfaceCacheSize
        if (settings.fontCacheSize.isNotBlank()) updates["FONT_CACHE_SIZE"] = settings.fontCacheSize
        if (settings.powerSaving.isNotBlank()) updates["POWER_SAVING"] = settings.powerSaving
        if (updates.isEmpty()) return text

        val lines = removeLegacyManagedAndroidLines(removeManagedAndroidBlock(text.split('\n'))).toMutableList()
        var androidStart = -1
        var androidEnd = lines.size
        for (i in lines.indices) {
            val section = lines[i].substringBefore(';').trim()
            if (!section.startsWith("[") || !section.endsWith("]")) continue
            val name = section.substring(1, section.length - 1).trim().uppercase(Locale.ROOT)
            if (name == "ANDROID") {
                androidStart = i
                androidEnd = lines.size
            } else if (androidStart >= 0) {
                androidEnd = i
                break
            }
        }
        if (androidStart < 0) {
            if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines += ""
            lines += "[ANDROID]"
            androidStart = lines.lastIndex
            androidEnd = lines.size
        }

        val block = buildList {
            add(MANAGED_BLOCK_BEGIN)
            updates.forEach { (key, value) -> add("$key = $value") }
            add(MANAGED_BLOCK_END)
        }
        lines.addAll(androidEnd, block)
        return lines.joinToString("\n")
    }

    private fun restoreAndroidSectionDefaults(text: String): String {
        val originalLines = text.split('\n')
        val withoutBlock = removeManagedAndroidBlock(originalLines)
        return ensureAndroidCompatibilityDefaults(
            removeLegacyManagedAndroidLines(withoutBlock).joinToString("\n"),
        )
    }

    private fun removeManagedAndroidBlock(lines: List<String>): List<String> {
        val out = mutableListOf<String>()
        var inBlock = false
        for (line in lines) {
            when (line.trim()) {
                MANAGED_BLOCK_BEGIN -> inBlock = true
                MANAGED_BLOCK_END -> inBlock = false
                else -> if (!inBlock) out += line
            }
        }
        return out
    }

    private fun removeLegacyManagedAndroidLines(lines: List<String>): List<String> {
        val androidRange = findAndroidSectionRange(lines) ?: return lines
        val width = readSectionValue(lines, androidRange, "WIDTH")?.toIntOrNull()
        val height = readSectionValue(lines, androidRange, "HEIGHT")?.toIntOrNull()
        val legacyResolution = width != null && height != null && (width to height) in MANAGED_RESOLUTIONS
        return lines.filterIndexed { index, line ->
            if (index !in androidRange) return@filterIndexed true
            val parsed = parseIniAssignment(line) ?: return@filterIndexed true
            val (key, value) = parsed
            if (key !in MANAGED_ANDROID_KEYS) return@filterIndexed true
            !isLegacyManagedValue(key, value, legacyResolution)
        }
    }

    private fun findAndroidSectionRange(lines: List<String>): IntRange? {
        val bounds = findSectionBounds(lines, "ANDROID") ?: return null
        return bounds.contentStart until bounds.contentEndExclusive
    }

    private data class SectionBounds(
        val headerIndex: Int,
        val contentStart: Int,
        val contentEndExclusive: Int,
    )

    private fun findSectionBounds(lines: List<String>, sectionName: String): SectionBounds? {
        var headerIndex = -1
        var contentStart = -1
        var contentEndExclusive = lines.size
        val wanted = sectionName.uppercase(Locale.ROOT)
        for (i in lines.indices) {
            val section = lines[i].substringBefore(';').trim()
            if (!section.startsWith("[") || !section.endsWith("]")) continue
            val name = section.substring(1, section.length - 1).trim().uppercase(Locale.ROOT)
            if (name == wanted) {
                headerIndex = i
                contentStart = i + 1
                contentEndExclusive = lines.size
            } else if (headerIndex >= 0) {
                contentEndExclusive = i
                break
            }
        }
        return if (headerIndex >= 0) {
            SectionBounds(headerIndex, contentStart, contentEndExclusive)
        } else {
            null
        }
    }

    private fun readSectionValue(lines: List<String>, range: IntRange, key: String): String? {
        for (i in range) {
            val parsed = parseIniAssignment(lines[i]) ?: continue
            if (parsed.first == key) return parsed.second
        }
        return null
    }

    private fun readFirstValueFromSections(lines: List<String>, sections: List<String>, key: String): String? {
        for (section in sections) {
            val bounds = findSectionBounds(lines, section) ?: continue
            val value = readSectionValue(lines, bounds.contentStart until bounds.contentEndExclusive, key)
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun readResolutionFromSections(lines: List<String>, sections: List<String>): Pair<Int, Int>? {
        for (section in sections) {
            val bounds = findSectionBounds(lines, section) ?: continue
            val range = bounds.contentStart until bounds.contentEndExclusive
            val width = readSectionValue(lines, range, "WIDTH")?.toIntOrNull()
            val height = readSectionValue(lines, range, "HEIGHT")?.toIntOrNull()
            if (width != null && height != null) return width to height
        }
        return null
    }

    private fun parseIniAssignment(line: String): Pair<String, String>? {
        val withoutComment = line.substringBefore(';')
        val equals = withoutComment.indexOf('=')
        if (equals <= 0) return null
        val key = withoutComment.substring(0, equals).trim().uppercase(Locale.ROOT)
        val value = withoutComment.substring(equals + 1).trim().trim('"')
        return key to value
    }

    private fun isLegacyManagedValue(key: String, value: String, legacyResolution: Boolean): Boolean =
        when (key) {
            "WIDTH", "HEIGHT" -> legacyResolution
            "SIDECUT", "POWER_SAVING" -> value == "0" || value == "1"
            "SURFACE_CACHE_SIZE" -> value in MANAGED_SURFACE_CACHE_VALUES
            "FONT_CACHE_SIZE" -> value in MANAGED_FONT_CACHE_VALUES
            else -> false
        }

    private fun parseResolution(value: String): Pair<Int, Int>? {
        val parts = value.lowercase(Locale.ROOT).split('x')
        if (parts.size != 2) return null
        val width = parts[0].trim().toIntOrNull() ?: return null
        val height = parts[1].trim().toIntOrNull() ?: return null
        if (width !in 320..4096 || height !in 240..2160) return null
        return width to height
    }

    private fun detectSystemIniCharset(bytes: ByteArray): Charset {
        if (hasUtf8Bom(bytes)) {
            return UTF_8
        }
        val utf8 = runCatching {
            UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()
        if (utf8 != null) return UTF_8
        return runCatching { Charset.forName("Shift_JIS") }.getOrDefault(UTF_8)
    }

    private fun hasUtf8Bom(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()

    private fun decodeSystemIni(bytes: ByteArray, charset: Charset): String =
        String(bytes, charset).removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

    private fun readM(raf: RandomAccessFile): Int {
        val b0 = raf.read()
        val b1 = raf.read()
        val b2 = raf.read()
        val b3 = raf.read()
        if (b0 < 0 || b1 < 0 || b2 < 0 || b3 < 0) throw EOFException("pfs truncated")
        return ((b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0) and 0x7fffffff
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    private fun logWarn(message: String, error: Throwable? = null) {
        runCatching { if (error == null) Log.w(TAG, message) else Log.w(TAG, message, error) }
    }

    private const val DEFAULT_ANDROID_BOOT = "system/first.iet"
}
