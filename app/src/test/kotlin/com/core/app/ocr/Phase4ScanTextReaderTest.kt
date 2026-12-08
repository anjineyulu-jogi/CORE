package com.core.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class Phase4ScanTextReaderTest {

    @Test
    fun calculateInSampleSizeProducesPowerOfTwoWithinMaxDimension() {
        assertEquals(1, ScanTextReader.calculateInSampleSize(1024, 768, 2048))
        assertEquals(1, ScanTextReader.calculateInSampleSize(2048, 1536, 2048))
        assertEquals(2, ScanTextReader.calculateInSampleSize(4032, 3024, 2048))
        assertEquals(4, ScanTextReader.calculateInSampleSize(8192, 4096, 2048))
        assertEquals(1, ScanTextReader.calculateInSampleSize(0, 0, 2048))
    }
}
