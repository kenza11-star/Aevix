package com.aevix.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextMediaWorkflowTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun replacingMediaPreservesTheEditedClip() {
        val store = ProjectStore(temporary.newFolder())
        val missing = "a".repeat(64)
        val replacement = "replacement video bytes".byteInputStream().use(store::putAsset)
        val matte = Layer(kind = Kind.SHAPE)
        val target = Layer(kind = Kind.VIDEO, asset = missing, assetName = "old.mp4", inUs = 200_000,
            outUs = 2_300_000, mediaOffsetUs = 350_000, speed = 1.5f, reverse = true, sizing = Sizing.FILL,
            width = 512f, x = 12f, tracks = mapOf("x" to listOf(Key(200_000, 12f))),
            effects = listOf(Effect("aevix.blur")), clip = matte.id)
        val source = Layer(kind = Kind.VIDEO, asset = replacement, assetName = "new.mp4", outUs = 800_000)
        val scene = Scene(layers = listOf(matte, target))

        assertFalse(store.assetFile(missing).exists())
        store.save(scene.edit(target.id) { replaceLayerAsset(it, source) })

        assertEquals(target.copy(asset = replacement, assetName = "new.mp4"), store.load(scene.id).layers.last())
        assertEquals("replacement video bytes", store.assetFile(replacement).readText())
    }

    @Test fun replacingAudioWithVideoRequiresAnExplicitNewLayer() {
        val target = Layer(kind = Kind.AUDIO)
        val source = Layer(kind = Kind.VIDEO, asset = "a".repeat(64))

        assertThrows(IllegalArgumentException::class.java) { replaceLayerAsset(target, source) }
    }

    @Test fun editingAnimatedFontSizeAtPlayheadPreservesItsExistingKeys() {
        val frame = 1_200_000L
        val original = Layer(kind = Kind.TEXT, text = "Selamat pagi • مرحبا • नमस्ते", fontSize = 64f,
            tracks = mapOf("fontSize" to listOf(Key(800_000, 48f), Key(1_600_000, 80f))))

        val resized = textLayerWithSize(original, frame, 72f)

        assertEquals(original.text, resized.text)
        assertEquals(64f, resized.fontSize, 0f)
        assertEquals(listOf(Key(800_000, 48f), Key(frame, 72f), Key(1_600_000, 80f)),
            resized.tracks["fontSize"])
        assertEquals(72f, resized.sample("fontSize", frame), 0f)
    }

    @Test fun resizingAnExistingTextKeyRetainsItsEasing() {
        val frame = 1_200_000L
        val hold = Key(frame, 64f, Curve(hold = true))
        val end = Key(1_600_000, 80f)
        val original = Layer(kind = Kind.TEXT, tracks = mapOf("fontSize" to listOf(hold, end)))

        val resized = textLayerWithSize(original, frame, 72f)

        assertEquals(listOf(hold.copy(value = 72f), end), resized.tracks["fontSize"])
        assertEquals(72f, resized.sample("fontSize", 1_500_000), 0f)
    }
}
