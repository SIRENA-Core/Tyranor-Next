package com.tyranor.next.core.engine.mkxp

import java.io.File
import java.io.IOException

/**
 * Typed legacy-save import for the built-in mkxp-z overlay.
 *
 * The game directory is the read-only lower layer: its existing saves stay
 * readable without copying on every launch. Importing data from a previous
 * external player only accepts user-selected files, previews relative paths
 * and conflicts, backs up the current upper layer and replaces it
 * transactionally. Cancel or failure restores the original upper layer.
 *
 * The import planner is pure filesystem code with no Android dependency so the
 * preview/backup/rollback semantics can be exercised by JVM tests. The actual
 * upper/meta layout under the overlay root is owned by the native overlay
 * (`upper/` + `meta/`); callers pass the canonical upper root explicitly.
 */
sealed interface MkxpLegacySaveRejection {
    data class UnsafeRelativePath(val path: String) : MkxpLegacySaveRejection
    data class DuplicatePath(val path: String) : MkxpLegacySaveRejection
    data object EmptySelection : MkxpLegacySaveRejection
    data class IoFailed(val name: String) : MkxpLegacySaveRejection
}

/** One selected file projected onto a relative path inside the upper layer. */
data class MkxpLegacySaveEntry(
    val relativePath: String,
    val source: File,
    val size: Long,
    val conflictsWithUpper: Boolean,
)

data class MkxpLegacySavePreview(
    val entries: List<MkxpLegacySaveEntry>,
    val rejected: List<MkxpLegacySaveRejection>,
    val totalBytes: Long,
) {
    val conflictCount: Int get() = entries.count { it.conflictsWithUpper }
    val hasConflicts: Boolean get() = conflictCount > 0
    val isEmpty: Boolean get() = entries.isEmpty()
}

sealed interface MkxpLegacySaveImportResult {
    data class Imported(val copied: Int, val replaced: Int, val backup: File?) : MkxpLegacySaveImportResult
    data class Rejected(val rejection: MkxpLegacySaveRejection) : MkxpLegacySaveImportResult
}

/**
 * Planner and transactional importer for user-selected legacy save data.
 *
 * [preview] never writes. [commit] takes the preview that the user confirmed
 * and applies exactly that file list; if the upper layer changes between
 * preview and commit, files that disappeared are reported as IO failure and
 * the transaction restores the original upper layer.
 */
object MkxpLegacySaveImport {
    private const val WORK_DIR_NAME = ".mkxp_legacy_import"
    private const val MAX_ENTRIES = 10_000
    internal const val MAX_TOTAL_BYTES = 4L * 1024L * 1024L * 1024L

    /**
     * Builds a preview for files under [sourceRoot]. Only regular files are
     * accepted; symlinks are skipped so an import cannot escape the selection.
     * Relative paths use `/` separators and reject absolute paths, `..`,
     * backslashes and NUL bytes.
     */
    fun preview(sourceRoot: File, upperRoot: File): MkxpLegacySavePreview {
        val entries = mutableListOf<MkxpLegacySaveEntry>()
        val rejected = mutableListOf<MkxpLegacySaveRejection>()
        val seen = HashSet<String>()
        var total = 0L
        val root = runCatching { sourceRoot.canonicalFile }.getOrNull()
        if (root == null || !root.isDirectory) {
            return MkxpLegacySavePreview(emptyList(), listOf(MkxpLegacySaveRejection.IoFailed(sourceRoot.name)), 0)
        }
        fun visit(dir: File, prefix: String) {
            val children = dir.listFiles() ?: run {
                rejected.add(MkxpLegacySaveRejection.IoFailed(dir.name))
                return
            }
            for (child in children.sortedBy { it.name }) {
                if (java.nio.file.Files.isSymbolicLink(child.toPath())) continue
                val relative = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (!isSafeRelative(relative)) {
                    rejected.add(MkxpLegacySaveRejection.UnsafeRelativePath(relative))
                    continue
                }
                if (child.isDirectory) {
                    visit(child, relative)
                    continue
                }
                if (!child.isFile) continue
                if (!seen.add(relative)) {
                    rejected.add(MkxpLegacySaveRejection.DuplicatePath(relative))
                    continue
                }
                if (entries.size >= MAX_ENTRIES) {
                    rejected.add(MkxpLegacySaveRejection.IoFailed(child.name))
                    continue
                }
                val size = child.length()
                // Reject oversized entries without polluting the running total:
                // a rejected file must not make every later valid entry fail.
                if (size < 0 || total + size > MAX_TOTAL_BYTES) {
                    rejected.add(MkxpLegacySaveRejection.IoFailed(child.name))
                    continue
                }
                total += size
                val target = File(upperRoot, relative)
                entries.add(
                    MkxpLegacySaveEntry(
                        relativePath = relative,
                        source = child,
                        size = size,
                        conflictsWithUpper = target.exists(),
                    ),
                )
            }
        }
        visit(root, "")
        if (entries.isEmpty() && rejected.isEmpty()) {
            rejected.add(MkxpLegacySaveRejection.EmptySelection)
        }
        return MkxpLegacySavePreview(entries, rejected, total)
    }

