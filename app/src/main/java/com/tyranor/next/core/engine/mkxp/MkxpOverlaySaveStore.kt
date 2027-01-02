package com.tyranor.next.core.engine.mkxp

import com.tyranor.next.core.game.save.GameSaveException
import com.tyranor.next.core.game.save.SaveErrorCode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Unified save management for the built-in mkxp-z write overlay.
 *
 * The native overlay owns two directories under the per-game root:
 *   - `upper/`   files and directories created or modified by the game (user data)
 *   - `meta/`    format marker, `state` (whiteouts / opaque dirs), journal and staging
 *
 * The lower layer is the read-only game directory. It contains the game's own
 * assets and possibly pre-existing saves. This store never writes into it and
 * never treats the whole game directory as saves: lower-layer save candidates
 * are restricted to RGSS save names (and only outside known asset folders).
 * Upper-layer files are game-written persistent data; only clearly non-save
 * artifacts (engine config, screenshots, caches, media, transient files) are
 * left out of save management and preserved untouched during import/delete.
 *
 * Save management preserves the native deletion semantics:
 *   - deleting a save that exists in the lower layer records a whiteout, so it
 *     cannot resurrect from the game directory;
 *   - an opaque upper directory keeps hiding lower children after its files are
 *     removed;
 *   - export archives carry the overlay state in `.tyranor-mkxp-overlay.json`
 *     (never the native `meta/` files themselves);
 *   - import merges deletion state monotonically: previously deleted lower saves
 *     stay hidden unless the imported content recreates that exact path.
 *
 * All mutations happen through a same-volume staging directory plus an upper /
 * state backup transaction so cancellation or failure restores the previous
 * upper layer and state. The native `meta/format`, `meta/state`, `meta/tx`,
 * `meta/tmp` layout is created atomically when missing, matching the native
 * overlay's first initialization contract. Overlays created by the old folder
 * import helper (non-empty `upper/` without `meta/`) are repaired before launch.
 */
object MkxpOverlaySaveStore {
    const val OVERLAY_DIR = "mkxp_overlay"
    const val UPPER_DIR = "upper"
    const val META_DIR = "meta"
    const val STATE_FILE = "state"
    const val FORMAT_FILE = "format"
    const val FORMAT_HEADER = "TYRANOR-OVERLAY 1"
    const val STATE_HEADER = "TYRANOR-OVERLAY-STATE 1"
    const val ARCHIVE_MARKER = ".tyranor-mkxp-overlay.json"
    const val ARCHIVE_SCHEMA = 1
    private const val WORK_DIR = ".mkxp_save_work"
    private const val MAX_FILES = 20_000
    private const val MAX_TOTAL_BYTES = 1024L * 1024L * 1024L
    private const val MAX_ENTRY_BYTES = 512L * 1024L * 1024L
    private const val MAX_MARKER_BYTES = 4L * 1024L * 1024L
    private const val BUFFER_SIZE = 16 * 1024
    private const val MAX_PATH_LENGTH = 3072
    private const val MAX_COMPONENT_LENGTH = 255
    private const val MAX_LOWER_ENTRIES = 50_000

    private val SAVE_PREFIX = Regex("""^save.*\.(rxdata|rxdata2|rvdata|rvdata2|dat|sav|bin)$""")
    private val SYSTEM_SAVE = Regex("""^system\.(rxdata|rvdata|rvdata2)$""")
    private val GLOBAL_SAVE = Regex("""^(global|config|configs)\.(rxdata|rvdata|rvdata2)$""")
    private val DATA_SAVE = Regex("""^save.*\.(rxdata|rxdata2|rvdata|rvdata2)$""")

    /** Asset directories never scanned in the lower layer for save candidates. */
    private val PRUNED_LOWER_TOP_DIRS = setOf(
        "graphics", "audio", "fonts", "font", "movies", "movie", "video",
        "sound", "bgm", "se", "me", "bgs", "pictures", "pic", "characters",
        "tilesets", "battlebacks", "animations", "autotiles", "windowskins",
        "faces", "parallaxes",
    )

    /** Upper-layer directories that never hold saves. */
    private val NON_SAVE_UPPER_DIRS = setOf(
        "screenshots", "screenshot", "cache", ".cache", "tmp", "temp", "logs", "log",
        "crash", "diagnostics", "movies", "video", "thumbnails",
    )

