package com.tyranor.next.core.game.save

import android.content.Context
import bridge.KrSafMirror
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.sync.SaveContentHash
import com.tyranor.next.core.game.storage.GameLibraryFacade
import java.io.File
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes

/** Both kernels, save management and WebDAV use the same game identity. */
internal object KrSaveDirectories {
    private val sharedEngines = setOf(EngineType.KIRIKIRI, EngineType.ONS, EngineType.XSYS35, EngineType.XSYS4)

    fun scoped(files: File, uri: String) = File(files, "krkr_saves/${SaveContentHash.text(uri)}/savedata")

    fun location(context: Context, game: ScanGame, root: String, isolated: Boolean, mirror: File? = null): File =
        when {
            mirror != null -> File(mirror, "savedata")
            GamePathUtils.isRemovableStoragePath(root) ->
                File(KrSafMirror.mirrorRootFor(context, game.uri, root), "savedata")
            isolated -> scoped(context.filesDir, game.uri)
            else -> File(root, "savedata")
        }

    fun resolve(context: Context, game: ScanGame, root: String, isolated: Boolean): File? {
        val destination = location(context, game, root, isolated)
        if (!isolated || GamePathUtils.isRemovableStoragePath(root)) return destination
        return try {
            val parent = requireNotNull(destination.parentFile)
            SavePathSafety.requireSafeRoot(destination, context.filesDir)
            if (parent.isDirectory) return destination
            val name = GamePathUtils.safeSaveName(root)
            if (name == "." || name == "..") return null
            val external = context.getExternalFilesDir(null) ?: return null
            val kirikiroid = File(context.filesDir, "krkr_mirror/$name/savedata")
            val legacy = mutableListOf(kirikiroid)
            if (!name.equals("tyrano", ignoreCase = true) && !name.contains(".import_", ignoreCase = true)) {
                legacy.add(0, File(external, "save/$name"))
                legacy.add(File(context.filesDir, "save/$name"))
            }
            // Other engines also used save/<name>. Refuse ambiguous imports, including sync.
            var ambiguous = false
            if (legacy.any { it.exists() || File(it.path + SaveImportTransaction.BACKUP_SUFFIX).exists() }) {
                val peers = GameLibraryFacade.loadGames(context).filter {
                    it.uri != game.uri && it.engine in sharedEngines &&
                        GamePathUtils.resolveLocalPath(context, it.uri)?.let { path ->
                            GamePathUtils.safeSaveName(path).equals(name, ignoreCase = true)
                        } == true
                }
                ambiguous = peers.any { it.engine == EngineType.KIRIKIRI }
                if (peers.any { it.engine != EngineType.KIRIKIRI }) legacy.retainAll { it == kirikiroid }
            }
            initialize(destination, legacy, game.uri, listOf(context.filesDir, external), name, ambiguous)
            destination
        } catch (_: UncheckedIOException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    // Publish the entire game directory atomically. Its existence records completion even
    // after savedata is deleted or temporarily renamed by an import transaction.
    @Synchronized
    internal fun initialize(
        destination: File,
        legacy: List<File>,
        uri: String,
        trustedRoots: List<File> = emptyList(),
        legacyName: String = GamePathUtils.safeSaveName(uri),
        ambiguous: Boolean = false,
    ) {
        val parent = requireNotNull(destination.parentFile)
        val base = requireNotNull(parent.parentFile)
        Files.createDirectories(base.toPath())
        java.io.RandomAccessFile(File(base, ".migration.lock"), "rw").use { lock ->
            lock.channel.lock().use {
                if (parent.isDirectory) return
                if (parent.exists()) throw IOException()
                // A later library entry with the same leaf must not inherit an already
                // migrated source, even after the previous game leaves the library.
                val owner = File(base, ".owner-${SaveContentHash.text(legacyName.lowercase())}")
                if (Files.isSymbolicLink(owner.toPath())) throw IOException()
                val claimed = owner.exists() && owner.readText() != parent.name
                val source = if (claimed) null else selectSource(legacy, trustedRoots, uri)
                if (source != null && ambiguous) throw IOException()
                val staging = File(base, ".${parent.name}.pending")
                SavePathSafety.deleteTreeNoFollow(staging)
                Files.createDirectory(staging.toPath())
                try {
                    if (source != null) {
                        copySnapshot(source, File(staging, destination.name))
                        if (!owner.exists()) {
                            val pending = File(base, "${owner.name}.pending")
                            Files.deleteIfExists(pending.toPath())
                            pending.writeText(parent.name)
                            Files.move(pending.toPath(), owner.toPath(), ATOMIC_MOVE)
                        }
                    }
                    Files.move(staging.toPath(), parent.toPath(), ATOMIC_MOVE)
                } finally {
                    SavePathSafety.deleteTreeNoFollow(staging)
                }
            }
        }
    }

    private data class Snapshot(val root: File, val files: List<File>)

    private fun selectSource(legacy: List<File>, trustedRoots: List<File>, uri: String): Snapshot? =
        legacy.mapNotNull { directory ->
            val anchor = trustedRoots.firstOrNull { directory.toPath().startsWith(it.toPath()) }
            val safe = SavePathSafety.requireSafeRoot(directory, anchor)
            val current = snapshot(safe)
            if (current != null || !SaveImportTransaction(safe, uri).hasPendingBackup()) current
            else {
                val backup = File(directory.path + SaveImportTransaction.BACKUP_SUFFIX)
                snapshot(SavePathSafety.requireSafeRoot(backup, anchor))
            }
        }.maxWithOrNull(compareBy<Snapshot> { it.files.any { file -> file.length() > 0 } }
            .thenBy { it.files.maxOf { file -> file.lastModified() } })

    private fun copySnapshot(source: Snapshot, output: File) {
        for (file in source.files) {
            val target = File(output, file.relativeTo(source.root).path)
            Files.createDirectories(requireNotNull(target.parentFile).toPath())
            val safe = SavePathSafety.requireSafeFile(source.root, file)
            Files.newInputStream(safe.toPath(), NOFOLLOW_LINKS).use { input ->
                if (Files.copy(input, target.toPath()) != safe.length()) throw IOException()
            }
            target.setLastModified(safe.lastModified())
        }
    }

    private fun snapshot(root: File): Snapshot? {
        if (!root.isDirectory) return null
        val files = mutableListOf<File>()
        Files.walk(root.toPath()).use { paths ->
            paths.forEach { path ->
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attrs.isDirectory) {
                    if (!attrs.isRegularFile) throw IOException()
                    if (path.toFile() != File(root, SaveImportTransaction.MARKER)) files.add(path.toFile())
                }
            }
        }
        return if (files.isEmpty()) null else Snapshot(root, files)
    }
}
