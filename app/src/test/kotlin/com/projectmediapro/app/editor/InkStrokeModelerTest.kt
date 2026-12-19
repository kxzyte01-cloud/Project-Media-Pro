package com.projectmediapro.app.editor

import com.projectmediapro.core.model.BrushStrokePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class InkStrokeModelerTest {

    @Test
    fun `spring mass modeler smooths jittery line and converges near final endpoint`() {
        val raw = List(30) { i ->
            val t = i / 29f
            val jitterY = if (i in 1..28) (if (i % 2 == 0) 0.015f else -0.015f) else 0f
            BrushStrokePoint(
                x = 0.1f + 0.8f * t,
                y = 0.5f + jitterY,
                timeSec = i * 0.016f,
                pressure = 0.5f,
            )
        }
        val modeled = NativeInkStrokeModeler.modelStroke(raw, smoothing = 0.85f)
        assertTrue("Modeled stroke should upsample smoothly", modeled.size >= raw.size)

        var maxDevY = 0f
        for (pt in modeled) {
            assertTrue("Coordinates must be finite", pt.x.isFinite() && pt.y.isFinite())
            val dev = abs(pt.y - 0.5f)
            if (dev > maxDevY) maxDevY = dev
        }
        assertTrue("Expected wobble smoothing to reduce jitter (maxDevY=$maxDevY)", maxDevY < 0.014f)

        val last = modeled.last()
        val endDist = hypot(last.x - 0.9f, last.y - 0.5f)
        assertTrue("End-of-stroke catch-up should converge near raw endpoint (dist=$endDist)", endDist < 0.04f)
    }

    @Test
    fun `single point and empty input are handled safely without NaN`() {
        assertTrue(NativeInkStrokeModeler.modelStroke(emptyList(), 0.5f).isEmpty())
        val single = NativeInkStrokeModeler.modelStroke(
            listOf(BrushStrokePoint(Float.NaN, Float.POSITIVE_INFINITY, -1f, 2f)),
            smoothing = Float.NaN,
        )
        assertEquals(1, single.size)
        assertEquals(0.5f, single[0].x, 1e-4f)
        assertEquals(0.5f, single[0].y, 1e-4f)
        assertEquals(1f, single[0].pressure, 1e-4f)
    }
}
