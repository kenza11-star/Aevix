package com.aevix.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioEditTest {
    @Test fun reorderingPreservesEffectIdsAndRenderOrder() {
        val first = Effect("grayscale")
        val second = Effect("invert")
        val third = Effect("glow")
        assertEquals(listOf(second, first, third), reorderedEffects(listOf(first, second, third), first.id, 1))
        assertEquals(listOf(first, second, third), reorderedEffects(listOf(first, second, third), first.id, -1))
    }

    @Test fun editingAnExistingEffectKeyPreservesItsCurve() {
        val parameter = Effects.find("glow")!!.params.first()
        val hold = Curve(hold = true)
        val effect = Effect("glow", tracks = mapOf(parameter.id to listOf(Key(0, 3f, hold), Key(100_000, 8f))))
        val updated = editEffectValue(effect, parameter, 0, 5f)
        assertEquals(listOf(Key(0, 5f, hold), Key(100_000, 8f)), updated.tracks[parameter.id])
        assertEquals(5f, evaluate(updated.tracks.getValue(parameter.id), 50_000, parameter.default), 0.001f)
    }

    @Test fun integerParameterIsRoundedAndClampedBeforeItIsSaved() {
        val parameter = Effects.find("posterize")!!.params.first()
        val result = editEffectValue(Effect("posterize"), parameter, 0, 3.7f)
        assertEquals(4f, result.params.getValue(parameter.id), 0f)
        val capped = editEffectValue(result, parameter, 0, 512f)
        assertEquals(parameter.max, capped.params.getValue(parameter.id), 0f)
    }

    @Test fun movingAnAnchorPreservesItsLocalTangentVectors() {
        val original = Node(Point(10f, 20f), Point(7f, 15f), Point(18f, 26f))
        val moved = moveVectorControl(original, VectorControl.ANCHOR, Point(-6f, 24f))
        assertEquals(Node(Point(-6f, 24f), Point(-9f, 19f), Point(2f, 30f)), moved)
    }

    @Test fun movingOneBezierHandleLeavesOtherHandleAndAnchorInPlace() {
        val original = Node(Point(10f, 20f), Point(7f, 15f), Point(18f, 26f))
        val result = moveVectorControl(original, VectorControl.OUTGOING, Point(24f, 34f))
        assertEquals(original.at, result.at)
        assertEquals(original.from, result.from)
        assertEquals(Point(24f, 34f), result.to)
    }

    @Test fun penDragCreatesOpposingBezierHandles() {
        val anchor = Point(10f, 20f)
        val result = smoothVectorNode(anchor, Point(14f, 30f))
        assertEquals(Node(anchor, Point(6f, 10f), Point(14f, 30f)), result)
    }
}
