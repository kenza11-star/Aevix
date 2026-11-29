package com.aevix.editor

data class AssetShape(val id: String, val label: String)
val shapes = listOf(AssetShape("ellipse", "Ellipse"), AssetShape("rectangle", "Rectangle"),
    AssetShape("rounded", "Rounded rectangle"), AssetShape("heart", "Heart"), AssetShape("cross", "Cross"),
    AssetShape("arrow", "Arrow"), AssetShape("bolt", "Bolt"), AssetShape("chevron", "Chevron")) +
    (3..15).map { AssetShape("polygon-$it", when (it) { 3 -> "Triangle"; 4 -> "Diamond"; else -> "$it-sided polygon" }) } +
    (3..14).map { AssetShape("star-$it", "$it-point star") } +
    (8..15).map { AssetShape("burst-$it", "$it-ray burst") }

data class Easing(val name: String, val curve: Curve)
val easings = listOf(Easing("Linear", Curve()), Easing("Hold", Curve(hold = true)),
    Easing("Standard", Curve(.2f, 0f, .15f, 1f)), Easing("Anticipate", Curve(.4f, -.5f, .7f, 1f)),
    Easing("Overshoot", Curve(.15f, .65f, .3f, 1.5f)), Easing("Elastic rise", Curve(.28f, 1.52f, .68f, .9f))) +
    listOf(
        "Sine" to floatArrayOf(.47f, 0f, .745f, .715f, .39f, .575f, .565f, 1f, .445f, .05f, .55f, .95f),
        "Quadratic" to floatArrayOf(.55f, .085f, .68f, .53f, .25f, .46f, .45f, .94f, .455f, .03f, .515f, .955f),
        "Cubic" to floatArrayOf(.55f, .055f, .675f, .19f, .215f, .61f, .355f, 1f, .645f, .045f, .355f, 1f),
        "Quartic" to floatArrayOf(.895f, .03f, .685f, .22f, .165f, .84f, .44f, 1f, .77f, 0f, .175f, 1f),
        "Quintic" to floatArrayOf(.755f, .05f, .855f, .06f, .23f, 1f, .32f, 1f, .86f, 0f, .07f, 1f),
        "Exponential" to floatArrayOf(.95f, .05f, .795f, .035f, .19f, 1f, .22f, 1f, 1f, 0f, 0f, 1f),
        "Circular" to floatArrayOf(.6f, .04f, .98f, .335f, .075f, .82f, .165f, 1f, .785f, .135f, .15f, .86f),
        "Back" to floatArrayOf(.6f, -.28f, .735f, .045f, .175f, .885f, .32f, 1.275f, .68f, -.55f, .265f, 1.55f),
    ).flatMap { (name, values) -> listOf("In", "Out", "In/out").mapIndexed { index, direction ->
        val offset = index * 4
        Easing("$name $direction", Curve(values[offset], values[offset + 1], values[offset + 2], values[offset + 3]))
    } }

data class Template(val id: String, val title: String, val category: String, val color: Int) {
    fun create(): Scene {
        val intro = Curve(.2f, .7f, .25f, 1.25f)
        val duration = 4_000_000L
        val background = 0xFF181B20.toInt()
        return when (id) {
            "signal" -> Scene(title = title, width = 1080, height = 720, durationUs = duration, background = background,
                layers = listOf(
                    Layer(name = "Carrier", shape = "polygon-6", width = 390f, height = 390f, color = color, outUs = duration,
                        tracks = mapOf("rotation" to listOf(Key(0, 0f), Key(duration, 180f)))),
                    Layer(name = "Inner ring", shape = "polygon-6", width = 340f, height = 340f,
                        color = background, rotation = -10f, outUs = duration),
                    Layer(name = "Title", kind = Kind.TEXT, text = "SIGNAL", color = -1, width = 800f, height = 220f, outUs = duration,
                        tracks = mapOf("opacity" to listOf(Key(0, 0f, intro), Key(800_000, 1f))))))
            "orbit" -> {
                val anchor = Layer(name = "Orbit control", kind = Kind.NULL, outUs = duration,
                    tracks = mapOf("rotation" to listOf(Key(0, 0f), Key(duration, 360f))))
                Scene(title = title, width = 720, height = 720, durationUs = duration, background = background,
                    layers = listOf(anchor,
                        Layer(name = "Orbit guide", kind = Kind.SHAPE, width = 440f, height = 440f, color = 0,
                            vector = VectorArt(strokeWidth = 3f, strokeColor = color), outUs = duration),
                        Layer(name = "Satellite", parent = anchor.id, x = 220f, width = 65f, height = 65f, color = color, outUs = duration),
                        Layer(name = "Wordmark", kind = Kind.TEXT, width = 640f, height = 180f, text = "ORBIT", color = -1, outUs = duration)))
            }
            "kinetic" -> Scene(title = title, width = 720, height = 900, durationUs = duration, background = background,
                layers = listOf("FRAME", "BY", "FRAME").mapIndexed { i, text ->
                    val y = (i - 1) * 115f
                    val t = i * 200_000L
                    Layer(name = "Line ${i + 1}", kind = Kind.TEXT, text = text, width = 680f, height = 200f,
                        fontSize = 110f, y = y, color = if (i == 1) color else -1, outUs = duration,
                        tracks = mapOf("y" to listOf(Key(t, y + 90, intro), Key(t + 600_000, y)),
                            "opacity" to listOf(Key(t, 0f), Key(t + 470_000, 1f))))
                })
            else -> Scene(title = title, width = 1080, height = 608, durationUs = duration, background = background,
                layers = listOf(
                    Layer(name = "Bar", shape = "rounded", x = -270f, y = 180f, width = 440f, height = 112f,
                        color = color, outUs = duration, tracks = mapOf("x" to listOf(Key(0, -800f, intro), Key(550_000, -270f)))),
                    Layer(name = "Caption", kind = Kind.TEXT, x = -270f, y = 180f, color = background, width = 410f, height = 110f,
                        text = "MOTION STUDIO", fontSize = 38f, outUs = duration,
                        tracks = mapOf("opacity" to listOf(Key(420_000, 0f), Key(790_000, 1f))))))
        }
    }
}
val templates = listOf(Template("signal", "Signal ident", "Intro", 0xFFC7F475.toInt()),
    Template("orbit", "Orbit loop", "Loop", 0xFF8FCBF6.toInt()),
    Template("kinetic", "Frame by frame", "Typography", 0xFFFFBEA2.toInt()),
    Template("lower", "Studio caption", "Lower third", 0xFFF3C879.toInt()))