    private val SAVE_DIR_NAMES = setOf("save", "saves", "savedata", "save_data", "saveslot", "save_slots")
    private val NON_SAVE_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "bmp", "gif", "webp", "tga", "ico",
        "ogg", "wav", "mp3", "mid", "midi", "wma", "m4a", "flac", "opus",
        "mp4", "webm", "avi", "mkv",
        "ttf", "otf", "ttc", "woff", "woff2",
        "log", "txt", "ini", "cfg", "conf", "json", "xml", "dll", "exe", "dmp", "cache",
    )
    private val UPPER_SAVE_EXTENSIONS = setOf(
        "rxdata", "rxdata2", "rvdata", "rvdata2", "dat", "sav", "bin", "save",
    )

    private val overlayLocks = ConcurrentHashMap<String, Any>()

    data class OverlayState(
        val whiteouts: Set<String> = emptySet(),
        val opaque: Set<String> = emptySet(),
    )

    data class Target(val overlayRoot: File, val lowerRoot: File)

    /** One visible managed save. [file] is the backing upper or lower file. */
    data class SaveEntry(
        val relativePath: String,
        val file: File,
        val fromUpper: Boolean,
    )

    data class ImportPreview(
        val files: Int,
        val conflicts: Int,
        val whiteouts: Int,
        val opaque: Int,
    ) {
        val hasConflicts: Boolean get() = conflicts > 0
    }

    fun overlayRootForGame(filesDir: File, uri: String?, gameDirPath: String): File =
        MkxpLaunchPreparation.overlayRootFor(filesDir, MkxpLaunchPreparation.overlayGameKey(uri, gameDirPath))

    fun upperRoot(overlayRoot: File): File = File(overlayRoot, UPPER_DIR)

    fun metaDir(overlayRoot: File): File = File(overlayRoot, META_DIR)

    private fun stateFile(overlayRoot: File): File = File(metaDir(overlayRoot), STATE_FILE)

    private fun formatFile(overlayRoot: File): File = File(metaDir(overlayRoot), FORMAT_FILE)

    private fun journalFile(overlayRoot: File): File = File(metaDir(overlayRoot), "journal")

    private fun journalTmpFile(overlayRoot: File): File = File(metaDir(overlayRoot), "journal.tmp")

    private fun workDir(overlayRoot: File): File =
        File(File(overlayRoot.parentFile, WORK_DIR), overlayRoot.name)

    private fun <T> withOverlayLock(overlayRoot: File, block: () -> T): T {
        val key = runCatching { overlayRoot.canonicalPath }.getOrDefault(overlayRoot.absolutePath)
        val lock = overlayLocks.computeIfAbsent(key) { Any() }
        synchronized(lock) {
            return block()
        }
    }

    // ---- health and layout ---------------------------------------------------

    /**
     * True when the overlay is either absent/repairable (fresh or legacy upper-only)
     * or in a state the native overlay accepts and this store can safely read and
     * update. Pending native journals, bad format markers, unreadable state and
     * missing opaque directories are reported unavailable instead of overwritten.
     */
    fun isHealthy(overlayRoot: File): Boolean {
        if (Files.isSymbolicLink(overlayRoot.toPath())) return false
        if (!overlayRoot.exists()) return true
        if (!overlayRoot.isDirectory) return false
        val upper = upperRoot(overlayRoot)
        val meta = metaDir(overlayRoot)
        if (Files.isSymbolicLink(upper.toPath()) || Files.isSymbolicLink(meta.toPath())) return false
        if (upper.exists() && !upper.isDirectory) return false
        if (meta.exists() && !meta.isDirectory) return false
        if (Files.exists(journalFile(overlayRoot).toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.exists(journalTmpFile(overlayRoot).toPath(), LinkOption.NOFOLLOW_LINKS)
        ) return false
        for (name in listOf("tx", "tmp")) {
            val dir = File(meta, name)
            if (Files.isSymbolicLink(dir.toPath())) return false
        }
        val format = formatFile(overlayRoot)
        val state = stateFile(overlayRoot)
        if (Files.isSymbolicLink(format.toPath()) || Files.isSymbolicLink(state.toPath())) return false
        if (format.isFile) {
            val header = try {
                format.readText(Charsets.UTF_8).trimEnd('\n', '\r')
            } catch (_: IOException) {
                return false
            }
            if (header != FORMAT_HEADER) return false
            if (!state.isFile) return false
            val parsed = try {
                parseState(state.readText(Charsets.UTF_8))
            } catch (_: Exception) {
                return false
            }
            return validateStateForUpper(upper, parsed)
        }
        // No format marker. Native initialization accepts only an empty meta tree;
        // an empty/missing state plus empty tx/tmp is a fresh (or legacy upper-only)
        // overlay that ensureLayout() can initialize without touching upper data.
        if (state.isFile) {
            val parsed = try {
                parseState(state.readText(Charsets.UTF_8))
            } catch (_: Exception) {
                return false
            }
            if (parsed.whiteouts.isNotEmpty() || parsed.opaque.isNotEmpty()) return false
        }
        for (name in listOf("tx", "tmp")) {
            val dir = File(meta, name)
            if (dir.exists() && (!dir.isDirectory || dir.listFiles()?.isNotEmpty() == true)) return false
        }
        return true
    }

    /** Creates the native-compatible layout when absent; never touches existing data. */
    private fun ensureLayout(overlayRoot: File) {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val upper = upperRoot(overlayRoot)
        val meta = metaDir(overlayRoot)
        if (!overlayRoot.isDirectory && !overlayRoot.mkdirs()) {
            throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        }
        if (!upper.isDirectory && !upper.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        if (!meta.isDirectory && !meta.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        for (name in listOf("tx", "tmp")) {
            val dir = File(meta, name)
            if (!dir.isDirectory && !dir.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        }
        val format = formatFile(overlayRoot)
        val state = stateFile(overlayRoot)
        if (!format.isFile) {
            // Legacy upper data may exist without meta (old folder import); preserve it
            // and commit an empty state before the format marker, like native init.
            if (!state.isFile) writeStateAtomic(overlayRoot, OverlayState())
            writeFormatAtomic(overlayRoot)
        }
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
    }

    /**
     * Repairs an overlay created by the old folder importer (non-empty upper/ with
     * no meta/format/state) before the native host opens it. Returns true when a
     * repair was performed. Throws [GameSaveException] when the layout is corrupt.
     */
    fun repairLegacyOverlayIfNeeded(overlayRoot: File): Boolean {
        if (Files.isSymbolicLink(overlayRoot.toPath())) return false
        if (!overlayRoot.isDirectory) return false
        val upper = upperRoot(overlayRoot)
        val meta = metaDir(overlayRoot)
        if (Files.isSymbolicLink(upper.toPath()) || Files.isSymbolicLink(meta.toPath())) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        recoverLegacyImportScratch(overlayRoot) { it.deleteRecursively() }
        if (formatFile(overlayRoot).isFile) return false
        if (!upper.isDirectory || upper.listFiles().orEmpty().isEmpty()) return false
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        ensureLayout(overlayRoot)
        return true
    }

    // ---- state parsing / serialization --------------------------------------

    fun readState(overlayRoot: File): OverlayState {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val file = stateFile(overlayRoot)
        if (!file.isFile) return OverlayState()
        return try {
            parseState(file.readText(Charsets.UTF_8))
        } catch (error: IOException) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = error)
        } catch (error: IllegalArgumentException) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = error)
        }
    }

    fun parseState(text: String): OverlayState {
        val whiteouts = LinkedHashSet<String>()
        val opaque = LinkedHashSet<String>()
        var first = true
        for (line in text.split('\n')) {
            val clean = line.trimEnd('\r')
            if (first) {
                require(clean == STATE_HEADER) { "invalid overlay state header" }
                first = false
                continue
            }
            if (clean.isEmpty()) continue
            require(clean.length >= 3 && clean[1] == ' ') { "invalid overlay state line" }
            val kind = clean[0]
            require(kind == 'W' || kind == 'O') { "invalid overlay state kind" }
            val path = decodePath(clean.substring(2))
            require(isSafeRelative(path)) { "invalid overlay state path" }
            if (kind == 'W') {
                require(whiteouts.add(path)) { "duplicate whiteout" }
            } else {
                require(opaque.add(path)) { "duplicate opaque" }
            }
        }
        require(!first) { "empty overlay state" }
        require(whiteouts.intersect(opaque).isEmpty()) { "whiteout and opaque overlap" }
        return OverlayState(whiteouts, opaque)
    }

    fun serializeState(state: OverlayState): String {
        val out = StringBuilder()
        out.append(STATE_HEADER).append('\n')
        for (path in state.whiteouts.sorted()) {
            out.append("W ").append(encodePath(path)).append('\n')
        }
        for (path in state.opaque.sorted()) {
            out.append("O ").append(encodePath(path)).append('\n')
        }
        return out.toString()
    }

    /** Native overlay percent encoding (operates on UTF-8 bytes, like overlay.cpp). */
    internal fun encodePath(path: String): String {
        val out = StringBuilder(path.length)
        for (byte in path.toByteArray(Charsets.UTF_8)) {
            val value = byte.toInt() and 0xFF
            val ch = value.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '_' || ch == '-' || ch == '/') {
                out.append(ch)
            } else {
                out.append('%')
                out.append("0123456789ABCDEF"[value shr 4 and 0xF])
                out.append("0123456789ABCDEF"[value and 0xF])
            }
        }
        return out.toString()
    }

    internal fun decodePath(encoded: String): String {
        val bytes = ByteArrayOutputStream(encoded.length)
        var index = 0
        while (index < encoded.length) {
            val ch = encoded[index]
            if (ch == '%') {
                require(index + 2 < encoded.length) { "truncated percent escape" }
                val hi = hex(encoded[index + 1])
                val lo = hex(encoded[index + 2])
                bytes.write((hi shl 4) or lo)
                index += 3
            } else {
                val part = ch.toString().toByteArray(Charsets.UTF_8)
                bytes.write(part, 0, part.size)
                index += 1
            }
        }
        val raw = bytes.toByteArray()
        val decoded = String(raw, Charsets.UTF_8)
        require(decoded.toByteArray(Charsets.UTF_8).contentEquals(raw)) { "invalid UTF-8 path" }
        return decoded
    }

    private fun hex(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'A'..'F' -> ch - 'A' + 10
        in 'a'..'f' -> ch - 'a' + 10
        else -> throw IllegalArgumentException("invalid percent escape")
    }

    internal fun isSafeRelative(path: String): Boolean {
        if (path.isEmpty() || path.length > MAX_PATH_LENGTH) return false
        if (path.startsWith('/') || path.contains('\\') || path.contains('\u0000') || path.contains(':')) return false
        if (path.any { it.code < 0x20 }) return false
        val segments = path.split('/')
        return segments.none { it.isEmpty() || it == "." || it == ".." || it.length > MAX_COMPONENT_LENGTH }
    }

    internal fun isTransientName(name: String): Boolean {
        val lower = name.lowercase()
        if (lower == ARCHIVE_MARKER) return true
        if (lower.startsWith(".tyranor") || lower.startsWith(".mkxp_legacy_import")) return true
        if (lower.endsWith(".tmp") || lower.endsWith(".part") || lower.endsWith(".bak")) return true
        if (lower.contains(".tmp-") || lower.contains(".tmp.") || lower.contains(".bak-")) return true
        return false
    }

    internal fun hiddenByWhiteout(state: OverlayState, relativePath: String): Boolean {
        if (state.whiteouts.isEmpty()) return false
        val lower = state.whiteouts.mapTo(HashSet(state.whiteouts.size)) { it.lowercase() }
        var prefix = ""
        for (segment in relativePath.split('/')) {
            prefix = if (prefix.isEmpty()) segment else "$prefix/$segment"
            if (prefix.lowercase() in lower) return true
        }
        return false
    }

    private fun hiddenByWhiteoutEither(state: OverlayState, upperRel: String, lowerRel: String): Boolean =
        (upperRel.isNotEmpty() && hiddenByWhiteout(state, upperRel)) ||
            (lowerRel.isNotEmpty() && hiddenByWhiteout(state, lowerRel))

    private fun hasOpaqueAncestor(state: OverlayState, relativePath: String): Boolean {
        var prefix = ""
        val segments = relativePath.split('/')
        for (index in 0 until segments.size) {
            prefix = if (prefix.isEmpty()) segments[index] else "$prefix/${segments[index]}"
            if (prefix in state.opaque) return true
        }
        return false
    }

    private fun validateStateForUpper(upper: File, state: OverlayState): Boolean {
        if (state.whiteouts.intersect(state.opaque).isNotEmpty()) return false
        val upperPath = runCatching { upper.canonicalFile.toPath() }.getOrNull() ?: return false
        for (dir in state.opaque) {
            if (!isSafeRelative(dir)) return false
            val file = File(upper, dir)
            if (Files.isSymbolicLink(file.toPath()) || !file.isDirectory) return false
            val canonical = runCatching { file.canonicalFile.toPath() }.getOrNull() ?: return false
            if (!canonical.startsWith(upperPath)) return false
        }
        for (path in state.whiteouts) {
            if (!isSafeRelative(path)) return false
            val file = File(upper, path)
            if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return false
            if (Files.isSymbolicLink(file.toPath())) return false
        }
        return true
    }

    // ---- visible save enumeration -------------------------------------------

    /** Visible managed saves (upper files + lower RGSS save candidates, upper wins). */
    fun listVisibleSaves(overlayRoot: File, lowerRoot: File?): List<SaveEntry> =
        withOverlayLock(overlayRoot) {
            if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            val state = readState(overlayRoot)
            val upper = upperRoot(overlayRoot).takeIf { it.isDirectory }
            val lower = lowerRoot?.takeIf { it.isDirectory }
            val result = ArrayList<SaveEntry>()
            walkMerged(upper, lower, "", "", state, lowerBlocked = false, result = result, lowerEntries = intArrayOf(0))
            result.sortBy { it.relativePath }
            result
        }

    fun countVisibleSaves(overlayRoot: File, lowerRoot: File?): Int =
        listVisibleSaves(overlayRoot, lowerRoot).size

    private fun walkMerged(
        upperDir: File?,
        lowerDir: File?,
        upperRel: String,
        lowerRel: String,
        state: OverlayState,
        lowerBlocked: Boolean,
        result: MutableList<SaveEntry>,
        lowerEntries: IntArray,
    ) {
        if (lowerEntries[0] > MAX_LOWER_ENTRIES) return
        val blockedHere = lowerBlocked || (upperRel.isNotEmpty() && upperRel in state.opaque) ||
            (lowerRel.isNotEmpty() && lowerRel in state.opaque)
        val upperChildren = LinkedHashMap<String, File>()
        if (upperDir != null && upperDir.isDirectory) {
            for (child in upperDir.listFiles().orEmpty().sortedBy { it.name }) {
                if (isTransientName(child.name)) continue
                if (Files.isSymbolicLink(child.toPath())) continue
                val rel = joinRelative(upperRel, child.name)
                if (!isSafeRelative(rel)) continue
                if (upperRel.isEmpty() && child.name.lowercase() in NON_SAVE_UPPER_DIRS) continue
                val lowerSame = if (lowerDir != null) joinRelative(lowerRel, child.name) else rel
                if (hiddenByWhiteoutEither(state, rel, lowerSame)) continue
                upperChildren[child.name.lowercase()] = child
            }
        }
        val lowerChildren = LinkedHashMap<String, File>()
        if (lowerDir != null && lowerDir.isDirectory && !blockedHere) {
            for (child in lowerDir.listFiles().orEmpty().sortedBy { it.name }) {
                lowerEntries[0] += 1
                if (lowerEntries[0] > MAX_LOWER_ENTRIES) break
                if (Files.isSymbolicLink(child.toPath())) continue
                val rel = joinRelative(lowerRel, child.name)
                if (!isSafeRelative(rel)) continue
                val upperSame = if (upperDir != null) joinRelative(upperRel, child.name) else rel
                if (hiddenByWhiteoutEither(state, upperSame, rel)) continue
                if (child.isDirectory && lowerRel.isEmpty() && child.name.lowercase() in PRUNED_LOWER_TOP_DIRS) continue
                lowerChildren[child.name.lowercase()] = child
            }
        }
        val keys = (upperChildren.keys + lowerChildren.keys).toSet()
        for (key in keys) {
            val up = upperChildren[key]
            val low = lowerChildren[key]
            val displayRel = if (up != null) joinRelative(upperRel, up.name) else joinRelative(lowerRel, low!!.name)
            val otherRel = if (up != null && low != null) joinRelative(lowerRel, low.name) else displayRel
            if (hiddenByWhiteoutEither(state, displayRel, otherRel)) continue
            val childUpperRel = up?.let { joinRelative(upperRel, it.name) }
            val childLowerRel = low?.let { joinRelative(lowerRel, it.name) }
            if (up != null && up.isDirectory) {
                val lowDir = low?.takeIf { it.isDirectory }
                walkMerged(
                    upperDir = up,
                    lowerDir = lowDir,
                    upperRel = childUpperRel!!,
                    lowerRel = childLowerRel ?: childUpperRel,
                    state = state,
                    lowerBlocked = blockedHere,
                    result = result,
                    lowerEntries = lowerEntries,
                )
            } else if (up != null && up.isFile) {
                if (isManagedUpperSave(childUpperRel!!)) result.add(SaveEntry(childUpperRel, up, fromUpper = true))
            } else if (low != null) {
                if (low.isDirectory) {
                    if (childLowerRel != null) {
                        walkMerged(
                            upperDir = null,
                            lowerDir = low,
                            upperRel = childLowerRel,
                            lowerRel = childLowerRel,
                            state = state,
                            lowerBlocked = blockedHere,
                            result = result,
                            lowerEntries = lowerEntries,
                        )
                    }
                } else if (low.isFile && childLowerRel != null && isLowerSaveCandidate(childLowerRel, low.name)) {
                    result.add(SaveEntry(childLowerRel, low, fromUpper = false))
                }
            }
        }
    }

    private fun joinRelative(prefix: String, name: String): String =
        if (prefix.isEmpty()) name else "$prefix/$name"

    internal fun isManagedUpperSave(relativePath: String): Boolean {
        if (!isSafeRelative(relativePath)) return false
        val segments = relativePath.split('/')
        val name = segments.last()
        val lower = name.lowercase()
        if (isTransientName(name)) return false
        if (lower == "mkxp.json" || lower.startsWith("keybindings.mkxp")) return false
        val top = segments[0].lowercase()
        if (top in NON_SAVE_UPPER_DIRS) return false
        val ext = lower.substringAfterLast('.', "")
        if (ext in NON_SAVE_EXTENSIONS) return false
        if (segments.dropLast(1).any { it.lowercase() in SAVE_DIR_NAMES }) return true
        if (ext in UPPER_SAVE_EXTENSIONS) return true
        if (lower.startsWith("save")) return true
        if (SYSTEM_SAVE.matches(lower) || GLOBAL_SAVE.matches(lower)) return true
        // Other game-written upper files are custom persistent data (custom save
        // names/directories); keep them in unified management unless excluded above.
        return true
    }

    private fun isLowerSaveCandidate(relativePath: String, name: String): Boolean {
        val lower = name.lowercase()
        val top = relativePath.substringBefore('/').lowercase()
        if (top in PRUNED_LOWER_TOP_DIRS || top in NON_SAVE_UPPER_DIRS) return false
        val ext = lower.substringAfterLast('.', "")
        if (ext in NON_SAVE_EXTENSIONS) return false
        if (top == "data") return DATA_SAVE.matches(lower)
        val segments = relativePath.split('/')
        if (segments.dropLast(1).any { it.lowercase() in SAVE_DIR_NAMES }) {
            return !isTransientName(name)
        }
        if (SAVE_PREFIX.matches(lower)) return true
        if (SYSTEM_SAVE.matches(lower) || GLOBAL_SAVE.matches(lower)) return true
        if (ext in setOf("rxdata", "rxdata2", "rvdata", "rvdata2")) return true
        return false
    }

    // ---- fingerprint ---------------------------------------------------------

    /**
     * Save-relevant subset of the overlay deletion state. Whiteouts/opaque entries
     * for unrelated game assets or caches are not part of save backups.
     */
    fun relevantState(state: OverlayState, visible: List<SaveEntry>): OverlayState {
        fun relevant(path: String): Boolean {
            val lower = path.lowercase()
            for (entry in visible) {
                if (!entry.fromUpper) continue
                val rel = entry.relativePath.lowercase()
                if (rel == lower || rel.startsWith("$lower/")) return true
            }
            val segments = path.split('/')
            val name = segments.last().lowercase()
            if (segments.dropLast(1).any { it.lowercase() in SAVE_DIR_NAMES } || segments.first().lowercase() in SAVE_DIR_NAMES) {
                return true
            }
            if (SAVE_PREFIX.matches(name) || SYSTEM_SAVE.matches(name) || GLOBAL_SAVE.matches(name)) return true
            return false
        }
        return OverlayState(
            whiteouts = state.whiteouts.filter(::relevant).toSet(),
            opaque = state.opaque.filter(::relevant).toSet(),
        )
    }

    private fun markerBytes(state: OverlayState): ByteArray {
        fun array(values: Collection<String>): String =
            values.sorted().joinToString(",", "[", "]") { JSONObject.quote(it) }
        val text = "{\"schema\":$ARCHIVE_SCHEMA,\"formatVersion\":1," +
            "\"whiteouts\":${array(state.whiteouts)},\"opaque\":${array(state.opaque)}}"
        return text.toByteArray(Charsets.UTF_8)
    }

    /**
     * Save content fingerprint: relative paths, sizes and SHA-256 of each visible
     * save. Returns null when there are no visible saves. Deletion state is not
     * included, matching directory-based engines where hidden lower saves also do
     * not affect the fingerprint.
     */
    fun fingerprint(overlayRoot: File, lowerRoot: File?, checkCancelled: () -> Unit = {}): String? =
        withOverlayLock(overlayRoot) {
            if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            val state = readState(overlayRoot)
            val entries = listVisibleSaves(overlayRoot, lowerRoot)
            val relevant = relevantState(state, entries)
            if (entries.isEmpty() && relevant.whiteouts.isEmpty() && relevant.opaque.isEmpty()) return@withOverlayLock null
            val records = ArrayList<Triple<String, Long, ByteArray>>()
            var total = 0L
            for (entry in entries) {
                checkCancelled()
                val file = entry.file
                if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
                val fileDigest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkCancelled()
                        val read = input.read(buffer)
                        if (read < 0) break
                        size += read
                        total += read
                        if (total > MAX_TOTAL_BYTES) throw GameSaveException(SaveErrorCode.ZIP_TOO_LARGE)
                        fileDigest.update(buffer, 0, read)
                    }
                }
                records.add(Triple(entry.relativePath, size, fileDigest.digest()))
            }
            val marker = markerBytes(relevant)
            records.add(Triple(ARCHIVE_MARKER, marker.size.toLong(), MessageDigest.getInstance("SHA-256").digest(marker)))
            combineSaveEntries(records)
        }

    /**
     * Reads visible saves and validates that their metadata stayed stable across
     * enumeration and hashing (mirrors [SaveSyncMetadataFingerprint] checks for
     * directory engines). Returns the fingerprint and metadata hash.
     */
    fun snapshot(overlayRoot: File, lowerRoot: File?, checkCancelled: () -> Unit = {}): Pair<String?, String> =
        withOverlayLock(overlayRoot) {
            if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            val state = readState(overlayRoot)
            val entries = listVisibleSaves(overlayRoot, lowerRoot)
            val relevant = relevantState(state, entries)
            val metadataBefore = metadataOf(entries, relevant, checkCancelled)
            val records = ArrayList<Triple<String, Long, ByteArray>>()
            var total = 0L
            for (entry in entries) {
                checkCancelled()
                val file = entry.file
                if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
                val fileDigest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkCancelled()
                        val read = input.read(buffer)
                        if (read < 0) break
                        size += read
                        total += read
                        if (total > MAX_TOTAL_BYTES) throw GameSaveException(SaveErrorCode.ZIP_TOO_LARGE)
                        fileDigest.update(buffer, 0, read)
                    }
                }
                records.add(Triple(entry.relativePath, size, fileDigest.digest()))
            }
            val metadataAfter = metadataOf(entries, relevant, checkCancelled)
            if (metadataBefore != metadataAfter) throw SaveSyncLocalIo()
            if (records.isEmpty() && relevant.whiteouts.isEmpty() && relevant.opaque.isEmpty()) {
                return@withOverlayLock (null to metadataAfter)
            }
            val marker = markerBytes(relevant)
            records.add(Triple(ARCHIVE_MARKER, marker.size.toLong(), MessageDigest.getInstance("SHA-256").digest(marker)))
            combineSaveEntries(records) to metadataAfter
        }

    /** Metadata fingerprint for the current visible saves and save-relevant state. */
    fun metadataFingerprint(overlayRoot: File, lowerRoot: File?, checkCancelled: () -> Unit = {}): String =
        withOverlayLock(overlayRoot) {
            if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            val state = readState(overlayRoot)
            val entries = listVisibleSaves(overlayRoot, lowerRoot)
            metadataOf(entries, relevantState(state, entries), checkCancelled)
        }

    private fun metadataOf(entries: List<SaveEntry>, relevant: OverlayState, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("TYN-save-metadata-v1\u0000".toByteArray(Charsets.UTF_8))
        val rows = ArrayList<Pair<String, Pair<Long, Long>>>()
        for (entry in entries) {
            checkCancelled()
            val file = entry.file
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
            val attrs = try {
                Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: IOException) {
                throw SaveSyncLocalIo()
            }
            if (!attrs.isRegularFile) continue
            rows.add(entry.relativePath to (attrs.size() to attrs.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS)))
        }
        rows.sortBy { it.first }
        for ((path, meta) in rows) {
            val name = path.toByteArray(Charsets.UTF_8)
            digest.update(byteArrayOf((name.size ushr 24).toByte(), (name.size ushr 16).toByte(), (name.size ushr 8).toByte(), name.size.toByte()))
            digest.update(name)
            for (shift in 56 downTo 0 step 8) digest.update(((meta.first ushr shift) and 0xFF).toByte())
            for (shift in 56 downTo 0 step 8) digest.update(((meta.second ushr shift) and 0xFF).toByte())
        }
        val marker = markerBytes(relevant)
        digest.update("marker".toByteArray(Charsets.UTF_8))
        digest.update(marker)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }


    private class SaveSyncLocalIo : IOException("save metadata changed")

    private fun combineSaveEntries(records: List<Triple<String, Long, ByteArray>>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("TYN-save-v1\u0000".toByteArray(Charsets.UTF_8))
        records.sortedBy { it.first }.forEach { (path, size, hash) ->
            val name = path.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(name.size).array())
            digest.update(name)
            digest.update(java.nio.ByteBuffer.allocate(8).putLong(size).array())
            digest.update(hash)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- export --------------------------------------------------------------

    /** Writes visible saves and the overlay state marker into an existing ZIP stream. */
    fun exportToZip(
        overlayRoot: File,
        lowerRoot: File?,
        zip: ZipOutputStream,
        checkCancelled: () -> Unit = {},
    ): Int = withOverlayLock(overlayRoot) {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val state = readState(overlayRoot)
        val entries = listVisibleSaves(overlayRoot, lowerRoot)
        val relevant = relevantState(state, entries)
        if (entries.isEmpty() && relevant.whiteouts.isEmpty() && relevant.opaque.isEmpty()) {
            throw GameSaveException(SaveErrorCode.NO_EXPORTABLE_FILES)
        }
        var written = 0
        for (entry in entries) {
            checkCancelled()
            val file = entry.file
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) continue
            zip.putNextEntry(ZipEntry(entry.relativePath).apply { time = file.lastModified() })
            FileInputStream(file).use { input -> input.copyTo(zip, BUFFER_SIZE) }
            zip.closeEntry()
            written++
        }
        checkCancelled()
        zip.putNextEntry(ZipEntry(ARCHIVE_MARKER).apply { time = 0L })
        zip.write(markerBytes(relevant))
        zip.closeEntry()
        written
    }

    // ---- preview -------------------------------------------------------------

    fun previewImport(
        overlayRoot: File,
        lowerRoot: File?,
        input: InputStream,
    ): ImportPreview = withOverlayLock(overlayRoot) {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val visible = listVisibleSaves(overlayRoot, lowerRoot)
            .mapTo(HashSet()) { it.relativePath.lowercase() }
        var files = 0
        var conflicts = 0
        var marker: OverlayState? = null
        val seen = HashSet<String>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name ?: throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH)
                if (entry.isDirectory) {
                    val dir = name.trimEnd('/')
                    if (dir.isNotEmpty() && !isSafeRelative(dir)) {
                        throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = name)
                    }
                    zip.closeEntry()
                    continue
                }
                if (name == ARCHIVE_MARKER) {
                    if (marker != null) throw GameSaveException(SaveErrorCode.DUPLICATE_ZIP_ENTRY, detail = name)
                    marker = readMarker(zip)
                    zip.closeEntry()
                    continue
                }
                if (!isSafeRelative(name)) throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = name)
                val lowerKey = name.lowercase()
                if (!seen.add(lowerKey)) throw GameSaveException(SaveErrorCode.DUPLICATE_ZIP_ENTRY, detail = name)
                if (seen.size > MAX_FILES) throw GameSaveException(SaveErrorCode.TOO_MANY_ZIP_FILES)
                drainEntry(zip)
                if (isTransientName(name.substringAfterLast('/'))) continue
                files++
                if (lowerKey in visible) conflicts++
                zip.closeEntry()
            }
        }
        val parsed = marker ?: OverlayState()
        if (files == 0 && parsed.whiteouts.isEmpty() && parsed.opaque.isEmpty()) {
            throw GameSaveException(SaveErrorCode.NO_FILES_IN_ZIP)
        }
        ImportPreview(files, conflicts, parsed.whiteouts.size, parsed.opaque.size)
    }

    // ---- import --------------------------------------------------------------

    /**
     * Transactionally replaces the managed saves in the upper layer with an
     * archive's files while merging overlay deletion state. Non-save upper files
     * are preserved. Cancellation or failure restores the previous upper layer
     * and state.
     */
    fun importFromZip(
        overlayRoot: File,
        lowerRoot: File?,
        input: InputStream,
        checkCancelled: () -> Unit = {},
    ): Int = withOverlayLock(overlayRoot) {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        ensureLayout(overlayRoot)
        val work = prepareWorkDir(overlayRoot)
        val staging = File(work, "upper.staging")
        val lower = lowerRoot?.takeIf { it.isDirectory }
        val currentState = readState(overlayRoot)
        val currentVisible = listVisibleSaves(overlayRoot, lower)
        checkCancelled()
        if (!staging.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        try {
            // Start from the current upper layer, then remove only managed saves;
            // non-save upper files (screenshots, caches, config) stay untouched.
            val upper = upperRoot(overlayRoot)
            if (upper.isDirectory && !copyTree(upper, staging, skip = { rel -> isManagedUpperSave(rel) })) {
                throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
            }
            val extracted = extractArchive(input, staging, checkCancelled)
            val importedPaths = collectRelativeFiles(staging).filter { isManagedUpperSave(it) }
            val importedKeys = importedPaths.mapTo(HashSet()) { it.lowercase() }
            val whiteouts = LinkedHashSet(currentState.whiteouts)
            val opaque = LinkedHashSet(currentState.opaque)

            // Previously visible saves that are not in the archive are removed:
            // hide any lower copy so it cannot resurrect.
            for (entry in currentVisible) {
                if (entry.relativePath.lowercase() in importedKeys) continue
                val lowerCanonical = lower?.let { resolveLowerCanonical(it, entry.relativePath) }
                if (lowerCanonical != null && !hasOpaqueAncestor(currentState, lowerCanonical)) {
                    addWhiteout(whiteouts, opaque, lowerCanonical)
                }
            }

            // Preserve existing opaque directories (they keep hiding lower children).
            for (dir in currentState.opaque) {
                if (!isSafeRelative(dir)) continue
                val target = File(staging, dir)
                if (Files.isSymbolicLink(target.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (!target.isDirectory && !target.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
                opaque.add(dir)
                whiteouts.remove(dir)
            }

            // Imported files recreate their paths: clear whiteouts and convert
            // cleared ancestor directory whiteouts to opaque directories.
            for (path in importedPaths) {
                clearWhiteoutsForPath(whiteouts, opaque, staging, path)
            }

            // Apply the archive's own deletion state monotonically.
            for (dir in extracted.opaque) {
                if (!isSafeRelative(dir)) throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = dir)
                val target = File(staging, dir)
                if (Files.isSymbolicLink(target.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (!target.isDirectory && !target.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
                clearWhiteoutsForPath(whiteouts, opaque, staging, "$dir/.keep")
                opaque.add(dir)
                whiteouts.remove(dir)
            }
            for (path in extracted.whiteouts) {
                if (!isSafeRelative(path)) throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = path)
                val target = File(staging, path)
                if (Files.isSymbolicLink(target.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    if (target.isDirectory) {
                        opaque.add(path)
                        whiteouts.remove(path)
                    } else {
                        whiteouts.remove(path)
                    }
                    continue
                }
                var hiddenByImported = false
                var prefix = ""
                for (segment in path.split('/')) {
                    prefix = if (prefix.isEmpty()) segment else "$prefix/$segment"
                    if (File(staging, prefix).exists()) {
                        hiddenByImported = true
                        break
                    }
                }
                if (hiddenByImported) {
                    if (File(staging, path).isDirectory) opaque.add(path)
                    whiteouts.remove(path)
                    continue
                }
                addWhiteout(whiteouts, opaque, path)
            }

            val newState = finalizeState(staging, OverlayState(whiteouts, opaque))
            checkCancelled()
            swapUpperAndState(overlayRoot, staging, newState, checkCancelled)
            importedPaths.size
        } catch (error: Throwable) {
            if (staging.exists()) deleteTree(staging)
            throw error
        }
    }

    /**
     * Transactional legacy folder import into an existing overlay, updating
     * deletion state in the same swap as the upper layer. Preserves unrelated
     * upper files, including non-save data.
     */
    fun importLegacyFolder(
        overlayRoot: File,
        preview: MkxpLegacySavePreview,
        checkCancelled: () -> Unit = {},
        delete: (File) -> Boolean = { it.deleteRecursively() },
    ): MkxpLegacySaveImportResult = withOverlayLock(overlayRoot) {
        if (preview.entries.isEmpty()) {
            return@withOverlayLock MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.EmptySelection)
        }
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        recoverLegacyImportScratch(overlayRoot, delete)
        ensureLayout(overlayRoot)
        val work = prepareWorkDir(overlayRoot)
        val staging = File(work, "upper.staging")
        val currentState = readState(overlayRoot)
        try {
            checkCancelled()
            if (!staging.mkdirs()) {
                return@withOverlayLock MkxpLegacySaveImportResult.Rejected(
                    MkxpLegacySaveRejection.IoFailed(upperRoot(overlayRoot).name),
                )
            }
            val upper = upperRoot(overlayRoot)
            if (upper.isDirectory && !copyTree(upper, staging)) {
                return@withOverlayLock MkxpLegacySaveImportResult.Rejected(
                    MkxpLegacySaveRejection.IoFailed(upper.name),
                )
            }
            var replaced = 0
            for (entry in preview.entries) {
                checkCancelled()
                if (!isSafeRelative(entry.relativePath)) {
                    return@withOverlayLock MkxpLegacySaveImportResult.Rejected(
                        MkxpLegacySaveRejection.UnsafeRelativePath(entry.relativePath),
                    )
                }
                val target = File(staging, entry.relativePath)
                val existed = target.exists()
                val parent = target.parentFile
                if (parent == null || (!parent.isDirectory && !parent.mkdirs())) {
                    return@withOverlayLock MkxpLegacySaveImportResult.Rejected(
                        MkxpLegacySaveRejection.IoFailed(entry.relativePath),
                    )
                }
                val temp = File(parent, ".${target.name}.tmp-${System.nanoTime()}")
                try {
                    entry.source.inputStream().use { input ->
                        temp.outputStream().use { output ->
                            val copied = input.copyTo(output, BUFFER_SIZE)
                            if (copied != entry.size) throw IOException("short copy")
                        }
                    }
                    checkCancelled()
                    if (target.exists() && !target.delete()) throw IOException("cannot replace target")
                    if (!temp.renameTo(target)) throw IOException("cannot publish target")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    return@withOverlayLock MkxpLegacySaveImportResult.Rejected(
                        MkxpLegacySaveRejection.IoFailed(entry.relativePath),
                    )
                } finally {
                    if (temp.exists()) temp.delete()
                }
                if (existed) replaced++
            }
            val whiteouts = LinkedHashSet(currentState.whiteouts)
            val opaque = LinkedHashSet(currentState.opaque)
            for (entry in preview.entries) {
                clearWhiteoutsForPath(whiteouts, opaque, staging, entry.relativePath)
            }
            val newState = finalizeState(staging, OverlayState(whiteouts, opaque))
            checkCancelled()
            swapUpperAndState(overlayRoot, staging, newState, checkCancelled)
            MkxpLegacySaveImportResult.Imported(
                copied = preview.entries.size,
                replaced = replaced,
                backup = null,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (staging.exists()) deleteTree(staging)
            throw cancelled
        } catch (error: Throwable) {
            if (staging.exists()) deleteTree(staging)
            throw error
        }
    }

    // ---- delete --------------------------------------------------------------

    /**
     * Deletes all visible managed saves (upper files and lower save candidates).
     * Lower paths that were visible receive whiteouts; non-save upper files are
     * preserved and opaque upper directories stay present (empty) so lower
     * children remain hidden.
     */
    fun deleteAll(
        overlayRoot: File,
        lowerRoot: File?,
        checkCancelled: () -> Unit = {},
    ): Int = deleteAllInternal(overlayRoot, lowerRoot, checkCancelled)

    private fun deleteAllInternal(
        overlayRoot: File,
        lowerRoot: File?,
        checkCancelled: () -> Unit,
    ): Int = withOverlayLock(overlayRoot) {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val lower = lowerRoot?.takeIf { it.isDirectory }
        val stateBefore = readState(overlayRoot)
        val visible = listVisibleSaves(overlayRoot, lower)
        if (visible.isEmpty() && stateBefore.whiteouts.isEmpty() && stateBefore.opaque.isEmpty()) return@withOverlayLock 0
        ensureLayout(overlayRoot)
        val work = prepareWorkDir(overlayRoot)
        val staging = File(work, "upper.staging")
        checkCancelled()
        if (!staging.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        try {
            val upper = upperRoot(overlayRoot)
            if (upper.isDirectory && !copyTree(upper, staging, skip = { rel -> isManagedUpperSave(rel) })) {
                throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
            }
            val whiteouts = LinkedHashSet(stateBefore.whiteouts)
            val opaque = LinkedHashSet(stateBefore.opaque)
            // Keep opaque directories present in upper (empty), preserving lower hiding.
            for (dir in stateBefore.opaque) {
                val target = File(staging, dir)
                if (Files.isSymbolicLink(target.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (!target.isDirectory && !target.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
            }
            for (entry in visible) {
                checkCancelled()
                val lowerCanonical = lower?.let { resolveLowerCanonical(it, entry.relativePath) }
                if (lowerCanonical != null && !hasOpaqueAncestor(stateBefore, lowerCanonical)) {
                    addWhiteout(whiteouts, opaque, lowerCanonical)
                }
            }
            val newState = finalizeState(staging, OverlayState(whiteouts, opaque))
            checkCancelled()
            swapUpperAndState(overlayRoot, staging, newState, checkCancelled)
            visible.size
        } catch (error: Throwable) {
            if (staging.exists()) deleteTree(staging)
            throw error
        }
    }

    /**
     * Deletes the given visible save entries (a subset of the current merged
     * view), recording whiteouts for lower copies that become hidden. Used by
     * single-save deletion in the UI.
     */
    fun deleteEntries(
        overlayRoot: File,
        lowerRoot: File?,
        relativePaths: Collection<String>,
        checkCancelled: () -> Unit = {},
    ): Int = withOverlayLock(overlayRoot) {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val wanted = relativePaths.mapTo(HashSet()) { it.lowercase() }
        val lower = lowerRoot?.takeIf { it.isDirectory }
        val stateBefore = readState(overlayRoot)
        val visible = listVisibleSaves(overlayRoot, lower).filter { it.relativePath.lowercase() in wanted }
        if (visible.isEmpty()) return@withOverlayLock 0
        ensureLayout(overlayRoot)
        val work = prepareWorkDir(overlayRoot)
        val staging = File(work, "upper.staging")
        checkCancelled()
        if (!staging.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        try {
            val upper = upperRoot(overlayRoot)
            if (upper.isDirectory && !copyTree(upper, staging, skip = { rel -> rel.lowercase() in wanted })) {
                throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
            }
            val whiteouts = LinkedHashSet(stateBefore.whiteouts)
            val opaque = LinkedHashSet(stateBefore.opaque)
            for (entry in visible) {
                checkCancelled()
                val lowerCanonical = lower?.let { resolveLowerCanonical(it, entry.relativePath) }
                if (lowerCanonical != null && !hasOpaqueAncestor(stateBefore, lowerCanonical)) {
                    addWhiteout(whiteouts, opaque, lowerCanonical)
                }
            }
            val newState = finalizeState(staging, OverlayState(whiteouts, opaque))
            checkCancelled()
            swapUpperAndState(overlayRoot, staging, newState, checkCancelled)
            visible.size
        } catch (error: Throwable) {
            if (staging.exists()) deleteTree(staging)
            throw error
        }
    }

    /**
     * Removes the visible managed saves from the overlay (used when the game
     * dossier vaults the saves on library removal) while preserving non-save
     * upper files and opaque directories. Caller records the vault copy first.
     */
    fun parkSaves(
        overlayRoot: File,
        lowerRoot: File?,
        checkCancelled: () -> Unit = {},
    ): Int = deleteAllInternal(overlayRoot, lowerRoot, checkCancelled)

    /**
     * Re-attaches saves restored from the game dossier vault into the overlay:
     * replaces the visible save set with the vaulted files, clears whiteouts for
     * restored paths, and hides lower copies of paths absent from the vault.
     */
    fun attachSaves(
        overlayRoot: File,
        lowerRoot: File?,
        sourceDirectory: File?,
        checkCancelled: () -> Unit = {},
    ): Int = withOverlayLock(overlayRoot) {
        if (!isHealthy(overlayRoot)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        val lower = lowerRoot?.takeIf { it.isDirectory }
        if (sourceDirectory == null || !sourceDirectory.isDirectory) {
            return@withOverlayLock deleteAllInternal(overlayRoot, lower, checkCancelled)
        }
        val entries = ArrayList<Pair<String, File>>()
        fun visit(dir: File, prefix: String) {
            for (child in dir.listFiles().orEmpty().sortedBy { it.name }) {
                if (Files.isSymbolicLink(child.toPath())) continue
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (!isSafeRelative(rel)) continue
                if (child.isDirectory) visit(child, rel)
                else if (child.isFile) entries.add(rel to child)
            }
        }
        visit(sourceDirectory, "")
        if (entries.isEmpty()) return@withOverlayLock deleteAllInternal(overlayRoot, lower, checkCancelled)
        ensureLayout(overlayRoot)
        val work = prepareWorkDir(overlayRoot)
        val staging = File(work, "upper.staging")
        val currentState = readState(overlayRoot)
        val currentVisible = listVisibleSaves(overlayRoot, lower)
        checkCancelled()
        if (!staging.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        try {
            val upper = upperRoot(overlayRoot)
            if (upper.isDirectory && !copyTree(upper, staging, skip = { rel -> isManagedUpperSave(rel) })) {
                throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
            }
            val restoredPaths = ArrayList<String>()
            for ((rel, source) in entries) {
                checkCancelled()
                if (!isManagedUpperSave(rel)) continue
                val target = File(staging, rel)
                if (Files.isSymbolicLink(target.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR) }
                source.inputStream().use { input ->
                    target.outputStream().use { output -> input.copyTo(output, BUFFER_SIZE) }
                }
                restoredPaths.add(rel)
            }
            val restoredKeys = restoredPaths.mapTo(HashSet()) { it.lowercase() }
            val whiteouts = LinkedHashSet(currentState.whiteouts)
            val opaque = LinkedHashSet(currentState.opaque)
            for (entry in currentVisible) {
                if (entry.relativePath.lowercase() in restoredKeys) continue
                val lowerCanonical = lower?.let { resolveLowerCanonical(it, entry.relativePath) }
                if (lowerCanonical != null && !hasOpaqueAncestor(currentState, lowerCanonical)) {
                    addWhiteout(whiteouts, opaque, lowerCanonical)
                }
            }
            for (dir in currentState.opaque) {
                val target = File(staging, dir)
                if (!target.isDirectory && !target.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
                opaque.add(dir)
                whiteouts.remove(dir)
            }
            for (path in restoredPaths) clearWhiteoutsForPath(whiteouts, opaque, staging, path)
            val newState = finalizeState(staging, OverlayState(whiteouts, opaque))
            checkCancelled()
            swapUpperAndState(overlayRoot, staging, newState, checkCancelled)
            restoredPaths.size
        } catch (error: Throwable) {
            if (staging.exists()) deleteTree(staging)
            throw error
        }
    }

    // ---- state helpers -------------------------------------------------------

    private fun addWhiteout(whiteouts: MutableSet<String>, opaque: MutableSet<String>, path: String) {
        if (!isSafeRelative(path)) return
        if (path in opaque) return
        whiteouts.add(path)
        whiteouts.removeIf { it != path && it.startsWith("$path/") }
    }

    private fun clearWhiteoutsForPath(
        whiteouts: MutableSet<String>,
        opaque: MutableSet<String>,
        upper: File,
        path: String,
    ) {
        whiteouts.remove(path)
        opaque.remove(path)
        var prefix = ""
        val segments = path.split('/')
        for (index in 0 until segments.size - 1) {
            prefix = if (prefix.isEmpty()) segments[index] else "$prefix/${segments[index]}"
            if (whiteouts.remove(prefix)) {
                // Recreating a path under a directory whiteout mirrors native
                // makeDirectory: the recreated directory becomes opaque so other
                // lower children stay hidden.
                val dir = File(upper, prefix)
                if (dir.isDirectory) opaque.add(prefix)
            }
        }
    }

    private fun finalizeState(staging: File, state: OverlayState): OverlayState {
        val whiteouts = LinkedHashSet(state.whiteouts)
        val opaque = LinkedHashSet(state.opaque)
        for (dir in opaque.toList()) {
            val target = File(staging, dir)
            if (!isSafeRelative(dir) || Files.isSymbolicLink(target.toPath()) || !target.isDirectory) {
                opaque.remove(dir)
                if (isSafeRelative(dir)) whiteouts.add(dir)
            } else {
                whiteouts.remove(dir)
            }
        }
        for (path in whiteouts.toList()) {
            val target = File(staging, path)
            if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                if (target.isDirectory) opaque.add(path)
                whiteouts.remove(path)
            }
        }
        for (path in whiteouts.toList()) {
            if (hasOpaqueAncestor(OverlayState(emptySet(), opaque), path)) {
                whiteouts.remove(path)
            }
        }
        val result = OverlayState(whiteouts, opaque)
        if (!validateStateForUpper(staging, result)) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
        }
        return result
    }

    private fun resolveLowerCanonical(lowerRoot: File, relativePath: String): String? {
        if (!isSafeRelative(relativePath)) return null
        var current = lowerRoot
        val actual = StringBuilder()
        for (segment in relativePath.split('/')) {
            if (Files.isSymbolicLink(current.toPath())) return null
            var child = File(current, segment)
            if (!Files.exists(child.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                val match = current.listFiles()
                    ?.filter { it.name.equals(segment, ignoreCase = true) }
                    ?.minByOrNull { it.name }
                    ?: return null
                child = match
            }
            if (Files.isSymbolicLink(child.toPath())) return null
            if (actual.isNotEmpty()) actual.append('/')
            actual.append(child.name)
            current = child
        }
        return actual.toString()
    }

    // ---- archive parsing -----------------------------------------------------

    private fun extractArchive(input: InputStream, staging: File, checkCancelled: () -> Unit): OverlayState {
        var files = 0
        var total = 0L
        var marker: OverlayState? = null
        val seen = HashSet<String>()
        val canonicalStaging = staging.canonicalFile
        val stagingPrefix = canonicalStaging.path + File.separator
        ZipInputStream(input).use { zip ->
            while (true) {
                checkCancelled()
                val entry = zip.nextEntry ?: break
                val name = entry.name ?: throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH)
                if (entry.isDirectory) {
                    val dir = name.trimEnd('/')
                    if (dir.isNotEmpty() && !isSafeRelative(dir)) {
                        throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = name)
                    }
                    zip.closeEntry()
                    continue
                }
                if (name == ARCHIVE_MARKER) {
                    if (marker != null) throw GameSaveException(SaveErrorCode.DUPLICATE_ZIP_ENTRY, detail = name)
                    marker = readMarker(zip)
                    zip.closeEntry()
                    continue
                }
                if (!isSafeRelative(name)) throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = name)
                val key = name.lowercase()
                if (!seen.add(key)) throw GameSaveException(SaveErrorCode.DUPLICATE_ZIP_ENTRY, detail = name)
                if (seen.size > MAX_FILES) throw GameSaveException(SaveErrorCode.TOO_MANY_ZIP_FILES)
                if (isTransientName(name.substringAfterLast('/')) || !isManagedUpperSave(name)) {
                    drainEntry(zip)
                    zip.closeEntry()
                    continue
                }
                val target = File(staging, name)
                val canonicalTarget = target.canonicalFile
                if (!canonicalTarget.path.startsWith(stagingPrefix)) {
                    throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = name)
                }
                target.parentFile?.let {
                    if (!it.isDirectory && !it.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
                }
                var entryBytes = 0L
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkCancelled()
                        val read = zip.read(buffer)
                        if (read <= 0) break
                        entryBytes += read
                        total += read
                        if (entryBytes > MAX_ENTRY_BYTES) throw GameSaveException(SaveErrorCode.SAVE_FILE_TOO_LARGE)
                        if (total > MAX_TOTAL_BYTES) throw GameSaveException(SaveErrorCode.ZIP_TOO_LARGE)
                        output.write(buffer, 0, read)
                    }
                }
                files++
                zip.closeEntry()
            }
        }
        val state = marker ?: OverlayState()
        if (files == 0 && state.whiteouts.isEmpty() && state.opaque.isEmpty()) {
            throw GameSaveException(SaveErrorCode.NO_FILES_IN_ZIP)
        }
        return state
    }

    /** 最多读取 [limit] 字节（`InputStream.readNBytes` 需要 API 33，minSdk 为 26）。 */
    private fun readUpTo(input: ZipInputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_SIZE)
        while (out.size() < limit) {
            val read = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read < 0) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun drainEntry(zip: ZipInputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_ENTRY_BYTES) throw GameSaveException(SaveErrorCode.SAVE_FILE_TOO_LARGE)
        }
    }

    private fun readMarker(zip: ZipInputStream): OverlayState {
        // `InputStream.readNBytes` requires API 33; minSdk is 26.
        val bytes = readUpTo(zip, MAX_MARKER_BYTES.toInt() + 1)
        if (bytes.size > MAX_MARKER_BYTES) throw GameSaveException(SaveErrorCode.ZIP_TOO_LARGE)
        try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            if (json.optInt("schema", -1) != ARCHIVE_SCHEMA || json.optInt("formatVersion", -1) != 1) {
                throw GameSaveException(SaveErrorCode.READ_IMPORT_ZIP)
            }
            val whiteouts = readStringSet(json.optJSONArray("whiteouts"))
            val opaque = readStringSet(json.optJSONArray("opaque"))
            require(whiteouts.intersect(opaque).isEmpty()) { "whiteout and opaque overlap" }
            return OverlayState(whiteouts, opaque)
        } catch (error: GameSaveException) {
            throw error
        } catch (error: org.json.JSONException) {
            throw GameSaveException(SaveErrorCode.READ_IMPORT_ZIP, cause = error)
        } catch (error: IllegalArgumentException) {
            throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, cause = error)
        }
    }

    private fun readStringSet(array: JSONArray?): Set<String> {
        if (array == null) return emptySet()
        val out = LinkedHashSet<String>()
        for (index in 0 until array.length()) {
            val value = array.optString(index, "")
            if (!isSafeRelative(value)) throw GameSaveException(SaveErrorCode.ILLEGAL_ZIP_PATH, detail = value)
            if (!out.add(value)) throw GameSaveException(SaveErrorCode.DUPLICATE_ZIP_ENTRY, detail = value)
        }
        return out
    }

    private fun collectRelativeFiles(root: File): List<String> {
        val out = ArrayList<String>()
        fun visit(dir: File, prefix: String) {
            for (child in dir.listFiles().orEmpty().sortedBy { it.name }) {
                if (Files.isSymbolicLink(child.toPath())) continue
                if (isTransientName(child.name)) continue
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) visit(child, rel) else if (child.isFile) out.add(rel)
            }
        }
        visit(root, "")
        return out
    }

    // ---- transaction and atomic writes ---------------------------------------

    /**
     * Recovers scratch left by the old `MkxpLegacySaveImport.commit` implementation
     * (`<parent>/.mkxp_legacy_import/<overlay>_upper_{backup,staging}`) before a new
     * import or launch touches the overlay.
     */
    private fun recoverLegacyImportScratch(overlayRoot: File, delete: (File) -> Boolean) {
        val workParent = overlayRoot.parentFile?.parentFile ?: overlayRoot.parentFile ?: return
        val work = File(workParent, ".mkxp_legacy_import")
        if (!work.isDirectory) return
        val key = "${overlayRoot.name}_upper"
        val staging = File(work, "${key}_staging")
        val backup = File(work, "${key}_backup")
        val upper = upperRoot(overlayRoot)
        if (backup.exists()) {
            val committed = !staging.exists() && upper.exists()
            if (!committed) {
                if (upper.exists() && !delete(upper)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                if (!backup.renameTo(upper)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            } else {
                delete(backup)
            }
        }
        if (staging.exists()) delete(staging)
    }

    private fun prepareWorkDir(overlayRoot: File): File {
        val work = workDir(overlayRoot)
        if (!work.isDirectory && !work.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        recoverInterrupted(overlayRoot, work)
        return work
    }

    private fun recoverInterrupted(overlayRoot: File, work: File) {
        val upper = upperRoot(overlayRoot)
        val backupUpper = File(work, "upper.backup")
        val backupState = File(work, "state.backup")
        val staging = File(work, "upper.staging")
        val tx = File(work, "tx")
        val committed = File(work, "committed")
        if (committed.isFile) {
            if (backupUpper.exists()) deleteTree(backupUpper)
            if (backupState.exists()) backupState.delete()
            if (staging.exists()) deleteTree(staging)
            tx.delete()
            committed.delete()
            return
        }
        val needsRollback = tx.exists() || backupUpper.exists() || backupState.exists()
        if (needsRollback) {
            if (backupUpper.exists()) {
                if (upper.exists()) deleteTree(upper)
                if (!backupUpper.renameTo(upper)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
            if (backupState.isFile) {
                try {
                    copyStateBackup(backupState, stateFile(overlayRoot))
                } catch (_: IOException) {
                    throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
                }
                backupState.delete()
            }
            tx.delete()
            committed.delete()
        }
        if (staging.exists()) deleteTree(staging)
    }

    private fun swapUpperAndState(
        overlayRoot: File,
        staging: File,
        newState: OverlayState,
        checkCancelled: () -> Unit,
    ) {
        val work = workDir(overlayRoot)
        val upper = upperRoot(overlayRoot)
        val backupUpper = File(work, "upper.backup")
        val backupState = File(work, "state.backup")
        val tx = File(work, "tx")
        val committed = File(work, "committed")
        if (backupUpper.exists()) deleteTree(backupUpper)
        if (backupState.exists()) backupState.delete()
        tx.delete()
        committed.delete()
        val state = stateFile(overlayRoot)
        if (state.isFile) {
            try {
                Files.copy(state.toPath(), backupState.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (error: IOException) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = error)
            }
        }
        writeSynced(tx, "prepared")
        var swapped = false
        var stateWritten = false
        try {
            checkCancelled()
            if (upper.exists() && !upper.renameTo(backupUpper)) {
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
            if (!staging.renameTo(upper)) {
                if (backupUpper.exists()) backupUpper.renameTo(upper)
                throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            }
            swapped = true
            checkCancelled()
            writeStateAtomic(overlayRoot, newState)
            stateWritten = true
            writeSynced(committed, "committed")
            if (backupUpper.exists()) deleteTree(backupUpper)
            if (backupState.exists()) backupState.delete()
            tx.delete()
            committed.delete()
        } catch (error: Throwable) {
            if (swapped && upper.exists()) deleteTree(upper)
            if (backupUpper.exists()) backupUpper.renameTo(upper)
            if (backupState.isFile) {
                runCatching { copyStateBackup(backupState, state) }
                backupState.delete()
            } else if (stateWritten && state.isFile) {
                runCatching { state.delete() }
            }
            tx.delete()
            committed.delete()
            throw error
        }
    }

    private fun writeStateAtomic(overlayRoot: File, state: OverlayState) {
        val meta = metaDir(overlayRoot)
        if (!meta.isDirectory && !meta.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        val temp = File.createTempFile("state.", ".tmp", meta)
        try {
            writeSynced(temp, serializeState(state))
            val target = stateFile(overlayRoot).toPath()
            if (Files.isSymbolicLink(target)) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            try {
                Files.move(temp.toPath(), target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: IOException) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = error)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun writeFormatAtomic(overlayRoot: File) {
        val meta = metaDir(overlayRoot)
        if (!meta.isDirectory && !meta.mkdirs()) throw GameSaveException(SaveErrorCode.CREATE_SAVE_DIR)
        val target = formatFile(overlayRoot)
        if (target.isFile) return
        val temp = File.createTempFile("format.", ".tmp", meta)
        try {
            writeSynced(temp, "$FORMAT_HEADER\n")
            if (Files.isSymbolicLink(target.toPath())) throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE)
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath())
            }
        } catch (error: IOException) {
            throw GameSaveException(SaveErrorCode.SAVE_DIR_UNAVAILABLE, cause = error)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun writeSynced(file: File, text: String) {
        FileOutputStream(file).use { output ->
            output.write(text.toByteArray(Charsets.UTF_8))
            output.flush()
            output.fd.sync()
        }
    }

    private fun copyStateBackup(backup: File, target: File) {
        target.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
        val temp = File.createTempFile("state.restore.", ".tmp", target.parentFile)
        try {
            backup.inputStream().use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output, BUFFER_SIZE)
                    output.fd.sync()
                }
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /**
     * Copies [source] into [destination]. When [skip] is provided, matching files
     * (and files inside matching directories) are omitted; directories themselves
     * are still created so opaque directories remain present.
     */
    private fun copyTree(
        source: File,
        destination: File,
        skip: ((String) -> Boolean)? = null,
        prefix: String = "",
    ): Boolean {
        val children = source.listFiles() ?: return false
        for (child in children) {
            if (Files.isSymbolicLink(child.toPath())) return false
            if (isTransientName(child.name)) continue
            val rel = joinRelative(prefix, child.name)
            val target = File(destination, child.name)
            if (child.isDirectory) {
                if (!target.isDirectory && !target.mkdirs()) return false
                if (!copyTree(child, target, skip, rel)) return false
            } else if (child.isFile) {
                if (skip != null && skip(rel)) continue
                val parent = target.parentFile ?: return false
                if (!parent.isDirectory && !parent.mkdirs()) return false
                try {
                    child.inputStream().use { input ->
                        target.outputStream().use { output -> input.copyTo(output, BUFFER_SIZE) }
                    }
                } catch (_: IOException) {
                    return false
                }
            }
        }
        return true
    }

    private fun deleteTree(root: File) {
        if (!root.exists()) return
        if (Files.isSymbolicLink(root.toPath())) {
            root.delete()
            return
        }
        val children = root.listFiles()
        if (children != null) {
            for (child in children) deleteTree(child)
        }
        root.delete()
    }
}
