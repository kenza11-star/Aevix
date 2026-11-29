package com.aevix.editor

import kotlin.math.roundToLong

enum class ClipEdit { MOVE, TRIM_START, TRIM_END }

fun editClip(layer: Layer, mode: ClipEdit, deltaUs: Long, duration: Long, minimum: Long): Layer {
    if (layer.locked) return layer
    val shortest = minimum.coerceIn(1L, layer.outUs - layer.inUs)
    return when (mode) {
        ClipEdit.TRIM_START -> {
            val start = (layer.inUs + deltaUs).coerceIn(0L, layer.outUs - shortest)
            val delta = if (layer.freeze) 0L else ((start - layer.inUs) * layer.speed.toDouble()).roundToLong()
            layer.copy(inUs = start, mediaOffsetUs = (layer.mediaOffsetUs + delta).coerceIn(0, 3_600_000_000))
        }
        ClipEdit.TRIM_END -> layer.copy(outUs = (layer.outUs + deltaUs).coerceIn(layer.inUs + shortest, duration))
        ClipEdit.MOVE -> {
            val offset = deltaUs.coerceIn(-layer.inUs, duration - layer.outUs)
            fun shift(tracks: Map<String, List<Key>>) = tracks.mapValues { (_, keys) ->
                keys.map { it.copy(timeUs = (it.timeUs + offset).coerceIn(0, 600_000_000)) }.distinctBy(Key::timeUs)
            }
            layer.copy(inUs = layer.inUs + offset, outUs = layer.outUs + offset, tracks = shift(layer.tracks),
                effects = layer.effects.map { it.copy(tracks = shift(it.tracks)) })
        }
    }
}

fun Layer.editValue(property: String, time: Long, value: Float): Layer {
    val safe = value.coerceIn(propertyLimits.getValue(property))
    val keys = tracks[property].orEmpty()
    if (keys.isEmpty() && property != "trim") return withBase(property, safe)
    val frame = keys.firstOrNull { it.timeUs == time }?.copy(value = safe) ?: Key(time, safe)
    return copy(tracks = tracks + (property to keys.setKey(frame)))
}

fun Scene.group(ids: Set<String>, groupId: String = newId()): Scene {
    val chosen = layers.filter { it.id in ids && !it.locked }
    require(chosen.size >= 2) { "Select two unlocked layers" }
    val parent = chosen.first().parent
    require(chosen.all { it.parent == parent }) { "Group layers with the same parent" }
    val control = Layer(id = groupId, name = "Group control", kind = Kind.NULL, parent = parent, outUs = durationUs)
    val effective = chosen.map(Layer::id).toSet()
    return copy(layers = layers.map { if (it.id in effective) it.copy(parent = groupId) else it } + control)
}

fun Scene.insertElement(element: Scene, at: Long): Scene {
    val start = at.coerceIn(0, durationUs - 1)
    val copiedIds = element.layers.associate { it.id to newId() }
    fun shift(tracks: Map<String, List<Key>>) = tracks.mapValues { (_, keys) ->
        keys.map { it.copy(timeUs = (it.timeUs + start).coerceAtMost(600_000_000L)) }.distinctBy(Key::timeUs)
    }
    val added = element.layers.filter { it.inUs + start < durationUs }.map { l ->
        l.copy(id = copiedIds.getValue(l.id), parent = copiedIds[l.parent], clip = copiedIds[l.clip],
            inUs = l.inUs + start, outUs = (l.outUs + start).coerceAtMost(durationUs), tracks = shift(l.tracks),
            fadeInUs = l.fadeInUs.coerceAtMost(durationUs), fadeOutUs = l.fadeOutUs.coerceAtMost(durationUs),
            effects = l.effects.map { it.copy(id = newId(), tracks = shift(it.tracks)) })
    }
    val kept = added.map(Layer::id).toSet()
    return copy(layers = layers + added.map { it.copy(parent = it.parent?.takeIf(kept::contains), clip = it.clip?.takeIf(kept::contains)) })
}
