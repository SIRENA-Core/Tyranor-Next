package com.tyranor.next.core.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.tyranor.next.core.engine.mkxp.MkxpManagedConfig
import com.tyranor.next.testing.InMemoryPreferencesContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MkxpSettingsMigrationTest {
    private val ctx = InMemoryPreferencesContext()

    @Test
    fun legacyRgssSettingsProjectIntoVerifiedMkxpKeys() {
        val prefs = ctx.getSharedPreferences("tyranor_prefs", 0)
        prefs.edit()
            .putBoolean(EngineSettingsStore.KEY_RPG_SMOOTH_SCALING, false)
            .putBoolean(EngineSettingsStore.KEY_RPG_VSYNC, true)
            .putBoolean(EngineSettingsStore.KEY_RPG_FRAME_SKIP, true)
            .putBoolean(EngineSettingsStore.KEY_RPG_PATH_CACHE, true)
            .putBoolean(EngineSettingsStore.KEY_RPG_DEBUG, true)
            .putString(EngineSettingsStore.KEY_RPG_CUSTOM_FONT, "/sdcard/JoiPlay/fonts/demo.ttf")
            .putString(EngineSettingsStore.KEY_RPG_WINDOW_SIZE, "800x600")
            .putString(EngineSettingsStore.KEY_RPG_FONT_SCALE, "1.50")
            .putBoolean(EngineSettingsStore.KEY_RPG_USE_RUBY18, false)
            .putBoolean(EngineSettingsStore.KEY_RPG_CHEATS, false)
            .putString(EngineSettingsStore.KEY_RPG_VERTICAL_SCREEN_ALIGN, "center")
            .putString(EngineSettingsStore.KEY_RPG_SPEED_UP, "3")
            .apply()

        // Before migration, read falls back to the legacy projection (no disk write).
        val before = EngineSettingsStore.loadMkxp(ctx)
        assertFalse(before.smoothScaling)
        assertTrue(before.vsync)
        assertTrue(before.frameSkip)
        assertTrue(before.pathCache)
        assertTrue(before.debug)
        assertEquals("/sdcard/JoiPlay/fonts/demo.ttf", before.customFont)
        assertEquals("800x600", before.windowSize)
        assertEquals("1.50", before.fontScale)
        assertFalse(EngineSettingsStore.isMkxpLegacyMigrated(ctx))
        assertFalse(prefs.contains(EngineSettingsStore.KEY_MKXP_SMOOTH_SCALING))

        assertTrue(EngineSettingsStore.migrateLegacyMkxp(ctx))
        assertTrue(EngineSettingsStore.isMkxpLegacyMigrated(ctx))
        assertEquals(false, prefs.getBoolean(EngineSettingsStore.KEY_MKXP_SMOOTH_SCALING, true))
        assertEquals(true, prefs.getBoolean(EngineSettingsStore.KEY_MKXP_VSYNC, false))
        assertEquals("800x600", prefs.getString(EngineSettingsStore.KEY_MKXP_WINDOW_SIZE, null))
        // Legacy keys are kept read-only, never deleted or rewritten.
        assertEquals(false, prefs.getBoolean(EngineSettingsStore.KEY_RPG_USE_RUBY18, true))
        assertEquals("center", prefs.getString(EngineSettingsStore.KEY_RPG_VERTICAL_SCREEN_ALIGN, null))
        // Unmapped old values are not migrated to unrelated new keys.
        assertFalse(prefs.contains("mkxp_use_ruby18"))
        assertFalse(prefs.contains("mkxp_cheats"))
    }

    @Test
    fun legacyDefaultWindowSizeMigratesToAutoFollowDevice() {
        val prefs = ctx.getSharedPreferences("tyranor_prefs", 0)
        prefs.edit().putString(EngineSettingsStore.KEY_RPG_WINDOW_SIZE, "640x480").apply()
        assertEquals("auto", EngineSettingsStore.loadMkxp(ctx).windowSize)
        assertTrue(EngineSettingsStore.migrateLegacyMkxp(ctx))
        assertEquals(
            EngineSettingsStore.RPG_WINDOW_SIZE_AUTO,
            prefs.getString(EngineSettingsStore.KEY_MKXP_WINDOW_SIZE, null),
        )
    }

    @Test
    fun wrongTypedLegacyKeysFallBackToDefaultsWithoutCrashing() {
        val prefs = ctx.getSharedPreferences("tyranor_prefs", 0)
        prefs.edit()
            .putString(EngineSettingsStore.KEY_RPG_SMOOTH_SCALING, "not-a-bool")
            .putBoolean(EngineSettingsStore.KEY_RPG_VSYNC, true)
            .putBoolean(EngineSettingsStore.KEY_RPG_CUSTOM_FONT, true)
            .apply()

        val loaded = EngineSettingsStore.loadMkxp(ctx)

        assertEquals(true, loaded.smoothScaling)
        assertEquals(true, loaded.vsync)
        assertEquals("", loaded.customFont)
        assertTrue(EngineSettingsStore.migrateLegacyMkxp(ctx))
        assertTrue(EngineSettingsStore.isMkxpLegacyMigrated(ctx))
    }

    @Test
    fun migrationNeverOverwritesExistingNewKeysAndCanRetryAfterFailure() {
        var fail = true
        val prefs = ctx.getSharedPreferences("tyranor_prefs", 0)
        prefs.edit()
            .putBoolean(EngineSettingsStore.KEY_RPG_SMOOTH_SCALING, false)
            .putBoolean(EngineSettingsStore.KEY_RPG_VSYNC, true)
            .putBoolean(EngineSettingsStore.KEY_MKXP_SMOOTH_SCALING, true)
            .apply()
        val failing = FailingCommitPreferences(prefs)
        val failingContext = object : ContextWrapper(ctx) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                if (fail) failing else prefs
        }
        assertFalse(EngineSettingsStore.migrateLegacyMkxp(failingContext))
        assertFalse(EngineSettingsStore.isMkxpLegacyMigrated(failingContext))
        assertFalse(prefs.contains(EngineSettingsStore.KEY_MKXP_VSYNC))
        fail = false
        assertTrue(EngineSettingsStore.migrateLegacyMkxp(failingContext))
        // Existing new key wins; missing new keys are filled from legacy.
        assertTrue(EngineSettingsStore.loadMkxp(failingContext).smoothScaling)
        assertEquals(true, prefs.getBoolean(EngineSettingsStore.KEY_MKXP_VSYNC, false))
    }

    @Test
    fun savingMkxpOnlyWritesNewKeysAndLeavesMvMzPreferencesUntouched() {
        val prefs = ctx.getSharedPreferences("tyranor_prefs", 0)
        prefs.edit()
            .putString(EngineSettingsStore.KEY_RPG_MV_ENGINE_VERSION, "v1")
            .putString(EngineSettingsStore.KEY_RPG_MZ_ENGINE_VERSION, "v1")
            .putBoolean(EngineSettingsStore.KEY_RPG_STEAM_COMPAT, true)
            .putBoolean(EngineSettingsStore.KEY_RPG_USE_RUBY18, false)
            .apply()
        val before = prefs.all.toMap()

        val saved = EngineSettingsStore.saveMkxp(ctx, EngineSettingsStore.Mkxp(vsync = true, windowSize = "1280x720"))

        assertEquals(true, saved.vsync)
        val after = prefs.all
        // MV/MZ keys are untouched.
        assertEquals(before[EngineSettingsStore.KEY_RPG_MV_ENGINE_VERSION], after[EngineSettingsStore.KEY_RPG_MV_ENGINE_VERSION])
        assertEquals(before[EngineSettingsStore.KEY_RPG_MZ_ENGINE_VERSION], after[EngineSettingsStore.KEY_RPG_MZ_ENGINE_VERSION])
        assertEquals(before[EngineSettingsStore.KEY_RPG_STEAM_COMPAT], after[EngineSettingsStore.KEY_RPG_STEAM_COMPAT])
        // Legacy keys remain.
        assertEquals(false, after[EngineSettingsStore.KEY_RPG_USE_RUBY18])
        // New keys written.
        assertEquals(true, after[EngineSettingsStore.KEY_MKXP_VSYNC])
        assertEquals("1280x720", after[EngineSettingsStore.KEY_MKXP_WINDOW_SIZE])
    }

    @Test
    fun mkxpOverrideReadsOnlyVerifiedKeysAndIgnoresLegacyOverrides() {
        val json = JSONObject()
            .put(PerGameSettingsStore.F_MKXP_VSYNC, true)
            .put(PerGameSettingsStore.F_MKXP_WINDOW_SIZE, "1280x720")
            .put(PerGameSettingsStore.F_MKXP_CUSTOM_FONT, "")
            .put(PerGameSettingsStore.F_RPG_USE_RUBY18, false)
            .put(PerGameSettingsStore.F_RPG_CHEATS, false)

        val override = PerGameSettingsStore.toMkxpOverride(json)

        assertEquals(true, override?.vsync)
        assertEquals("1280x720", override?.windowSize)
        assertEquals("", override?.customFont)
        assertNull(override?.smoothScaling)
        assertNull(PerGameSettingsStore.toMkxpOverride(JSONObject()))
        assertNull(
            PerGameSettingsStore.toMkxpOverride(
                JSONObject().put(PerGameSettingsStore.F_MKXP_VSYNC, JSONObject.NULL),
            ),
        )
    }

    @Test
    fun mergeMkxpRejectsIllegalWhitelistValuesAndKeepsExplicitEmptyFont() {
        val global = EngineSettingsStore.Mkxp(windowSize = "800x600", fontScale = "1.00", customFont = "/global.ttf")
        val merged = EffectiveEngineSettings.mergeMkxp(
            global,
            MkxpOverride(windowSize = "bogus", fontScale = "", customFont = ""),
        )
        assertEquals("800x600", merged.windowSize)
        assertEquals("1.00", merged.fontScale)
        assertEquals("", merged.customFont)
    }

    @Test
    fun managedConfigUsesNewMkxpSettings() {
        val json = JSONObject(MkxpManagedConfig.from(EngineSettingsStore.Mkxp(vsync = true, debug = true, windowSize = "800x600")))
        assertTrue(json.getBoolean("vsync"))
        assertTrue(json.getBoolean("debugMode"))
        assertEquals(800, json.getInt("defScreenW"))
        assertEquals(600, json.getInt("defScreenH"))
        assertFalse(json.has("useRuby18"))
    }

    private class FailingCommitPreferences(private val delegate: SharedPreferences) :
        SharedPreferences by delegate {
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String, value: String?) = this
            override fun putStringSet(key: String, values: MutableSet<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun putBoolean(key: String, value: Boolean) = this
            override fun remove(key: String) = this
            override fun clear() = this
            override fun commit(): Boolean = false
            override fun apply() {}
        }
    }
}
