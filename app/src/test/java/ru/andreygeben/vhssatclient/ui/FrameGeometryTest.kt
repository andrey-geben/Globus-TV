package ru.andreygeben.vhssatclient.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameGeometryTest {

    private val square = quadOf(0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f)

    @Test
    fun fitRect_keepsAspectAndCenters() {
        val r = fitRect(1920f, 1080f, FRAME_ASPECT_4_3)
        assertEquals(240f, r.left, 0.01f)
        assertEquals(1680f, r.right, 0.01f)
        assertEquals(0f, r.top, 0.01f)
        assertEquals(1080f, r.bottom, 0.01f)

        val tall = fitRect(1000f, 1000f, FRAME_ASPECT_16_9)
        assertEquals(0f, tall.left, 0.01f)
        assertEquals(1000f, tall.right, 0.01f)
        assertEquals(218.75f, tall.top, 0.01f)
        assertEquals(781.25f, tall.bottom, 0.01f)
    }

    @Test
    fun zoomRect_fillsWidescreenAndCropsFourByThree() {
        val r = coverRect(1920f, 1080f, FRAME_ASPECT_4_3)
        assertEquals(1920f, r.width, 0.01f)
        assertEquals(1440f, r.height, 0.01f)
        assertEquals(-180f, r.top, 0.01f)
        assertEquals(1260f, r.bottom, 0.01f)
    }

    @Test
    fun forcedRatios_ignoreSourceAspect() {
        val q43 = resolveFrameQuad(FrameMode.RATIO_4_3, null, 1920f, 1080f, FRAME_ASPECT_16_9)
        assertEquals(NormPoint(240f / 1920f, 0f), q43[0])
        assertEquals(NormPoint(1680f / 1920f, 0f), q43[1])
        assertEquals(NormPoint(1680f / 1920f, 1f), q43[2])
        assertEquals(NormPoint(240f / 1920f, 1f), q43[3])

        // 16:9 box inside a 4:3 view: letterboxed, horizontally full.
        val q169 = resolveFrameQuad(FrameMode.RATIO_16_9, null, 1024f, 768f, FRAME_ASPECT_4_3)
        assertEquals(0f, q169[0].x, 0.0001f)
        assertEquals(1f, q169[1].x, 0.0001f)
        assertEquals(96f / 768f, q169[0].y, 0.0001f)
        assertEquals(672f / 768f, q169[3].y, 0.0001f)
    }

    @Test
    fun fill_stretchesToEveryCorner() {
        val q = resolveFrameQuad(FrameMode.FILL, null, 1920f, 1080f, FRAME_ASPECT_4_3)
        assertEquals(0f, q[0].x, 0.0001f)
        assertEquals(1f, q[2].x, 0.0001f)
        assertEquals(0f, q[0].y, 0.0001f)
        assertEquals(1f, q[2].y, 0.0001f)
    }

    @Test
    fun fitMode_matchesFitRect() {
        val q = resolveFrameQuad(FrameMode.FIT, null, 1920f, 1080f, FRAME_ASPECT_4_3)
        assertEquals(0.125f, q[0].x, 0.0001f)
        assertEquals(0.875f, q[2].x, 0.0001f)
        assertEquals(0f, q[0].y, 0.0001f)
        assertEquals(1f, q[2].y, 0.0001f)
    }

    @Test
    fun manualFallsBackToFitWithoutSavedQuad() {
        val fit = resolveFrameQuad(FrameMode.FIT, null, 1920f, 1080f, FRAME_ASPECT_4_3)
        val manual = resolveFrameQuad(FrameMode.MANUAL, null, 1920f, 1080f, FRAME_ASPECT_4_3)
        assertEquals(fit, manual)
    }

    @Test
    fun validManualQuadIsUsedVerbatim() {
        val q = resolveFrameQuad(FrameMode.MANUAL, square, 1920f, 1080f, FRAME_ASPECT_16_9)
        assertEquals(square, q)
    }

    @Test
    fun invalidManualQuadFallsBackToFit() {
        val crossing = quadOf(0.9f, 0.1f, 0.1f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f)
        val fit = resolveFrameQuad(FrameMode.FIT, null, 1920f, 1080f, FRAME_ASPECT_16_9)
        assertEquals(fit, resolveFrameQuad(FrameMode.MANUAL, crossing, 1920f, 1080f, FRAME_ASPECT_16_9))
    }

    @Test
    fun moveCorner_changesOnlySelectedCorner() {
        val moved = moveManualCorner(square, 0, 0.05f, 0.05f, 1000f, 1000f)
        assertEquals(0.15f, moved!![0].x, 0.0001f)
        assertEquals(0.15f, moved[0].y, 0.0001f)
        assertEquals(square[1], moved[1])
        assertEquals(square[2], moved[2])
        assertEquals(square[3], moved[3])
    }

    @Test
    fun moveCorner_clampsToOverscanLimit() {
        val moved = moveManualCorner(square, 0, -5f, -5f, 1000f, 1000f)
        assertEquals(-MANUAL_OVERSCAN, moved!![0].x, 0.0001f)
        assertEquals(-MANUAL_OVERSCAN, moved[0].y, 0.0001f)
    }

    @Test
    fun moveCorner_rejectsSelfIntersectingMove() {
        val moved = moveManualCorner(square, 0, 2f, 0f, 1000f, 1000f)
        assertNull(moved)
    }

    @Test
    fun convexValidation_rejectsDegenerateAndInvertedQuads() {
        assertTrue(isQuadConvex(quadOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f).toPixelArray(1000f, 1000f)))
        assertFalse(isQuadConvex(quadOf(0f, 0f, 0f, 0f, 1f, 1f, 0f, 1f).toPixelArray(1000f, 1000f)))
        assertFalse(isQuadConvex(quadOf(0f, 1f, 1f, 0f, 1f, 1f, 0f, 0f).toPixelArray(1000f, 1000f)))
        assertFalse(isQuadConvex(FloatArray(8) { Float.NaN }))
    }

    @Test
    fun encodeDecode_roundTrip() {
        val restored = decodeQuad(encodeQuad(square))
        assertEquals(4, restored!!.points.size)
        for (i in 0 until 4) {
            assertEquals(square[i].x, restored[i].x, 0.0001f)
            assertEquals(square[i].y, restored[i].y, 0.0001f)
        }
    }

    @Test
    fun decodeRejectsMalformedOrInvalidQuads() {
        assertNull(decodeQuad(null))
        assertNull(decodeQuad(""))
        assertNull(decodeQuad("nonsense"))
        assertNull(decodeQuad("0,0;1,0;1,1"))
        assertNull(decodeQuad("0.9,0.1;0.1,0.1;0.9,0.9;0.1,0.9"))
        assertNull(decodeQuad("NaN,0;1,0;1,1;0,1"))
        assertNull(decodeQuad("5,5;1,0;1,1;0,1"))
    }

    @Test
    fun modeKeyParsingFallsBackToFit() {
        assertEquals(FrameMode.ZOOM, FrameMode.fromKey("ZOOM"))
        assertEquals(FrameMode.MANUAL, FrameMode.fromKey("MANUAL"))
        assertEquals(FrameMode.FIT, FrameMode.fromKey("unknown"))
        assertEquals(FrameMode.FIT, FrameMode.fromKey(null))
    }
}