    /**
     * Applies a confirmed preview into [upperRoot].
     *
     * A full copy of the previous upper layer is moved aside as a backup before
     * any new file is published. The new layer is assembled in a sibling staging
     * directory and swapped in with a rename, so an interrupted or failed copy
     * never leaves a half-imported upper layer. On failure the backup is moved
     * back; on success the backup is returned to the caller (and may be deleted
     * by it after verifying the game can read the imported save).
     *
     * [checkCancelled] is invoked before each file and before the swap; throwing
     * cancellation restores the original upper layer and rethrows.
     */
    fun commit(
        preview: MkxpLegacySavePreview,
        upperRoot: File,
        checkCancelled: () -> Unit = {},
        delete: (File) -> Boolean = { it.deleteRecursively() },
    ): MkxpLegacySaveImportResult {
        if (preview.entries.isEmpty()) return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.EmptySelection)
        val parent = upperRoot.parentFile
            ?: return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
        if (!parent.isDirectory && !parent.mkdirs()) {
            return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(parent.name))
        }
        // Keep transaction scratch outside the overlay root so the native overlay
        // never sees unknown top-level entries. Same filesystem as upperRoot.
        val workParent = parent.parentFile ?: parent
        val work = File(workParent, WORK_DIR_NAME)
        if (!work.isDirectory && !work.mkdirs()) {
            return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(work.name))
        }
        val key = "${parent.name}_${upperRoot.name}"
        val staging = File(work, "${key}_staging")
        val backup = File(work, "${key}_backup")
        // Recover from a crash during a previous swap:
        //  - backup + staging + upperRoot missing: old upper was moved aside and
        //    staging not yet published -> restore backup, then discard staging;
        //  - backup + upperRoot present + staging missing: staging was already
        //    published -> keep upperRoot and discard the superseded backup;
        //  - backup + upperRoot present + staging present: old upper moved aside
        //    but new layer not published -> restore backup, discard staging.
        if (backup.exists()) {
            val committed = !staging.exists() && upperRoot.exists()
            if (!committed) {
                if (upperRoot.exists() && !delete(upperRoot)) {
                    return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
                }
                if (!backup.renameTo(upperRoot)) {
                    return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
                }
            } else if (!delete(backup)) {
                // A leftover backup at the fixed path must not block all later
                // imports: move it aside as a timestamped orphan.
                val orphan = File(work, "${key}_backup_${System.nanoTime()}")
                if (!backup.renameTo(orphan)) {
                    return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(backup.name))
                }
            }
        }
        if (staging.exists() && !delete(staging)) {
            return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(staging.name))
        }
        var hadUpper = false
        var swapped = false
        try {
            checkCancelled()
            if (!staging.mkdirs()) return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(staging.name))
            // Preserve unrelated upper files by starting from a copy of the old upper layer.
            if (upperRoot.isDirectory) {
                if (!copyTree(upperRoot, staging)) {
                    return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
                }
            } else if (upperRoot.exists()) {
                return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
            }
            var replaced = 0
            for (entry in preview.entries) {
                checkCancelled()
                if (!isSafeRelative(entry.relativePath)) {
                    return MkxpLegacySaveImportResult.Rejected(
                        MkxpLegacySaveRejection.UnsafeRelativePath(entry.relativePath),
                    )
                }
                val target = File(staging, entry.relativePath)
                val existed = target.exists()
                val targetParent = target.parentFile
                if (targetParent == null || (!targetParent.isDirectory && !targetParent.mkdirs())) {
                    return MkxpLegacySaveImportResult.Rejected(
                        MkxpLegacySaveRejection.IoFailed(entry.relativePath),
                    )
                }
                val temp = File(targetParent, ".${target.name}.tmp-${System.nanoTime()}")
                try {
                    entry.source.inputStream().use { input ->
                        temp.outputStream().use { output ->
                            val copied = input.copyTo(output, 64 * 1024)
                            if (copied != entry.size) throw IOException("short copy")
                        }
                    }
                    checkCancelled()
                    if (target.exists() && !target.delete()) throw IOException("cannot replace target")
                    if (!temp.renameTo(target)) throw IOException("cannot publish target")
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    return MkxpLegacySaveImportResult.Rejected(
                        MkxpLegacySaveRejection.IoFailed(entry.relativePath),
                    )
                } finally {
                    if (temp.exists()) temp.delete()
                }
                if (existed) replaced++
            }
            checkCancelled()
            if (upperRoot.exists()) {
                if (!upperRoot.renameTo(backup)) {
                    return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
                }
                hadUpper = true
            }
            if (!staging.renameTo(upperRoot)) {
                if (hadUpper && !backup.renameTo(upperRoot)) {
                    return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
                }
                return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
            }
            swapped = true
            // The swap is durable once staging became upperRoot. Remove the backup
            // so a later import does not mistake it for an interrupted swap. If it
            // cannot be removed, rename it to a timestamped orphan so it stops
            // blocking the fixed backup path.
            var leftover: File? = null
            if (backup.exists() && !delete(backup)) {
                val orphan = File(work, "${key}_backup_${System.nanoTime()}")
                if (runCatching { backup.renameTo(orphan) }.getOrDefault(false)) leftover = orphan
            }
            return MkxpLegacySaveImportResult.Imported(
                copied = preview.entries.size,
                replaced = replaced,
                backup = leftover,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            rollback(upperRoot, staging, backup, hadUpper, swapped, delete)
            throw cancelled
        } catch (_: IOException) {
            rollback(upperRoot, staging, backup, hadUpper, swapped, delete)
            return MkxpLegacySaveImportResult.Rejected(MkxpLegacySaveRejection.IoFailed(upperRoot.name))
        } finally {
            if (!swapped && staging.exists()) delete(staging)
        }
    }

    /**
     * Restores the previous upper layer. If the backup cannot be moved back
     * (e.g. I/O failure), it is left in place so the data is still recoverable
     * on the next import instead of being silently dropped.
     */
    private fun rollback(
        upperRoot: File,
        staging: File,
        backup: File,
        hadUpper: Boolean,
        swapped: Boolean,
        delete: (File) -> Boolean,
    ) {
        if (swapped && upperRoot.exists()) delete(upperRoot)
        if (hadUpper && backup.exists()) {
            if (upperRoot.exists()) delete(upperRoot)
            if (!backup.renameTo(upperRoot)) {
                // Keep the backup for manual/next-run recovery; do not delete it.
                return
            }
        }
        if (staging.exists()) delete(staging)
    }

    private fun copyTree(source: File, destination: File): Boolean {
        val children = source.listFiles() ?: return false
        for (child in children) {
            if (java.nio.file.Files.isSymbolicLink(child.toPath())) return false
            val target = File(destination, child.name)
            if (child.isDirectory) {
                if (!target.isDirectory && !target.mkdirs()) return false
                if (!copyTree(child, target)) return false
            } else if (child.isFile) {
                val parent = target.parentFile ?: return false
                if (!parent.isDirectory && !parent.mkdirs()) return false
                try {
                    child.inputStream().use { input ->
                        target.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                    }
                } catch (_: IOException) {
                    return false
                }
            }
        }
        return true
    }

    internal fun isSafeRelative(path: String): Boolean {
        if (path.isEmpty() || path.length > 512 || path.contains('\\') || path.contains('\u0000')) return false
        if (path.startsWith('/')) return false
        val segments = path.split('/')
        return segments.none { it.isEmpty() || it == "." || it == ".." }
    }
}
