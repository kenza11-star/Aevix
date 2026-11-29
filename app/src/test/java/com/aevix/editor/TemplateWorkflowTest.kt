package com.aevix.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TemplateWorkflowTest {
    @Test fun shippedTemplatesAreValidAndKeepTheirOriginals() {
        val library = starterTemplates()
        assertEquals(library.size, library.map(Scene::id).distinct().size)
        library.forEach { assertEquals(SceneType.TEMPLATE, it.validated().type) }

        val postcard = library.first()
        val slot = postcard.layers.single { it.name == "Cover image" }
        val picked = Layer(kind = Kind.IMAGE, asset = "1".repeat(64), assetName = "beach.png")
        val draft = postcard.edit(slot.id) { replaceTemplateMedia(it, picked) }.validated()
        assertEquals(slot.copy(kind = Kind.IMAGE, asset = picked.asset, assetName = picked.assetName),
            draft.layers.single { it.id == slot.id })
        assertEquals(slot, starterTemplates().first().layers.single { it.id == slot.id })
    }

    @Test fun replacementKeepsTimingMasksAndEffectsAndRejectsMismatchedMedia() {
        val original = Layer(kind = Kind.VIDEO, inUs = 300_000, outUs = 2_300_000, mediaOffsetUs = 100_000,
            parent = newId(), clip = newId(), rotation = 15f, sizing = Sizing.FILL,
            effects = listOf(Effect(type = "tint")), tracks = mapOf("opacity" to listOf(Key(300_000, .7f))))
        val wrong = Layer(kind = Kind.IMAGE, asset = "2".repeat(64))
        assertThrows(IllegalArgumentException::class.java) { replaceTemplateMedia(original, wrong) }
        val incoming = wrong.copy(kind = Kind.VIDEO, assetName = "replacement.mp4")
        assertEquals(original.copy(asset = incoming.asset, assetName = incoming.assetName), replaceTemplateMedia(original, incoming))
    }
}
