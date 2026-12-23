package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.settings.EngineSettingsStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OnsLaunchArgsTest {
    private val saveDir = File("/saves/demo")
    private val path = "/games/demo"
    private val font = "$path/default.ttf"

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun eachLaunchUsesItsOwnSingleStorageLookupForArgumentsAndDirectoryCreation() {
        val external = temp.newFolder("external")
        val internalRoot = temp.newFolder("internal")
        var lookups = 0
        val storage = { if (lookups++ % 2 == 0) external else internalRoot }
        val ons = EngineSettingsStore.Ons(scopedSaveDir = true)
        val first = OnsLaunch(path, ons, storage)
        val second = OnsLaunch(path, ons, storage)
        val firstDir = File(external, "save/demo")
        val secondDir = File(internalRoot, "save/demo")
        assertEquals(firstDir.absolutePath, first.args().last())
        assertEquals(secondDir.absolutePath, second.args().last())
        assertFalse(firstDir.exists())
        assertFalse(secondDir.exists())

        assertTrue(second.ensureSaveDir { error("Unexpected SAF fallback") })
        assertTrue(secondDir.isDirectory)
        assertFalse(firstDir.exists())
        assertTrue(first.ensureSaveDir { error("Unexpected SAF fallback") })
        assertTrue(firstDir.isDirectory)
        assertEquals(2, lookups)
    }

    @Test
    fun laterSettingsChangesCannotRedirectAnExistingRequestToSaf() {
        val root = temp.newFolder("blocked")
        File(root, "save").writeText("not a directory")
        val options = EngineSettingsStore.Ons(scopedSaveDir = true, encoding = "gbk")
        val launch = OnsLaunch(path, options) { root }
        options.scopedSaveDir = false
        options.encoding = "utf8"
        assertTrue("--enc:gbk" in launch.args())
        assertFalse(launch.ensureSaveDir { error("Scoped save must not use SAF") })
    }

    @Test
    fun onlyGameLocalSavesTrySafWhenDirectoryCreationFails() {
        val game = temp.newFolder("game")
        val blocked = File(game, "save").apply { writeText("existing file") }
        val local = OnsLaunch(game.path, EngineSettingsStore.Ons(scopedSaveDir = false)) {
            error("Local saves must not query app storage")
        }
        val attempted = mutableListOf<String>()
        assertFalse(local.ensureSaveDir { attempted += it; false })
        assertEquals(listOf(blocked.absolutePath), attempted)
        assertEquals(blocked.absolutePath, local.args().last())
        assertEquals("existing file", blocked.readText())

        val scoped = OnsLaunch(path, EngineSettingsStore.Ons(scopedSaveDir = true)) { game }
        assertFalse(scoped.ensureSaveDir { error("Scoped saves must not use SAF") })
        assertEquals(File(blocked, "demo").absolutePath, scoped.args().last())
    }

    @Test
    fun defaultArgsMatchLegacyOrdering() {
        assertEquals(
            listOf(
                "--root", path,
                "--font", font,
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
            ),
            buildOnsArgs(path, EngineSettingsStore.Ons(), saveDir),
        )
    }

    @Test
    fun trailingSlashPathUsesSingleSeparatorInFontPath() {
        val slashPath = "$path/"
        assertEquals(
            listOf(
                "--root", slashPath,
                "--font", font,
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
            ),
            buildOnsArgs(slashPath, EngineSettingsStore.Ons(), saveDir),
        )
    }

    @Test
    fun stretchFullAndDisableVideoControlIndependentSwitches() {
        val stretched = buildOnsArgs(path, EngineSettingsStore.Ons(stretchFull = true), saveDir)
        assertTrue(stretched.contains("--fullscreen2"))
        assertFalse(stretched.contains("--fullscreen"))

        val noVideo = buildOnsArgs(path, EngineSettingsStore.Ons(disableVideo = true), saveDir)
        assertEquals(
            listOf(
                "--root", path,
                "--font", font,
                "--fullscreen",
                "--no-video",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
            ),
            noVideo,
        )

        val both = buildOnsArgs(
            path,
            EngineSettingsStore.Ons(stretchFull = true, disableVideo = true),
            saveDir,
        )
        assertTrue(both.indexOf("--fullscreen2") < both.indexOf("--no-video"))
        assertTrue(both.indexOf("--no-video") < both.indexOf("--enc:gbk"))
    }

    @Test
    fun encodingIsNormalizedBeforeWritingArgument() {
        val cases = mapOf(
            "UTF-8" to "utf8",
            "utf8" to "utf8",
            "SJIS" to "sjis",
            "shift-jis" to "sjis",
            " shift_jis " to "sjis",
            "gbk" to "gbk",
            " GBK " to "gbk",
            "euc-jp" to "gbk",
            "" to "gbk",
            "   " to "gbk",
        )
        for ((input, expected) in cases) {
            val args = buildOnsArgs(path, EngineSettingsStore.Ons(encoding = input), saveDir)
            assertEquals("encoding=[$input]", "--enc:$expected", args.single { it.startsWith("--enc:") })
        }
    }

    @Test
    fun sharpnessSwitchAppendsValueAfterSaveDirectory() {
        val off = buildOnsArgs(path, EngineSettingsStore.Ons(sharpness = false, sharpnessValue = "4.5"), saveDir)
        assertFalse(off.contains("--sharpness"))
        assertEquals(saveDir.absolutePath, off.last())

        val on = buildOnsArgs(path, EngineSettingsStore.Ons(sharpness = true, sharpnessValue = " 4.5 "), saveDir)
        assertEquals(
            listOf(
                "--root", path,
                "--font", font,
                "--fullscreen",
                "--enc:gbk",
                "--save-dir", saveDir.absolutePath,
                "--sharpness", "4.5",
            ),
            on,
        )
    }

    @Test
    fun combinedOptionsKeepExactArgumentOrder() {
        val slashPath = "$path/"
        val ons = EngineSettingsStore.Ons(
            scopedSaveDir = false,
            stretchFull = true,
            ignoreCutout = false,
            disableVideo = true,
            sharpness = true,
            sharpnessValue = " 3.5 ",
            encoding = " UTF-8 ",
        )
        assertEquals(
            listOf(
                "--root", slashPath,
                "--font", font,
                "--fullscreen2",
                "--no-video",
                "--enc:utf8",
                "--save-dir", saveDir.absolutePath,
                "--sharpness", "3.5",
            ),
            buildOnsArgs(slashPath, ons, saveDir),
        )
    }

    @Test
    fun safeSharpnessValueKeepsLegacyBoundsAndFallback() {
        val cases = mapOf(
            "0.1" to "0.1",
            "10.0" to "10.0",
            "10" to "10",
            "2" to "2",
            " 2.5 " to "2.5",
            "" to "2",
            "   " to "2",
            "abc" to "2",
            "0.09" to "2",
            "10.01" to "2",
            "-1" to "2",
            "NaN" to "2",
            "Infinity" to "2",
            "-Infinity" to "2",
        )
        for ((input, expected) in cases) {
            assertEquals("value=[$input]", expected, safeSharpnessValue(input))
        }

        val invalid = buildOnsArgs(path, EngineSettingsStore.Ons(sharpness = true, sharpnessValue = "99"), saveDir)
        assertEquals(listOf("--sharpness", "2"), invalid.takeLast(2))
    }
}
