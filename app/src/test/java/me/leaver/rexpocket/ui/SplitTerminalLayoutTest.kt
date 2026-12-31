package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.MAX_SPLIT_RATIO
import me.leaver.rexpocket.core.MIN_SPLIT_RATIO
import org.junit.Assert.assertEquals
import org.junit.Test

class SplitTerminalLayoutTest {
    @Test
    fun draggingAdjustsRatioProportionallyAndClampsToRexBounds() {
        assertEquals(0.6f, computeSplitRatio(0.5f, deltaPx = 100f, availablePx = 1000f), 0.0001f)
        assertEquals(0.35f, computeSplitRatio(0.5f, deltaPx = -150f, availablePx = 1000f), 0.0001f)
        assertEquals(MAX_SPLIT_RATIO, computeSplitRatio(0.8f, deltaPx = 300f, availablePx = 1000f), 0.0001f)
        assertEquals(MIN_SPLIT_RATIO, computeSplitRatio(0.2f, deltaPx = -300f, availablePx = 1000f), 0.0001f)
    }

    @Test
    fun minimumPaneSizePreventsUnusableSliversOnNarrowScreens() {
        // 300px total with 90px minimum per side -> ratio clamped to [0.3, 0.7].
        assertEquals(0.3f, computeSplitRatio(0.5f, deltaPx = -200f, availablePx = 300f, minPanePx = 90f), 0.0001f)
        assertEquals(0.7f, computeSplitRatio(0.5f, deltaPx = 200f, availablePx = 300f, minPanePx = 90f), 0.0001f)
    }

    @Test
    fun tinyContainersAndInvalidSpansNeverThrowOrProduceNaN() {
        // Container smaller than 2 * minPanePx caps minFraction at 0.45f..0.55f safely.
        assertEquals(0.45f, computeSplitRatio(0.5f, deltaPx = -100f, availablePx = 100f, minPanePx = 90f), 0.0001f)
        assertEquals(0.55f, computeSplitRatio(0.5f, deltaPx = 100f, availablePx = 100f, minPanePx = 90f), 0.0001f)
        assertEquals(0.5f, computeSplitRatio(0.5f, deltaPx = 50f, availablePx = 0f), 0.0001f)
        assertEquals(0.5f, computeSplitRatio(0.5f, deltaPx = Float.NaN, availablePx = 500f), 0.0001f)
    }

    @Test
    fun verticalSplitBottomPaneLiftsPromptAboveKeyboard() {
        // 1000px split container, 400px keyboard covering y >= 600.
        // Top pane (offset 0) with prompt on row 1 (bottom = 80px) needs 0 shift.
        assertEquals(
            0f,
            imeShift(
                imePx = 400,
                paneHeightPx = 1000,
                contentBottomRow = 1,
                cellHeightPx = 40f,
                contentTopOffsetPx = 0f,
            ),
            0.001f,
        )
        // Bottom pane starting at y = 550 with prompt on row 1 (bottom = 550 + 80 = 630px) shifts by 30px.
        assertEquals(
            30f,
            imeShift(
                imePx = 400,
                paneHeightPx = 1000,
                contentBottomRow = 1,
                cellHeightPx = 40f,
                contentTopOffsetPx = 550f,
            ),
            0.001f,
        )
    }
}
