package com.alwayside.android

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollAlignmentTest {
    private val columns = 32
    private val height = 240
    private val page = Random(8).nextBytes(columns * 520)
    private val header = Random(27).nextBytes(columns * 37)
    private val footer = Random(19).nextBytes(columns * 42)

    private fun sample(offset: Int, fixedChrome: Boolean = false): ScrollSample {
        val pixels = page.copyOfRange(columns * offset, columns * (offset + height))
        if (fixedChrome) {
            header.copyInto(pixels)
            footer.copyInto(pixels, pixels.size - footer.size)
        }
        return ScrollSample(columns, height, pixels)
    }

    @Test fun findsVerticalOverlapAndKeepsFixedFooterOnce() {
        val first = sample(0, fixedChrome = true)
        val next = sample(83, fixedChrome = true)
        assertEquals(83, ScrollAlignment.displacement(first, next))
        assertEquals(42, ScrollAlignment.fixedFooter(first, next))
        val shortScroll = sample(16, fixedChrome = true)
        assertEquals(16, ScrollAlignment.displacement(first, shortScroll))
        assertEquals(42, ScrollAlignment.fixedFooter(first, shortScroll))
    }

    @Test fun distinguishesAnUnchangedPageFromAJump() {
        val first = sample(0)
        assertEquals(0, ScrollAlignment.displacement(first, sample(0)))
        assertNull(ScrollAlignment.displacement(first, sample(280)))
    }

    @Test fun matchesANativePageTurnWithOnlyAShortOverlap() {
        assertEquals(211, ScrollAlignment.displacement(sample(0), sample(211)))
        val area = ScrollScreenshotViewport(PixelCrop(0, 40, 1080, 2000), PixelCrop(20, 200, 1020, 1610))
        assertEquals(160, area.fixedTop)
        assertEquals(230, area.fixedBottom)
        assertEquals(20, area.contentLeft)
        assertEquals(1040, area.contentRight)
    }

    @Test fun waitsForLateContentAndRequiresAReliableJoinBeforeContinuing() {
        val pacing = ScrollCapturePacing()
        pacing.begin(100, connecting = true)
        assertEquals(ScrollDecision.SAMPLE, pacing.observe(null, 350, 0, false))
        assertEquals(ScrollDecision.ADVANCE, pacing.observe(ScrollMatch.STATIONARY, 360, 0, false))
        pacing.begin(360, connecting = false)
        assertEquals(ScrollDecision.SAMPLE, pacing.observe(ScrollMatch.UNMATCHED, 740, 700, false))
        assertEquals(ScrollDecision.SAMPLE, pacing.observe(ScrollMatch.ADDED, 1040, 900, false))
        assertEquals(ScrollDecision.ADVANCE, pacing.observe(null, 1350, 1000, false))
        assertTrue(pacing.extended)

        pacing.begin(1350, connecting = false)
        assertEquals(ScrollDecision.WAIT_FOR_OVERLAP, pacing.observe(ScrollMatch.UNMATCHED, 3100, 1400, true))
        pacing.begin(4000, connecting = true)
        assertEquals(ScrollDecision.WAIT_FOR_OVERLAP, pacing.observe(ScrollMatch.UNMATCHED, 5700, 1400, false))
        assertEquals(ScrollDecision.ADVANCE, pacing.observe(ScrollMatch.STATIONARY, 5800, 1400, false))
    }

    @Test fun offersRetryOnAStalledPageAndFinishesAtAReportedBoundary() {
        val pacing = ScrollCapturePacing()
        pacing.begin(100, connecting = false)
        assertEquals(ScrollDecision.ADVANCE, pacing.observe(ScrollMatch.STATIONARY, 1950, 0, false))
        pacing.begin(1950, connecting = false)
        assertEquals(ScrollDecision.NO_MOVEMENT, pacing.observe(null, 3900, 0, false))
        pacing.begin(4000, connecting = true)
        assertEquals(ScrollDecision.NO_FRAME, pacing.observe(null, 6000, 0, false))
        assertEquals(ScrollDecision.SAMPLE, pacing.observe(ScrollMatch.STATIONARY, 6100, 6070, true))
        assertEquals(ScrollDecision.END, pacing.observe(null, 6750, 6070, true))
    }

    @Test fun largeDisplayRetainsFullWidthWithinTheStitchingBudget() {
        val phone = ScrollScreenshotViewport(PixelCrop(0, 50, 1080, 2280))
        assertEquals(1080, phone.width)
        assertEquals(2280, phone.height)
        val large = ScrollScreenshotViewport(PixelCrop(0, 0, 3840, 2160))
        assertEquals(2400, large.width)
        assertEquals(1350, large.height)
        assertTrue(large.height * 2 <= ScreenshotLimits.longHeightFor(large.width))
    }
}
