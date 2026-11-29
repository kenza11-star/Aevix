package com.aevix.editor

import java.util.UUID
import kotlin.math.floor
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

fun newId(): String = UUID.randomUUID().toString()
fun isId(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
fun isDigest(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

@Serializable
data class Rate(val numerator: Int = 30, val denominator: Int = 1) {
    init { require(numerator in 1..60_000 && denominator in 1..1001 && numerator.toDouble() / denominator in 1.0..60.0) }
    private val unit get() = 1_000_000L * denominator
    fun time(frame: Long): Long = frame * unit / numerator
    fun frameAt(us: Long): Long = ((us + 1) * numerator - 1) / unit
    fun frameCount(duration: Long): Long = (duration * numerator + unit - 1) / unit
}

@Serializable
data class Curve(val x1: Float = 0f, val y1: Float = 0f, val x2: Float = 1f, val y2: Float = 1f, val hold: Boolean = false) {
    fun at(progress: Float): Float {
        if (hold) return if (progress >= 1f) 1f else 0f
        if (progress <= 0f || progress >= 1f || x1 == y1 && x2 == y2) return progress
        var lo = 0f
        var hi = 1f
        repeat(20) {
            val middle = (lo + hi) * 0.5f
            if (cubic(middle, x1, x2) < progress) lo = middle else hi = middle
        }
        return cubic((lo + hi) * 0.5f, y1, y2)
    }
    fun valid() = x1 in 0f..1f && x2 in 0f..1f && y1 in -8f..8f && y2 in -8f..8f
}
private fun cubic(t: Float, a: Float, b: Float): Float {
    val r = 1f - t
    return 3f * r * r * t * a + 3f * r * t * t * b + t * t * t
}

@Serializable data class Key(val timeUs: Long, val value: Float, val curve: Curve = Curve())
@Serializable enum class Repeat { NONE, LOOP, PINGPONG }
fun evaluate(keys: List<Key>, time: Long, base: Float, repeat: Repeat = Repeat.NONE): Float {
    if (keys.isEmpty()) return base
    val first = keys.first()
    val last = keys.last()
    val span = last.timeUs - first.timeUs
    val t = if (repeat == Repeat.NONE || span == 0L || time <= last.timeUs) time else {
        val offset = time - first.timeUs
        val local = offset % span
        first.timeUs + if (repeat == Repeat.PINGPONG && (offset / span) % 2L == 1L) span - local else local
    }
    val i = keys.binarySearchBy(t) { it.timeUs }
    if (i >= 0) return keys[i].value
    val next = -i - 1
    if (next == 0) return first.value
    if (next == keys.size) return last.value
    val a = keys[next - 1]
    val b = keys[next]
    return a.value + (b.value - a.value) * a.curve.at((t - a.timeUs).toFloat() / (b.timeUs - a.timeUs))
}

@Serializable enum class SceneType { PROJECT, ELEMENT, TEMPLATE }
@Serializable enum class FillMode { AUTO, SOLID, NONE, LINEAR, RADIAL, MEDIA }
@Serializable data class LayerShadow(val radius: Float = 0f, val dx: Float = 5f, val dy: Float = 8f, val color: Int = 0x99000000.toInt())
@Serializable enum class Kind { SOLID, SHAPE, TEXT, IMAGE, VECTOR, NULL, VIDEO, AUDIO }
@Serializable enum class Blend { NORMAL, ADD, MULTIPLY, SCREEN, DIFFERENCE }
@Serializable enum class FillRule { NONZERO, EVENODD }
@Serializable enum class StrokeCap { BUTT, ROUND, SQUARE }
@Serializable enum class StrokeJoin { MITER, ROUND, BEVEL }
@Serializable enum class TextAlign { LEFT, CENTER, RIGHT }
@Serializable enum class Sizing { FIT, FILL, STRETCH }
@Serializable data class Point(val x: Float, val y: Float)
@Serializable data class Node(val at: Point, val from: Point = at, val to: Point = at)
@Serializable data class Contour(val nodes: List<Node>, val closed: Boolean = true)
@Serializable data class Stop(val offset: Float, val color: Int)
@Serializable data class VectorArt(
    val contours: List<Contour> = emptyList(),
    val fillRule: FillRule = FillRule.NONZERO,
    val strokeWidth: Float = 0f,
    val strokeColor: Int = -1,
    val cap: StrokeCap = StrokeCap.ROUND,
    val join: StrokeJoin = StrokeJoin.ROUND,
    val dash: Float = 0f,
    val stops: List<Stop> = emptyList(),
    val svgPath: String? = null,
)
@Serializable data class Effect(
    val type: String,
    val id: String = newId(),
    val enabled: Boolean = true,
    val params: Map<String, Float> = emptyMap(),
    val tracks: Map<String, List<Key>> = emptyMap(),
    val raw: String? = null,
)

@Serializable
data class Layer(
    val id: String = newId(), val name: String = "Layer", val kind: Kind = Kind.SHAPE,
    val inUs: Long = 0, val outUs: Long = 5_000_000, val visible: Boolean = true, val locked: Boolean = false,
    val x: Float = 0f, val y: Float = 0f, val width: Float = 220f, val height: Float = 220f,
    val sx: Float = 1f, val sy: Float = 1f, val rotation: Float = 0f, val opacity: Float = 1f,
    val anchorX: Float = 0f, val anchorY: Float = 0f, val skew: Float = 0f,
    val color: Int = 0xFFC7F475.toInt(), val shape: String = "ellipse", val text: String = "Aevix",
    val font: String = "sans-serif", val fontSize: Float = 64f, val bold: Boolean = true,
    val alignment: TextAlign = TextAlign.CENTER, val letterSpacing: Float = 0f, val lineHeight: Float = 1f,
    val sizing: Sizing = Sizing.FIT, val asset: String? = null, val assetName: String? = null,
    val mediaOffsetUs: Long = 0, val speed: Float = 1f, val reverse: Boolean = false, val freeze: Boolean = false,
    val muted: Boolean = false, val gain: Float = 1f, val pan: Float = 0f,
    val fadeInUs: Long = 0, val fadeOutUs: Long = 0,
    val parent: String? = null, val clip: String? = null, val blend: Blend = Blend.NORMAL,
    val vector: VectorArt = VectorArt(), val effects: List<Effect> = emptyList(),
    val tracks: Map<String, List<Key>> = emptyMap(), val repeat: Repeat = Repeat.NONE,
    val fill: FillMode = FillMode.AUTO, val corner: Float? = null, val shadow: LayerShadow = LayerShadow(),
) {
    fun sample(property: String, time: Long): Float = evaluate(tracks[property].orEmpty(), time, base(property), repeat)
    fun base(property: String): Float = when (property) {
        "x" -> x; "y" -> y; "width" -> width; "height" -> height
        "sx" -> sx; "sy" -> sy; "rotation" -> rotation; "opacity" -> opacity
        "anchorX" -> anchorX; "anchorY" -> anchorY; "skew" -> skew
        "stroke" -> vector.strokeWidth; "trim" -> 1f
        "corner" -> corner ?: if (shape == "rounded") .25f else 0f
        "fontSize" -> fontSize; "gain" -> gain; "pan" -> pan
        else -> error("Unknown property: $property")
    }
    fun withBase(property: String, value: Float): Layer = when (property) {
        "x" -> copy(x = value); "y" -> copy(y = value); "width" -> copy(width = value); "height" -> copy(height = value)
        "sx" -> copy(sx = value); "sy" -> copy(sy = value); "rotation" -> copy(rotation = value); "opacity" -> copy(opacity = value)
        "anchorX" -> copy(anchorX = value); "anchorY" -> copy(anchorY = value); "skew" -> copy(skew = value)
        "stroke" -> copy(vector = vector.copy(strokeWidth = value))
        "corner" -> copy(corner = value)
        "fontSize" -> copy(fontSize = value); "gain" -> copy(gain = value); "pan" -> copy(pan = value)
        else -> this
    }
    fun mediaTime(timeUs: Long, durationUs: Long): Long {
        val delta = if (freeze) 0L else floor((timeUs - inUs).coerceAtLeast(0L) * speed.toDouble()).toLong()
        val limit = (durationUs - 1).coerceAtLeast(0L)
        val offset = (delta + mediaOffsetUs).coerceIn(0, limit)
        return if (reverse) limit - offset else offset
    }
}

val propertyLimits: Map<String, ClosedFloatingPointRange<Float>> = linkedMapOf(
    "x" to -16_384f..16_384f, "y" to -16_384f..16_384f, "width" to 1f..4096f, "height" to 1f..4096f,
    "sx" to -20f..20f, "sy" to -20f..20f, "rotation" to -36_000f..36_000f, "opacity" to 0f..1f,
    "anchorX" to -4096f..4096f, "anchorY" to -4096f..4096f, "skew" to -80f..80f,
    "stroke" to 0f..128f, "corner" to 0f..1f, "trim" to 0f..1f, "fontSize" to 4f..512f, "gain" to 0f..4f, "pan" to -1f..1f,
)
private fun tracksValid(tracks: Map<String, List<Key>>, limit: (String) -> ClosedFloatingPointRange<Float>): Boolean =
    tracks.size <= 32 && tracks.all { (name, keys) ->
        val range = limit(name)
        keys.size <= 1024 && keys.zipWithNext().all { (a, b) -> a.timeUs < b.timeUs } &&
            keys.all { it.timeUs in 0..600_000_000L && it.value in range && it.curve.valid() }
    }

@Serializable
data class Scene(
    @Required val schema: Int = 1, @Required val id: String = newId(), val title: String = "Untitled",
    val width: Int = 720, val height: Int = 1280, val rate: Rate = Rate(),
    val durationUs: Long = 5_000_000, val background: Int = 0xFF23272B.toInt(),
    val layers: List<Layer> = emptyList(), val sourceXml: String? = null, val diagnostics: List<String> = emptyList(),
    val type: SceneType = SceneType.PROJECT,
) {
    fun validated(): Scene {
        require(schema == 1) { "Unsupported project version $schema" }
        require(isId(id) && title.isNotBlank() && title.length <= 120)
        require(width in 16..4096 && height in 16..4096 && width.toLong() * height <= 8_847_360L) { "Unsupported canvas size" }
        require(durationUs in 100_000..600_000_000 && layers.size <= 128)
        require((sourceXml?.length ?: 0) <= 1_000_000 && diagnostics.size <= 128 && diagnostics.all { it.length <= 512 })
        val byId = layers.associateBy(Layer::id)
        require(byId.size == layers.size)
        layers.forEach { layer ->
            require(isId(layer.id) && layer.name.length <= 120 && layer.text.length <= 4096 && layer.font.length <= 120)
            require(layer.inUs in 0..<layer.outUs && layer.outUs <= durationUs) { "Invalid timing for ${layer.name}" }
            require(layer.asset == null || isDigest(layer.asset))
            require(layer.shadow.radius in 0f..64f && layer.shadow.dx in -128f..128f && layer.shadow.dy in -128f..128f)
            require((layer.assetName?.length ?: 0) <= 255 && layer.mediaOffsetUs in 0..3_600_000_000)
            require(layer.speed in 0.05f..16f && layer.fadeInUs in 0..durationUs && layer.fadeOutUs in 0..durationUs)
            require(layer.letterSpacing in -0.15f..2f && layer.lineHeight in 0.5f..4f)
            require(propertyLimits.all { (field, range) -> layer.base(field) in range })
            require(tracksValid(layer.tracks) { propertyLimits[it] ?: error("Unknown layer track $it") })
            var mask = layer.clip
            var clipDepth = 0
            while (mask != null) {
                require(mask != layer.id && clipDepth++ < 8 && mask in byId) { "Invalid matte chain" }
                mask = byId.getValue(mask).clip
            }
            var parent = layer.parent
            var depth = 0
            while (parent != null) {
                require(parent != layer.id && depth++ < 16 && parent in byId) { "Invalid parent chain" }
                parent = byId.getValue(parent).parent
            }
            val art = layer.vector
            require(art.contours.size <= 64 && art.contours.sumOf { it.nodes.size } <= 4096)
            require(art.contours.all { c -> c.nodes.isNotEmpty() && c.nodes.all { node ->
                listOf(node.at, node.from, node.to).all { it.x in -16384f..16384f && it.y in -16384f..16384f }
            } })
            require((art.svgPath?.length ?: 0) <= 60_000 && art.dash in 0f..1024f && art.stops.size <= 16)
            require(art.stops.all { it.offset in 0f..1f } && art.stops.zipWithNext().all { (a, b) -> a.offset < b.offset })
            require(layer.effects.size <= 12 && layer.effects.map { it.id }.distinct().size == layer.effects.size)
            layer.effects.forEach { effect ->
                require(isId(effect.id) && effect.type.length in 1..120 && (effect.raw?.length ?: 0) <= 16384)
                require(effect.params.size <= 16 && effect.params.all { (k, v) -> k.length <= 64 && v in -100000f..100000f })
                require(tracksValid(effect.tracks) { -100000f..100000f })
            }
        }
        return this
    }

    fun edit(id: String, transform: (Layer) -> Layer): Scene = copy(layers = layers.map { if (it.id == id) transform(it) else it })
    fun relink(id: String, digest: String): Scene = edit(id) { it.copy(asset = digest) }
    fun remove(id: String): Scene = copy(layers = layers.filterNot { it.id == id }.map {
        it.copy(parent = it.parent.takeUnless { parent -> parent == id }, clip = it.clip.takeUnless { clip -> clip == id })
    })
    fun split(id: String, time: Long): Scene {
        val i = layers.indexOfFirst { it.id == id }
        if (i < 0) return this
        val layer = layers[i]
        if (layer.locked || time <= layer.inUs || time >= layer.outUs) return this
        val delta = if (layer.freeze) 0 else ((time - layer.inUs) * layer.speed.toDouble()).toLong()
        val second = layer.copy(id = newId(), inUs = time, mediaOffsetUs = (layer.mediaOffsetUs + delta).coerceAtMost(3_600_000_000))
        return copy(layers = layers.take(i) + listOf(layer.copy(outUs = time), second) + layers.drop(i + 1))
    }
}

class History(private val limit: Int = 24) {
    private val past = ArrayDeque<Scene>()
    private val future = ArrayDeque<Scene>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    fun clear() { past.clear(); future.clear() }
    fun record(scene: Scene) {
        past.addLast(scene)
        if (past.size > limit) past.removeFirst()
        future.clear()
    }
    fun undo(scene: Scene): Scene = past.removeLastOrNull()?.also { future.addLast(scene) } ?: scene
    fun redo(scene: Scene): Scene = future.removeLastOrNull()?.also { past.addLast(scene) } ?: scene
}
fun List<Key>.setKey(key: Key): List<Key> = (filterNot { it.timeUs == key.timeUs } + key).sortedBy(Key::timeUs)
