package com.aevix.editor

import org.junit.Assert.*
import org.junit.Test

class SceneTest {
    @Test fun timebaseDoesNotAccumulateDrift() {
        val fps = Rate(30_000, 1001)
        assertEquals(1_001_000_000L, fps.time(30_000))
        assertEquals(30_000L, fps.frameAt(fps.time(30_000)))
        assertEquals(1L, fps.frameCount(1))
        for (frame in 0L..300L) assertEquals(frame, fps.frameAt(fps.time(frame)))
    }

    @Test fun curvesUseTimeAxisAndPreserveOvershoot() {
        val track = listOf(Key(0, 0f, Curve(0.15f, 1.7f, 0.65f, 1.2f)), Key(100, 1f))
        assertEquals(0f, evaluate(track, -1, 8f))
        assertTrue(evaluate(track, 60, 8f) > 1f)
        assertEquals(1f, evaluate(track, 100, 8f))
        assertEquals(0f, evaluate(listOf(Key(0, 0f, Curve(hold = true)), Key(100, 1f)), 99, 8f))
    }

    @Test fun badParentAndNonFiniteValuesFailValidation() {
        val p = Scene()
        val a = Layer(outUs = p.durationUs)
        val b = Layer(outUs = p.durationUs, parent = a.id)
        assertThrows(IllegalArgumentException::class.java) { p.copy(layers = listOf(a.copy(parent = b.id), b)).validated() }
        assertThrows(IllegalArgumentException::class.java) { p.copy(layers = listOf(a.copy(rotation = Float.NaN))).validated() }
    }

    @Test fun splitRetainsAbsoluteAnimationAndUndoRestoresOriginal() {
        val p = Scene()
        val a = Layer(outUs = p.durationUs, tracks = mapOf("x" to listOf(Key(0, 30f), Key(2_000_000, 80f))))
        val original = p.copy(layers = listOf(a))
        val edited = original.split(a.id, 1_000_000)
        assertEquals(2, edited.layers.size)
        assertEquals(1_000_000L, edited.layers[0].outUs)
        assertEquals(1_000_000L, edited.layers[1].inUs)
        assertEquals(67.5f, edited.layers[1].sample("x", 1_500_000), 0.001f)
        assertNotEquals(a.id, edited.layers[1].id)
        val history = History()
        history.record(original)
        assertEquals(original, history.undo(edited))
        assertEquals(edited, history.redo(original))
    }

    @Test fun relinkOnlyChangesTheMediaIdentity() {
        val a = Layer(kind = Kind.IMAGE, asset = "a".repeat(64), x = 37f, inUs = 15, outUs = 60)
        val p = Scene(layers = listOf(a))
        assertEquals(a.copy(asset = "b".repeat(64)), p.relink(a.id, "b".repeat(64)).layers.single())
    }
}
