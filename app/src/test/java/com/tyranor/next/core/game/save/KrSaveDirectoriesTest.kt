package com.tyranor.next.core.game.save

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class KrSaveDirectoriesTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val uri = "content://library/A/Test"
    private val destination get() = KrSaveDirectories.scoped(root, uri)

    @Test fun sameLeafDifferentGamesAreIsolated() {
        assertNotEquals(destination, KrSaveDirectories.scoped(root, "content://library/B/Test"))
    }

    @Test fun migratesOneWholeTreeAndNeverReplaysAfterDeletion() {
        val old = temp.newFolder("kr2").canonicalFile
        val recent = temp.newFolder("wgpu").canonicalFile
        val previous = File(old, "previous.ksd").apply { writeText("old"); setLastModified(1000) }
        val newer = File(recent, "sub/slot.ksd").apply { parentFile!!.mkdirs(); writeText("new") }
        File(recent, SaveImportTransaction.MARKER).writeText("metadata")
        val sources = listOf(old, recent)
        KrSaveDirectories.initialize(destination, sources, uri)
        assertEquals("new", File(destination, "sub/slot.ksd").readText())
        assertFalse(File(destination, "previous.ksd").exists())
        assertFalse(File(destination, SaveImportTransaction.MARKER).exists())
        assertEquals("old", previous.readText())
        assertEquals("new", newer.readText())
        destination.deleteRecursively()
        KrSaveDirectories.initialize(destination, sources, uri)
        assertFalse(destination.exists())
    }

    @Test fun newerEmptyFileDoesNotDisplaceProgress() {
        val valid = temp.newFolder("valid").canonicalFile
        File(valid, "slot.ksd").apply { writeText("progress"); setLastModified(1000) }
        val empty = temp.newFolder("empty").canonicalFile
        File(empty, "zero").createNewFile()
        KrSaveDirectories.initialize(destination, listOf(empty, valid), uri)
        assertEquals("progress", File(destination, "slot.ksd").readText())
    }

    @Test fun rejectsLinksAndRetriesWithoutPublishingPartialData() {
        val source = temp.newFolder("source").canonicalFile
        val save = File(source, "slot.ksd").apply { writeText("data") }
        val link = Files.createSymbolicLink(File(source, "alias").toPath(), save.toPath())
        assertThrows(IOException::class.java) { KrSaveDirectories.initialize(destination, listOf(source), uri) }
        assertFalse(destination.parentFile!!.exists())
        Files.delete(link)
        KrSaveDirectories.initialize(destination, listOf(source), uri)
        assertEquals("data", File(destination, save.name).readText())
    }

    @Test fun ambiguousLegacyIsNotPublishedOrReusedByAnotherGame() {
        val source = temp.newFolder("old").canonicalFile
        File(source, "slot").writeText("private")
        assertThrows(IOException::class.java) {
            KrSaveDirectories.initialize(destination, listOf(source), uri, ambiguous = true)
        }
        assertFalse(destination.parentFile!!.exists())
        KrSaveDirectories.initialize(destination, listOf(source), uri)
        val otherUri = "content://library/B/Test"
        val other = KrSaveDirectories.scoped(root, otherUri)
        KrSaveDirectories.initialize(other, listOf(source), otherUri)
        assertFalse(other.exists())
        assertEquals("private", File(destination, "slot").readText())
    }

    @Test fun unprovenBackupIsNeverAdopted() {
        val source = File(root, "old")
        File(root, "old.import_backup").apply { mkdirs(); resolve("other").writeText("unrelated") }
        KrSaveDirectories.initialize(destination, listOf(source), uri)
        assertFalse(destination.exists())
    }
}
