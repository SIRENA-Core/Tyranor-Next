package com.tyranor.next.core.game.storage

import com.tyranor.next.core.settings.PerGameSettingsStore.F_DEFAULT_FONT
import com.tyranor.next.core.settings.PerGameSettingsStore.F_LEGACY_MIGRATED
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 游戏档案对「有没有单游戏设置」的判断。 */
class GameOverrideEffectiveSettingsTest {
    @Test
    fun emptyObjectAndMigrationMarkerAreNotSettings() {
        assertNull(GameOverridesRepository.effectiveSettings(JSONObject()))
        assertNull(GameOverridesRepository.effectiveSettings(JSONObject().put(F_LEGACY_MIGRATED, true)))
        val record = JSONObject().put(F_DEFAULT_FONT, "a").put(F_LEGACY_MIGRATED, true)
        assertEquals(1, GameOverridesRepository.effectiveSettings(record)!!.length())
        assertTrue("不得改动传入的对象", record.has(F_LEGACY_MIGRATED))
    }
}
