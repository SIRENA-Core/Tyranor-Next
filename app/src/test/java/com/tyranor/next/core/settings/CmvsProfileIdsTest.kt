package com.tyranor.next.core.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class CmvsProfileIdsTest {
    @Test
    fun oldSelectionsStillLaunchTheBoxEditions() {
        assertEquals("miharu_arumibako", CmvsProfileIds.fromStored("miharu"))
        assertEquals("aruto_arumibako", CmvsProfileIds.fromStored("aruto"))
    }

    @Test
    fun currentEditionsAndAutomaticSelectionRoundTrip() {
        for (id in listOf(null, "miharu", "miharu_arumibako", "aruto_arumibako", "kunado")) {
            assertEquals(id, CmvsProfileIds.fromStored(CmvsProfileIds.toStored(id)))
        }
    }
}
