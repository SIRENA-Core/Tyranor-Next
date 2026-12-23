package com.tyranor.next.core.game.launch

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.core.engine.LaunchContract
import com.core.fvp.FvpLaunchContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the actual Android extras independently of Activity startup and rfvp loading. */
@RunWith(AndroidJUnit4::class)
class BuiltinFvpContractDeviceTest {
    @Test
    fun oldDirectoryAliasesUseTheFirstNonEmptyValueWithoutRewritingIt() {
        val intent = Intent()
            .putExtra("path", "  original  ")
            .putExtra("gamePath", "second")
            .putExtra("projectRoot", "third")
            .putExtra("gamedir", "fourth")
        assertEquals("  original  ", FvpLaunchContract.readStartup(intent)?.gameRoot)
        intent.putExtra("path", "\u0000\t ")
        assertEquals("second", FvpLaunchContract.readStartup(intent)?.gameRoot)
        intent.removeExtra("gamePath")
        assertEquals("third", FvpLaunchContract.readStartup(intent)?.gameRoot)
        intent.putExtra("projectRoot", "")
        assertEquals("fourth", FvpLaunchContract.readStartup(intent)?.gameRoot)
        intent.removeExtra("gamedir")
        assertNull(FvpLaunchContract.readStartup(intent))
        assertNull(FvpLaunchContract.readStartup(Intent()))
    }

    @Test
    fun legacyPayloadDefaultsAndExplicitFalseRemainIndependent() {
        val intent = Intent().putExtra("path", "fixture")
        assertNull(requireNotNull(FvpLaunchContract.readStartup(intent)).nls)
        assertNull(FvpLaunchContract.readFontPath(intent))
        val defaults = FvpLaunchContract.readTextOptions(intent)
        assertTrue(defaults.systemFont)
        assertTrue(defaults.textHidpi)
        intent.putExtra("fvp_text_hidpi", false)
        val noHidpi = FvpLaunchContract.readTextOptions(intent)
        assertTrue(noHidpi.systemFont)
        assertFalse(noHidpi.textHidpi)
        intent.putExtra("fvp_system_font", false)
        assertFalse(FvpLaunchContract.readTextOptions(intent).systemFont)
    }

    @Test
    fun legacyPathsUseJavaTrimRules() {
        val intent = Intent().putExtra("path", "\u3000").putExtra("gamePath", "fallback")
        assertEquals("\u3000", FvpLaunchContract.readStartup(intent)?.gameRoot)
        intent.putExtra("fvp_font_path", "\t\u3000font.ttf\u3000  ")
        assertEquals("\u3000font.ttf\u3000", FvpLaunchContract.readFontPath(intent))
        intent.putExtra("fvp_font_path", "\u0000\r\n ")
        assertNull(FvpLaunchContract.readFontPath(intent))
    }

    @Test
    fun writePreservesAliasesExplicitOverridesAndUnrelatedExtras() {
        val intent = Intent().putExtra("unrelated", true)
        assertSame(intent, write(intent, " font.ttf "))
        for (alias in listOf("path", "gamePath", "projectRoot", "gamedir")) {
            assertEquals(alias, "fixture", intent.getStringExtra(alias))
        }
        assertEquals("fixture-uri", intent.getStringExtra("rootUri"))
        assertEquals("entry", intent.getStringExtra("launchTarget"))
        assertEquals("internal.fvp", intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertEquals("gbk", intent.getStringExtra("fvp_nls"))
        assertEquals("gbk", FvpLaunchContract.readStartup(intent)?.nls)
        assertFalse(intent.getBooleanExtra("fvp_system_font", true))
        assertTrue(intent.getBooleanExtra("fvp_text_hidpi", false))
        assertEquals(" font.ttf ", intent.getStringExtra("fvp_font_path"))
        assertEquals("font.ttf", FvpLaunchContract.readFontPath(intent))
        assertTrue(intent.getBooleanExtra("unrelated", false))
    }

    @Test
    fun emptyFontOverrideOmitsTheExtraEvenAfterAPreviousChoice() {
        for (blank in listOf("", "   ", "\u3000")) {
            val intent = write(Intent(), "previous.ttf")
            write(intent, blank)
            assertFalse(intent.hasExtra("fvp_font_path"))
            assertNull(FvpLaunchContract.readFontPath(intent))
        }
    }

    private fun write(intent: Intent, font: String): Intent = FvpLaunchContract.write(
        intent = intent,
        path = "fixture",
        rootUri = "fixture-uri",
        launchTarget = "entry",
        nls = "gbk",
        systemFont = false,
        textHidpi = true,
        fontPath = font,
    )
}
