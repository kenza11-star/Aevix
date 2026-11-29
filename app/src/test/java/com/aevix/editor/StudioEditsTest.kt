package com.aevix.editor

import org.junit.Assert.*
import org.junit.Test

class StudioEditsTest {
    @Test fun trimPreservesSourceTimeAtNewStart() {
        val layer = Layer(inUs = 100_000, outUs = 800_000, speed = 2f, reverse = true, mediaOffsetUs = 50_000)
        val trimmed = editClip(layer, ClipEdit.TRIM_START, 250_000, 2_000_000, 33_333)
        assertEquals(350_000L, trimmed.inUs)
        assertEquals(layer.mediaTime(350_000, 3_000_000), trimmed.mediaTime(350_000, 3_000_000))
        assertEquals(766_667L, editClip(layer, ClipEdit.TRIM_START, 2_000_000, 2_000_000, 33_333).inUs)
    }

    @Test fun movingLayerMovesBothKeyTracksWithoutChangingMediaOffset() {
        val key = Key(500_000, 2f)
        val layer = Layer(inUs = 200_000, outUs = 800_000, mediaOffsetUs = 123,
            tracks = mapOf("x" to listOf(key)), effects = listOf(Effect("vignette", tracks = mapOf("amount" to listOf(key)))))
        val moved = editClip(layer, ClipEdit.MOVE, 900_000, 1_000_000, 33_333)
        assertEquals(400_000L, moved.inUs)
        assertEquals(1_000_000L, moved.outUs)
        assertEquals(123L, moved.mediaOffsetUs)
        assertEquals(700_000L, moved.tracks.getValue("x").single().timeUs)
        assertEquals(700_000L, moved.effects.single().tracks.getValue("amount").single().timeUs)
        assertEquals(layer.copy(locked = true), editClip(layer.copy(locked = true), ClipEdit.MOVE, 300_000, 1_000_000, 33_333))
    }

    @Test fun groupAndInsertRemapStableLinks() {
        val a = Layer()
        val b = Layer(clip = a.id)
        val scene = Scene(layers = listOf(a,b)).group(setOf(a.id,b.id)).validated()
        val group = scene.layers.last()
        assertEquals(group.id, scene.layers.first().parent)
        assertEquals(a.id, scene.layers[1].clip)
        val added = Scene().insertElement(scene, 1_000_000).validated()
        assertNotEquals(a.id, added.layers.first().id)
        assertEquals(added.layers.first().id, added.layers[1].clip)
        assertEquals(added.layers.last().id, added.layers.first().parent)
        assertEquals(1_000_000L, added.layers.first().inUs)
    }

    @Test fun parameterCommitUpdatesExistingAutomationAndRetainsCurve() {
        val initial = Layer(tracks = mapOf("rotation" to listOf(Key(0, 10f, Curve(hold = true)))))
        val edited = initial.editValue("rotation", 0, 30f).editValue("rotation", 100, 60f)
        assertEquals(true, edited.tracks.getValue("rotation").first().curve.hold)
        assertEquals(30f, edited.sample("rotation", 99), .001f)
        assertEquals(60f, edited.sample("rotation", 100), .001f)
    }
}
