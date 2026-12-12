package com.autoledger.app.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrSpatialLayoutReconstructorTest {

    @Test
    fun `reconstructs two-column bill list where amounts and merchants were in separate blocks`() {
        // Simulate ML Kit returning left column first, then right column
        val boxes = listOf(
            OcrLineBox("示例咖啡馆", left = 120, top = 200, right = 380, bottom = 248),
            OcrLineBox("12月5日 09:15", left = 120, top = 260, right = 340, bottom = 294),
            OcrLineBox("示例超市", left = 120, top = 360, right = 320, bottom = 408),
            OcrLineBox("12月5日 18:30", left = 120, top = 420, right = 340, bottom = 454),
            // Right column amounts appear later in ML Kit block order
            OcrLineBox("-19.90", left = 820, top = 204, right = 980, bottom = 250),
            OcrLineBox("-68.50", left = 820, top = 364, right = 980, bottom = 410)
        )

        val lines = OcrSpatialLayoutReconstructor.reconstructLines(boxes)
        assertEquals(
            listOf(
                "示例咖啡馆  -19.90",
                "12月5日 09:15",
                "示例超市  -68.50",
                "12月5日 18:30"
            ),
            lines
        )
    }

    @Test
    fun `normalizes misread yuan symbols and middle dots in amounts`() {
        assertEquals("¥35.80", OcrSpatialLayoutReconstructor.normalizeOcrArtifacts("Y 35.80"))
        assertEquals("¥19.90", OcrSpatialLayoutReconstructor.normalizeOcrArtifacts("羊19.90"))
        assertEquals("¥128.50", OcrSpatialLayoutReconstructor.normalizeOcrArtifacts("¥128·50"))
        assertEquals("-42.00", OcrSpatialLayoutReconstructor.normalizeOcrArtifacts("-42·00"))
        // Regular text containing Y should NOT be altered
        assertEquals("YOUR COFFEE", OcrSpatialLayoutReconstructor.normalizeOcrArtifacts("YOUR COFFEE"))
    }
}
