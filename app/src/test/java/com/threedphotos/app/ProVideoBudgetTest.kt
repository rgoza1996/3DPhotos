package com.threedphotos.app

import com.threedphotos.app.feature.capture.budgetFramePathsAcrossClips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProVideoBudgetTest {

    @Test fun singleClipSevenFramesReturnsMoreThanOneCappedAtBudget() {
        val frames = (1..7).map { "frame_$it.jpg" }
        val result = budgetFramePathsAcrossClips(listOf(frames), 12)
        assertTrue("expected more than one frame for 7-frame clip, got ${result.size}", result.size > 1)
        assertTrue("expected at most 12 budgeted frames, got ${result.size}", result.size <= 12)
    }

    @Test fun singleClipSevenFramesDoesNotExceedAvailableFrames() {
        val frames = (1..7).map { "frame_$it.jpg" }
        val result = budgetFramePathsAcrossClips(listOf(frames), 12)
        assertEquals(frames, result)
    }

    @Test fun emptyClipsReturnEmpty() {
        assertEquals(emptyList<String>(), budgetFramePathsAcrossClips(emptyList(), 12))
    }

    @Test fun singleClipBudgetOneReturnsMiddleFrame() {
        val frames = (1..7).map { "frame_$it.jpg" }
        val result = budgetFramePathsAcrossClips(listOf(frames), 1)
        assertEquals(listOf("frame_4.jpg"), result)
    }

    @Test fun twoClipsShareBudget() {
        val clipA = (1..7).map { "a_frame_$it.jpg" }
        val clipB = (1..7).map { "b_frame_$it.jpg" }
        val result = budgetFramePathsAcrossClips(listOf(clipA, clipB), 12)
        assertTrue("two clips should yield more than one frame total, got ${result.size}", result.size > 1)
        assertTrue(result.size <= 12)
        assertTrue(result.any { it.startsWith("a_") })
        assertTrue(result.any { it.startsWith("b_") })
    }
}
