package com.tyranor.next.core.engine.builtin

import com.tyranor.next.core.game.save.sync.SAVE_DIRECTORY_KEY_PREFIX
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Xs4LegacyImportEligibilityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun importRequiresManagedFlagAndMatchingCanonicalDirectoryKey() {
        val saveDir = temporary.newFolder("save")
        val key = SAVE_DIRECTORY_KEY_PREFIX + saveDir.canonicalPath

        assertTrue(isXs4LegacyImportEligible(true, key, saveDir))
        assertFalse(isXs4LegacyImportEligible(false, key, saveDir))
        assertFalse(isXs4LegacyImportEligible(true, null, saveDir))
        assertFalse(isXs4LegacyImportEligible(true, "other-key", saveDir))
        assertFalse(isXs4LegacyImportEligible(true, SAVE_DIRECTORY_KEY_PREFIX + saveDir.absolutePath + "/../other", saveDir))
        assertFalse(isXs4LegacyImportEligible(true, key, temporary.newFolder("other")))
    }
}
