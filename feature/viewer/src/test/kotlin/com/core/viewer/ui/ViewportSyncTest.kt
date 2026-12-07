package com.core.viewer.ui

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportSyncTest {

    private class FakeLazyListItemInfo(
        override val index: Int,
        override val offset: Int,
        override val size: Int
    ) : LazyListItemInfo {
        override val key: Any = index
        override val contentType: Any? = null
    }

    private class FakeLazyListLayoutInfo(
        override val visibleItemsInfo: List<LazyListItemInfo>,
        override val viewportStartOffset: Int = 0,
        override val viewportEndOffset: Int = 1000
    ) : LazyListLayoutInfo {
        override val totalItemsCount: Int = 100
        override val viewportSize get() = androidx.compose.ui.unit.IntSize(400, viewportEndOffset - viewportStartOffset)
        override val orientation = androidx.compose.foundation.gestures.Orientation.Vertical
        override val reverseLayout: Boolean = false
        override val beforeContentPadding: Int = 0
        override val afterContentPadding: Int = 0
        override val mainAxisItemSpacing: Int = 0
    }

    @Test
    fun `dominantViewportLazyIndex picks Page 2 entry when Page 2 occupies upper-third focal point even if Page 1 peeks at top`() {
        val layoutInfo = FakeLazyListLayoutInfo(
            visibleItemsInfo = listOf(
                FakeLazyListItemInfo(index = 4, offset = -120, size = 180), // Page 1 bottom peeking 0..60
                FakeLazyListItemInfo(index = 5, offset = 60, size = 80),    // PageBreak 2 at 60..140
                FakeLazyListItemInfo(index = 6, offset = 140, size = 900)   // Page 2 body at 140..1040 (covers focalY=330)
            ),
            viewportStartOffset = 0,
            viewportEndOffset = 1000
        )

        assertEquals(6, dominantViewportLazyIndex(layoutInfo, fallbackIndex = 4))
    }

    @Test
    fun `dominantViewportLazyIndex falls back to largest visible item on short last page`() {
        val layoutInfo = FakeLazyListLayoutInfo(
            visibleItemsInfo = listOf(
                FakeLazyListItemInfo(index = 98, offset = 0, size = 60),
                FakeLazyListItemInfo(index = 99, offset = 60, size = 140)
            ),
            viewportStartOffset = 0,
            viewportEndOffset = 1000
        )

        assertEquals(99, dominantViewportLazyIndex(layoutInfo, fallbackIndex = 98))
    }

    @Test
    fun `isLazyItemComfortablyVisible triggers scroll when spoken item only peeks in bottom 18 percent`() {
        val layoutInfo = FakeLazyListLayoutInfo(
            visibleItemsInfo = listOf(
                FakeLazyListItemInfo(index = 1, offset = 0, size = 850),
                FakeLazyListItemInfo(index = 2, offset = 850, size = 200) // bottom edge near TtsBottomBar
            ),
            viewportStartOffset = 0,
            viewportEndOffset = 1000
        )

        assertTrue(isLazyItemComfortablyVisible(layoutInfo, targetLazyIndex = 1))
        assertFalse(isLazyItemComfortablyVisible(layoutInfo, targetLazyIndex = 2))
    }
}
