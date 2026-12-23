package com.tyranor.next.core.game.launch

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.core.engine.LaunchContract
import com.core.sena.SenaLaunchContract
import com.core.sena.SenaLaunchContract.Args
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BuiltinSenaContractDeviceTest {
    @Test
    fun writerPreservesBothPathKeysAndExplicitFalseValues() {
        val intent = Intent()
        val written = SenaLaunchContract.write(
            intent, "/game", "content://library/game", "target", "gbk", "cn",
            integerScale = false, debug = false,
        )
        assertSame(intent, written)
        assertEquals("/game", intent.getStringExtra(LaunchContract.PATH))
        assertEquals("/game", intent.getStringExtra(LaunchContract.GAME_PATH))
        assertEquals("target", intent.getStringExtra(LaunchContract.LAUNCH_TARGET))
        assertEquals(LaunchContract.LAUNCH_MODE_SOFTPAL, intent.getStringExtra(LaunchContract.LAUNCH_MODE))
        assertFalse(intent.getBooleanExtra(LaunchContract.EXTRA_SENA_INTEGER_SCALE, true))
        assertFalse(intent.getBooleanExtra(LaunchContract.EXTRA_SENA_DEBUG, true))
        val args = Args(intent)
        assertTrue(args.isSoftPal)
        assertEquals("content://library/game", args.inputProfileId("/game"))
        assertEquals("gbk", args.nls)
        assertEquals("cn", args.lang)
    }

    @Test
    fun legacyGamePathUsesDefaultsForMissingAndEmptyOptions() {
        val intent = Intent()
            .putExtra(LaunchContract.GAME_PATH, "/legacy")
            .putExtra(LaunchContract.EXTRA_SENA_LANG, "")
            .putExtra(LaunchContract.ROOT_URI, "")
        val args = Args(intent)
        assertEquals("/legacy", args.gameRoot)
        assertEquals("/legacy", args.inputProfileId("/legacy"))
        assertEquals("sjis", args.nls)
        assertEquals("jp", args.lang)
        assertFalse(args.integerScale)
        assertFalse(args.debug)
    }

    @Test
    fun pathSelectionRemainsIndependentOfLaunchModeForSingleInstanceAdmission() {
        val intent = Intent()
            .putExtra(LaunchContract.PATH, "/first")
            .putExtra(LaunchContract.GAME_PATH, "/fallback")
            .putExtra(LaunchContract.EXTRA_SENA_INTEGER_SCALE, true)
            .putExtra(LaunchContract.EXTRA_SENA_DEBUG, true)
        val args = Args(intent)
        assertFalse(args.isSoftPal)
        assertEquals("/first", args.gameRoot)
        assertTrue(args.integerScale)
        assertTrue(args.debug)
        intent.putExtra(LaunchContract.LAUNCH_MODE, LaunchContract.LAUNCH_MODE_FVP)
        intent.putExtra(LaunchContract.PATH, "")
        assertFalse(Args(intent).isSoftPal)
        assertEquals("/fallback", Args(intent).gameRoot)
        assertNull(Args(Intent()).gameRoot)
    }
}
