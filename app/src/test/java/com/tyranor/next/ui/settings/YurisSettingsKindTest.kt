package com.tyranor.next.ui.settings

import com.tyranor.next.core.engine.EngineType
import org.junit.Assert.assertEquals
import org.junit.Test

class YurisSettingsKindTest {
    @Test
    fun yurisEngineHasItsOwnGlobalSettingsPage() {
        assertEquals(EngineSettingsKind.YURIS, engineSettingsKindOf(EngineType.YURIS))
    }

    @Test
    fun onlyCatSystemUsesWinlator() {
        assertEquals(EngineSettingsKind.WINLATOR, engineSettingsKindOf(EngineType.CATSYSTEM2))
        assertEquals(listOf(EngineType.CATSYSTEM2), EngineType.entries.filter { engineSettingsKindOf(it) == EngineSettingsKind.WINLATOR })
    }
}
