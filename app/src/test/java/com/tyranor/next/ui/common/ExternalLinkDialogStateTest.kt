package com.tyranor.next.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalLinkDialogStateTest {
    private val artemis = ExternalLinkEntry(
        title = "Artemis Game List",
        iconRes = 42,
        url = "https://vndb.org/r?f=fwArtemis_0Engine-",
    )
    private val age = ExternalLinkEntry(
        title = "AGE Game List",
        iconRes = 43,
        url = "https://vndb.org/r?f=fwARCGameEngine-",
    )

    @Test
    fun showingReplacesTheRequestAndAdvancesTheSequence() {
        val state = ExternalLinkDialogState()
        assertNull(state.request)

        state.show("Artemis", artemis)
        assertEquals(ExternalLinkRequest("Artemis", artemis), state.request)
        val firstSequence = state.seq

        state.show("AGE", age)
        assertEquals(ExternalLinkRequest("AGE", age), state.request)
        assertEquals(firstSequence + 1, state.seq)
    }

    @Test
    fun aLateCloseFromAPreviousDialogDoesNotDismissTheNewOne() {
        val state = ExternalLinkDialogState()
        state.show("Artemis", artemis)
        val artemisSequence = state.seq
        state.show("AGE", age)

        // 上一个弹窗退场结束时才交付的关闭回调
        state.dismiss(artemisSequence)
        assertEquals(ExternalLinkRequest("AGE", age), state.request)

        state.dismiss(state.seq)
        assertNull(state.request)
    }

    @Test
    fun anOpenedLinkClosesTheDialog() {
        val state = ExternalLinkDialogState()
        state.show("Artemis", artemis)

        state.onOpenFinished(state.seq, opened = true)

        assertNull(state.request)
    }

    @Test
    fun aFailedOpenKeepsTheDialogAndRearmsItForRetry() {
        val state = ExternalLinkDialogState()
        state.show("Artemis", artemis)
        val shownWith = state.seq

        state.onOpenFinished(shownWith, opened = false)

        // 内容保留、编号前进：host 按 key(编号) 换一个全新实例，重新播放入场
        assertEquals(ExternalLinkRequest("Artemis", artemis), state.request)
        assertEquals(shownWith + 1, state.seq)
    }

    @Test
    fun finishingAnOpenForAPreviousDialogLeavesTheNewOneAlone() {
        val state = ExternalLinkDialogState()
        state.show("Artemis", artemis)
        val artemisSequence = state.seq
        state.show("AGE", age)

        state.onOpenFinished(artemisSequence, opened = true)

        assertEquals(ExternalLinkRequest("AGE", age), state.request)
    }
}
