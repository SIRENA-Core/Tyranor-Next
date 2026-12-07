package com.tyranor.next.core.patch

import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_INVALID
import com.tyranor.next.core.patch.GamePatchErrorCode.BACKUP_EXISTS
import com.tyranor.next.core.patch.GamePatchErrorCode.BACKUP_MISSING
import com.tyranor.next.core.patch.GamePatchErrorCode.IO
import com.tyranor.next.core.patch.GamePatchErrorCode.LEDGER_CORRUPT
import com.tyranor.next.core.patch.GamePatchErrorCode.PATCH_CONFLICT
import com.tyranor.next.core.patch.GamePatchErrorCode.PATH_BLOCKED
import com.tyranor.next.core.patch.GamePatchErrorCode.RECOVERY_FAILED
import com.tyranor.next.core.patch.GamePatchErrorCode.TARGET_IS_DIRECTORY
import com.tyranor.next.core.patch.GamePatchErrorCode.UNSAFE_PATH
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class GamePatchOverlayTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var game: File
    private lateinit var overlay: GamePatchOverlay
    private val ledgerFile get() = File(game, GamePatchPaths.LEDGER_FILE)

    @Before
    fun setUp() {
        game = temporary.newFolder("game")
        File(game, "Data").mkdirs()
        File(game, "Data/CG.afa").writeText("original cg")
        File(game, "Rance10.ain").writeBytes(byteArrayOf(1, 2, 3, 4))
        overlay = GamePatchOverlay(game)
    }

    @Test
    fun installReplacesAndAddsThenUninstallRestoresByteForByte() {
        val before = snapshot()
        val plan = overlay.plan(source("Data/CG.afa" to "patched", "CHS.TBL" to "tbl", "New/x.ald" to "xxx"))

        assertEquals(listOf(true, false, false), plan.files.map { it.file.original })
        assertEquals(13L, plan.totalBytes)
        val record = overlay.install(plan)
        // 安装成功必须意味着记录已经是 INSTALLED：否则下次进入会被当成中断的安装回滚掉
        assertEquals(GamePatchState.INSTALLED, GamePatchLedgerCodec.read(ledgerFile)!!.state)

        assertEquals(GamePatchState.INSTALLED, record.state)
        assertEquals("patch.zip", record.name)
        assertEquals(1, record.replacedCount)
        assertEquals(2, record.addedCount)
        assertEquals("patched", File(game, "Data/CG.afa").readText())
        assertEquals("original cg", File(game, "Data/CG.afa.vanilla.bak").readText())
        assertEquals(listOf("New"), record.createdDirs)
        assertEquals(GamePatchState.INSTALLED, GamePatchLedgerCodec.read(ledgerFile)!!.state)

        assertEquals(record, overlay.uninstall())
        assertEquals(before, snapshot())
        assertFalse(File(game, "New").exists())
    }

    @Test
    fun targetsFollowTheCasingOnDisk() {
        // 大小写不敏感的文件系统上，「已存在的文件」才按磁盘上的名字命中。
        // 大小写敏感的 Linux CI 上这条整段跳过，那里只由 GamePatchPathsTest 的纯函数用例覆盖
        assumeTrue(File(game, "data/cg.afa").isFile)

        val record = overlay.install(overlay.plan(source("data/cg.afa" to "patched", "DATA/extra.ald" to "x")))

        assertEquals(listOf("Data/CG.afa", "Data/extra.ald"), record.files.map { it.path })
        overlay.uninstall()
        assertTrue(File(game, "Data").isDirectory)
    }

    @Test
    fun foldersThatExistedBeforeThePatchSurviveTheUninstall() {
        File(game, "Empty").mkdirs()

        overlay.install(overlay.plan(source("Empty/x.ald" to "x")))

        assertTrue(overlay.uninstall().createdDirs!!.isEmpty())
        assertTrue(File(game, "Empty").isDirectory)
    }

    @Test
    fun planRefusesASecondOverlay() {
        overlay.install(overlay.plan(source("CHS.TBL" to "a")))

        assertEquals("patch.zip", assertCode(PATCH_CONFLICT) { overlay.plan(source("CHS.TBL" to "b")) }.detail)
        assertCode(PATCH_CONFLICT) { overlay.install(overlay.plan(source("x.ald" to "c"))) }
    }

    @Test
    fun planRefusesLeftoverBackupsDirectoriesAndBlockedPaths() {
        File(game, "Data/extra.afa").writeText("patched by someone")
        File(game, "Data/extra.afa.vanilla.bak").writeText("leftover")
        assertEquals("Data/extra.afa", assertCode(BACKUP_EXISTS) { overlay.plan(source("Data/extra.afa" to "x")) }.detail)
        File(game, "Data/extra.afa.vanilla.bak").delete()

        File(game, "CHS.TBL").mkdir()
        assertEquals("CHS.TBL", assertCode(TARGET_IS_DIRECTORY) { overlay.plan(source("CHS.TBL" to "x")) }.detail)
        File(game, "CHS.TBL").delete()

        File(game, "New").writeText("a file where a folder should be")
        assertEquals("New/x.ald", assertCode(PATH_BLOCKED) { overlay.plan(source("New/x.ald" to "x")) }.detail)
    }

    @Test
    fun planRefusesAPathThatIsBothAFileAndAFolder() {
        // 同一个包里既有 CHS.TBL 又有 CHS.TBL/x.ald：写到一半必然失败，预演阶段就该拒绝
        assertEquals(
            "CHS.TBL",
            assertCode(TARGET_IS_DIRECTORY) { overlay.plan(source("CHS.TBL" to "tbl", "CHS.TBL/x.ald" to "x")) }.detail,
        )
        assertEquals(
            "CHS.TBL",
            assertCode(TARGET_IS_DIRECTORY) { overlay.plan(source("CHS.TBL/x.ald" to "x", "CHS.TBL" to "tbl")) }.detail,
        )
        assertFalse(File(game, "CHS.TBL").exists())
    }

    @Test
    fun planRefusesUnsafeAndRepeatedPaths() {
        assertCode(UNSAFE_PATH) { overlay.plan(source("../x.afa" to "x")) }
        assertCode(ARCHIVE_INVALID) { overlay.plan(source("CHS.TBL" to "a", "chs.tbl" to "b")) }
    }

    @Test
    fun aFailedInstallRollsBackEverything() {
        val before = snapshot()
        val source = GamePatchSource(
            "patch.zip",
            listOf(
                entry("Data/CG.afa", "patched"),
                entry("Rance10.ain", "patched ain"),
                GamePatchFileEntry("CHS.TBL", 3) { throw IOException("disk gone") },
                entry("New/x.ald", "xxx"),
            ),
            0,
        )

        assertCode(IO) { overlay.install(overlay.plan(source)) }

        assertEquals(before, snapshot())
        assertNull(GamePatchLedgerCodec.read(ledgerFile))
    }

    @Test
    fun anEntryThatWritesMoreThanItDeclaredStopsImmediately() {
        val before = snapshot()
        // 压缩包可以谎报一个小体积再解出更多字节，写到一半就要停
        val source = GamePatchSource("patch.zip", listOf(GamePatchFileEntry("CHS.TBL", 3) { "0123456789".byteInputStream() }), 0)

        assertCode(ARCHIVE_INVALID) { overlay.install(overlay.plan(source)) }

        assertEquals(before, snapshot())
        assertNull(GamePatchLedgerCodec.read(ledgerFile))
    }

    @Test
    fun aStaleJournalEntryForANewFileDoesNotStopItFromBeingRemoved() {
        overlay.install(overlay.plan(source("CHS.TBL" to "tbl")))
        // 日志是上一轮留下的：这条路在当前记录里是「新增文件」，不能按「原文件已续做」跳过
        File(game, GamePatchPaths.JOURNAL_FILE).writeText("CHS.TBL\n")
        val record = GamePatchLedgerCodec.read(ledgerFile)!!
        GamePatchLedgerCodec.write(ledgerFile, record.copy(state = GamePatchState.REMOVING))

        val overview = overlay.open()

        assertTrue(overview.recovered)
        assertFalse(File(game, "CHS.TBL").exists())
        assertNull(GamePatchLedgerCodec.read(ledgerFile))
    }

    @Test
    fun aShortReadRollsBackTheInstall() {
        val before = snapshot()
        val source = GamePatchSource("patch.zip", listOf(GamePatchFileEntry("Data/CG.afa", 99) { "patched".byteInputStream() }), 0)

        assertCode(ARCHIVE_INVALID) { overlay.install(overlay.plan(source)) }

        assertEquals(before, snapshot())
    }

    @Test
    fun aCancelledInstallRollsBackWhatWasAlreadyWritten() {
        val before = snapshot()
        var checks = 0

        try {
            overlay.install(
                overlay.plan(source("Data/CG.afa" to "patched", "Rance10.ain" to "patched ain", "CHS.TBL" to "tbl")),
                isCancelled = { ++checks > 1 },
            )
            fail("expected cancellation")
        } catch (expected: CancellationException) {
            // 取消原样向上传播，已写的文件先回滚完
        }

        assertEquals(before, snapshot())
        assertNull(GamePatchLedgerCodec.read(ledgerFile))
    }

    @Test
    fun anInterruptedInstallIsRolledBackWhenThePageOpens() {
        val before = snapshot()
        writeLedger(
            GamePatchState.INSTALLING,
            listOf(GamePatchFile("Data/CG.afa", true, 7), GamePatchFile("Rance10.ain", true, 11), GamePatchFile("CHS.TBL", false, 3)),
            createdDirs = emptyList(),
        )
        File(game, "Data/CG.afa.vanilla.bak").writeText("original cg")
        File(game, "Data/CG.afa").writeText("patched")
        File(game, "Data/.tyranor-patch-1.tyranor.tmp").writeText("half written")

        val overview = overlay.open()

        assertTrue(overview.recovered)
        assertNull(overview.record)
        assertNull(overview.recoveryError)
        assertEquals(before, snapshot())
    }

    @Test
    fun anInterruptedUninstallIsFinishedWhenThePageOpens() {
        val before = snapshot()
        writeLedger(
            GamePatchState.REMOVING,
            listOf(GamePatchFile("Data/CG.afa", true, 7), GamePatchFile("CHS.TBL", false, 3)),
            createdDirs = emptyList(),
        )
        // 上次停在「补丁文件已删、备份还没改回原名」之后
        File(game, "Data/CG.afa.vanilla.bak").writeText("original cg")
        File(game, "CHS.TBL").writeText("tbl")
        File(game, GamePatchPaths.JOURNAL_FILE).writeText("Data/CG.afa\n")

        val overview = overlay.open()

        assertTrue(overview.recovered)
        assertNull(overview.record)
        assertNull(overview.recoveryError)
        assertEquals(before, snapshot())
    }

    @Test
    fun aTwiceInterruptedUninstallStillFinishes() {
        val before = snapshot()
        overlay.install(overlay.plan(source("Data/CG.afa" to "patched", "Rance10.ain" to "ain", "CHS.TBL" to "tbl")))
        // 第一次卸载：记下第一个文件后被打断
        val record = GamePatchLedgerCodec.read(ledgerFile)!!
        GamePatchLedgerCodec.write(ledgerFile, record.copy(state = GamePatchState.REMOVING))
        File(game, GamePatchPaths.JOURNAL_FILE).writeText("Data/CG.afa\n")
        // 第一次恢复把 CG.afa 还原完，然后再次被打断
        File(game, "Data/CG.afa.vanilla.bak").renameTo(File(game, "Data/CG.afa"))

        // 第二次恢复必须还能继续：日志里那一条不能被清掉
        val overview = overlay.open()

        assertTrue(overview.recovered)
        assertNull(overview.recoveryError)
        assertNull(overview.record)
        assertEquals(before, snapshot())
    }

    @Test
    fun installRefusesWhenANewTargetTurnsIntoAFolderAfterThePreview() {
        val plan = overlay.plan(source("CHS.TBL" to "tbl"))
        // 确认弹窗停留期间，待写入的位置被建成了文件夹
        File(game, "CHS.TBL").mkdir()

        assertCode(TARGET_IS_DIRECTORY) { overlay.install(plan) }
        assertTrue(File(game, "CHS.TBL").isDirectory)
        assertNull(GamePatchLedgerCodec.read(ledgerFile))
    }

    @Test
    fun installRefusesWhenANewTargetAppearedAfterThePreview() {
        val plan = overlay.plan(source("CHS.TBL" to "tbl"))
        // 预演时不存在、确认期间被别的程序写入：再装就会无备份地把它覆盖掉
        File(game, "CHS.TBL").writeText("user data")

        assertEquals("CHS.TBL", assertCode(PATCH_CONFLICT) { overlay.install(plan) }.detail)
        assertEquals("user data", File(game, "CHS.TBL").readText())
        assertFalse(File(game, "CHS.TBL.vanilla.bak").exists())
    }

    @Test
    fun anUninstallThatCannotFinishBlocksNewOperationsUntilForgotten() {
        writeLedger(
            GamePatchState.REMOVING,
            listOf(GamePatchFile("Data/CG.afa", true, 7)),
            createdDirs = emptyList(),
        )

        val overview = overlay.open()

        assertFalse(overview.recovered)
        assertEquals(BACKUP_MISSING, overview.recoveryError!!.code)
        val blocked = assertCode(RECOVERY_FAILED) { overlay.plan(source("CHS.TBL" to "a")) }
        assertEquals("BACKUP_MISSING", blocked.related)
        assertCode(RECOVERY_FAILED) { overlay.uninstall() }
        // 收不了尾的时候游戏文件保持现状
        assertEquals("original cg", File(game, "Data/CG.afa").readText())

        overlay.forget()
        assertNull(overlay.open().record)
    }

    @Test
    fun uninstallRefusesToStartWhenABackupIsMissing() {
        overlay.install(overlay.plan(source("Data/CG.afa" to "patched", "CHS.TBL" to "tbl")))
        File(game, "Data/CG.afa.vanilla.bak").delete()

        assertEquals("Data/CG.afa", assertCode(BACKUP_MISSING) { overlay.uninstall() }.detail)
        // 游戏目录没动过，补丁照常可用
        assertEquals("patched", File(game, "Data/CG.afa").readText())
        assertTrue(File(game, "CHS.TBL").isFile)
        assertEquals(GamePatchState.INSTALLED, GamePatchLedgerCodec.read(ledgerFile)!!.state)
        assertFalse(File(game, GamePatchPaths.JOURNAL_FILE).exists())

        overlay.forget()
        assertNull(GamePatchLedgerCodec.read(ledgerFile))
        assertEquals("patched", File(game, "Data/CG.afa").readText())
    }

    @Test
    fun uninstallRefusesToStartWhenATargetBecameAFolder() {
        overlay.install(overlay.plan(source("Data/CG.afa" to "patched", "CHS.TBL" to "tbl")))
        File(game, "CHS.TBL").delete()
        File(game, "CHS.TBL").mkdir()

        assertEquals("CHS.TBL", assertCode(TARGET_IS_DIRECTORY) { overlay.uninstall() }.detail)
        assertEquals("patched", File(game, "Data/CG.afa").readText())
        assertEquals(GamePatchState.INSTALLED, GamePatchLedgerCodec.read(ledgerFile)!!.state)

        File(game, "CHS.TBL").delete()
        overlay.uninstall()
        assertEquals("original cg", File(game, "Data/CG.afa").readText())
    }

    @Test
    fun uninstallNeverDeletesAFolderTheUserPutThere() {
        overlay.install(overlay.plan(source("CHS.TBL" to "tbl")))
        File(game, "CHS.TBL").delete()
        File(game, "CHS.TBL").mkdirs()
        File(game, "CHS.TBL/keep.txt").writeText("user data")

        assertCode(TARGET_IS_DIRECTORY) { overlay.uninstall() }
        // 用户放进来的东西原样保留
        assertEquals("user data", File(game, "CHS.TBL/keep.txt").readText())
    }

    @Test
    fun aLedgerWrittenByAliceHubCanBeRemoved() {
        ledgerFile.writeText(
            """{"files":[{"path":"CHS.TBL","original":false},{"path":"New/x.ald","original":false}],""" +
                """"version":"Local archive","id":7,"base":3}""",
        )
        File(game, "New").mkdirs()
        File(game, "New/x.ald").writeText("x")
        File(game, "CHS.TBL").writeText("tbl")

        val removed = overlay.uninstall()

        assertEquals("Local archive", removed.name)
        assertEquals(7, removed.id)
        assertFalse(File(game, "CHS.TBL").exists())
        assertFalse(File(game, "New").exists())
        assertFalse(ledgerFile.exists())
    }

    @Test
    fun anUnreadableLedgerIsReportedAndBlocksOperationsUntilForgotten() {
        ledgerFile.writeText("not json")

        assertCode(LEDGER_CORRUPT) { overlay.open() }
        assertCode(LEDGER_CORRUPT) { overlay.plan(source("CHS.TBL" to "a")) }
        assertCode(LEDGER_CORRUPT) { overlay.uninstall() }

        overlay.forget()
        assertNull(overlay.open().record)
    }

    @Test
    fun openingACleanGameReportsNothingToDo() {
        val overview = overlay.open()

        assertNull(overview.record)
        assertFalse(overview.recovered)
        assertNull(overview.recoveryError)
    }

    @Test
    fun progressCountsEveryFile() {
        val install = ArrayList<Int>()
        overlay.install(
            overlay.plan(source("Data/CG.afa" to "patched", "CHS.TBL" to "tbl")),
            onProgress = { done, total -> install += done * 100 + total },
        )
        assertEquals(listOf(102, 202), install)

        val removal = ArrayList<Int>()
        overlay.uninstall(onProgress = { done, total -> removal += done * 100 + total })
        assertEquals(listOf(102, 202), removal)
    }

    private fun writeLedger(state: GamePatchState, files: List<GamePatchFile>, createdDirs: List<String>?) {
        GamePatchLedgerCodec.write(
            ledgerFile,
            GamePatchRecord(
                name = "patch.zip",
                version = "patch.zip",
                id = 0,
                base = 0,
                installedAt = 1L,
                state = state,
                files = files,
                createdDirs = createdDirs,
                totalBytes = 0,
            ),
        )
    }

    private fun source(vararg files: Pair<String, String>) = GamePatchSource(
        "patch.zip",
        files.map { (path, text) -> entry(path, text) },
        0,
    )

    private fun entry(path: String, text: String) = GamePatchFileEntry(path, text.length.toLong()) { text.byteInputStream() }

    /** 游戏目录的全部内容：相对路径 → 每个字节的十进制串（字节数组本身按引用比较，不能直接断言）。 */
    private fun snapshot(): Map<String, String> = game.walkTopDown().filter { it.isFile }
        .associateBy { game.toPath().relativize(it.toPath()).joinToString("/") }
        .mapValues { (_, file) -> file.readBytes().joinToString(",") { byte -> (byte.toInt() and 0xFF).toString() } }

    private fun assertCode(code: GamePatchErrorCode, block: () -> Unit): GamePatchException {
        val failure = assertThrows(GamePatchException::class.java, block)
        assertEquals(code, failure.code)
        return failure
    }
}
