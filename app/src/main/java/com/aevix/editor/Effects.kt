package com.aevix.editor

import kotlin.math.round

enum class EffectParameterType { CONTINUOUS, INTEGER }

data class EffectParam(
    val id: String,
    val title: String,
    val min: Float,
    val max: Float,
    val default: Float,
    val unit: String = "",
    val type: EffectParameterType = EffectParameterType.CONTINUOUS,
)

data class EffectSpec(
    val id: String,
    val title: String,
    val category: String,
    val opcode: Int,
    val params: List<EffectParam>,
    val version: Int = 1,
)

/** Independent Aevix IDs. Imported IDs require an explicitly verified compatibility mapping. */
object Effects {
    private fun param(id: String, title: String, min: Float, max: Float, default: Float, unit: String = "") =
        EffectParam(id, title, min, max, default, unit)
    private fun amount(default: Float = 1f) = param("amount", "Amount", 0f, 1f, default)
    private fun radius(default: Float, max: Float = 32f) = param("radius", "Radius", 0f, max, default, "px")
    private fun angle(default: Float = 0f) = param("angle", "Angle", -180f, 180f, default, "°")
    private fun speed(default: Float = 1f) = param("speed", "Speed", -20f, 20f, default, "Hz")
    private fun frequency(default: Float = 4f) = param("frequency", "Frequency", 0.1f, 32f, default, "cycles")
    private fun progress(default: Float = 0.5f) = param("progress", "Progress", 0f, 1f, default)
    private fun threshold(default: Float = 0.5f) = param("threshold", "Threshold", 0f, 1f, default)
    private fun softness(default: Float = 0.1f) = param("softness", "Softness", 0f, 0.5f, default)
    private fun integer(id: String, title: String, min: Float, max: Float, default: Float) =
        EffectParam(id, title, min, max, default, type = EffectParameterType.INTEGER)
    private fun count(default: Float = 5f) = integer("count", "Divisions", 1f, 32f, default)
    private fun seed() = integer("seed", "Seed", 0f, 9999f, 0f)
    private fun spec(opcode: Int, id: String, title: String, category: String, vararg params: EffectParam) =
        EffectSpec(id, title, category, opcode, params.toList())

    val all = listOf(
        spec(1, "brightness_contrast", "Brightness & contrast", "Color",
            param("brightness", "Brightness", -1f, 1f, 0.1f), param("contrast", "Contrast", -1f, 2f, 0f)),
        spec(2, "exposure_gamma", "Exposure & gamma", "Color",
            param("exposure", "Exposure", -4f, 4f, 0.5f, "EV"), param("gamma", "Gamma", 0.2f, 5f, 1f)),
        spec(3, "hue_saturation", "Hue & saturation", "Color", angle(30f),
            param("saturation", "Saturation", 0f, 3f, 1f)),
        spec(4, "invert", "Invert", "Color", amount()),
        spec(5, "grayscale", "Grayscale", "Color", amount()),
        spec(6, "temperature", "Temperature & tint", "Color",
            param("warmth", "Warmth", -1f, 1f, 0.3f), param("tint", "Tint", -1f, 1f, 0f)),
        spec(7, "posterize", "Posterize", "Color", count(4f)),
        spec(8, "threshold", "Threshold", "Color", threshold(), softness(0.02f)),
        spec(9, "vignette", "Vignette", "Color", amount(0.65f), softness(0.3f)),
        spec(10, "rgb_split", "RGB split", "Color", radius(5f), angle()),
        spec(11, "highlight_shadow", "Highlights & shadows", "Color",
            param("highlights", "Highlights", -1f, 1f, 0.2f), param("shadows", "Shadows", -1f, 1f, 0.1f)),
        spec(12, "vibrance", "Vibrance", "Color", param("amount", "Amount", -1f, 1f, 0.4f)),
        spec(13, "duotone", "Duotone", "Color", angle(180f),
            param("highlights", "Highlight hue", -180f, 180f, 35f, "°"), amount(0.8f)),
        spec(14, "channel_mix", "Channel mix", "Color",
            param("red", "Red", 0f, 2f, 1.2f), param("green", "Green", 0f, 2f, 1f),
            param("blue", "Blue", 0f, 2f, 0.8f)),
        spec(15, "box_blur", "Box blur", "Blur", radius(5f)),
        spec(16, "gaussian_blur", "Gaussian blur", "Blur", radius(6f)),
        spec(17, "directional_blur", "Directional blur", "Blur", radius(12f), angle(30f)),
        spec(18, "zoom_blur", "Zoom blur", "Blur", amount(0.3f)),
        spec(19, "spin_blur", "Spin blur", "Blur", angle(20f)),
        spec(20, "sharpen", "Sharpen", "Blur",
            param("strength", "Strength", 0f, 3f, 0.7f), radius(1f, 8f)),
        spec(21, "glow", "Glow", "Light", radius(8f), amount(0.65f), threshold(0.35f)),
        spec(22, "drop_shadow", "Drop shadow", "Light", radius(8f),
            param("distance", "Distance", 0f, 64f, 6f, "px"), angle(45f)),
        spec(23, "edge_detect", "Edge detection", "Drawing", radius(1f, 8f), amount()),
        spec(24, "emboss", "Emboss", "Drawing", radius(2f, 8f), angle(45f), amount(0.75f)),
        spec(25, "outline", "Outline", "Drawing", radius(3f), amount()),
        spec(26, "feather", "Feather", "Matte", radius(6f), amount()),
        spec(27, "erode", "Erode matte", "Matte", radius(3f)),
        spec(28, "dilate", "Dilate matte", "Matte", radius(3f)),
        spec(29, "luma_key", "Luma key", "Matte", threshold(), softness()),
        spec(30, "chroma_key", "Chroma key", "Matte", angle(120f), threshold(0.2f), softness()),
        spec(31, "wipe", "Linear wipe", "Transition", progress(), angle(), softness(0.02f)),
        spec(32, "radial_wipe", "Radial wipe", "Transition", progress(), angle(-90f), softness(0.02f)),
        spec(33, "dissolve", "Dissolve", "Transition", progress(), seed()),
        spec(34, "blink", "Blink", "Motion", speed(2f), amount(), param("duty", "On fraction", 0f, 1f, 0.5f)),
        spec(35, "pulse", "Pulse", "Motion", speed(), amount(0.35f)),
        spec(36, "shake", "Shake", "Motion", radius(9f, 96f), speed(7f), seed()),
        spec(37, "oscillate", "Oscillate", "Motion", radius(12f, 96f), speed(), angle()),
        spec(38, "wave", "Wave", "Distortion", radius(12f, 96f), frequency(), speed()),
        spec(39, "ripple", "Ripple", "Distortion", radius(9f, 96f), frequency(6f), speed()),
        spec(40, "swirl", "Swirl", "Distortion", angle(100f), amount(0.65f)),
        spec(41, "bulge", "Bulge", "Distortion", param("strength", "Strength", -1f, 1f, 0.5f), amount(0.6f)),
        spec(42, "turbulence", "Turbulence", "Distortion", radius(12f, 96f), frequency(6f), seed()),
        spec(43, "mosaic", "Mosaic", "Distortion", param("size", "Block size", 1f, 128f, 12f, "px")),
        spec(44, "tiling", "Tiling", "Repeat", integer("count", "Columns", 1f, 32f, 2f), integer("rows", "Rows", 1f, 32f, 2f),
            param("mirror", "Mirror", 0f, 1f, 1f)),
        spec(45, "kaleidoscope", "Kaleidoscope", "Repeat", count(6f), angle()),
        spec(46, "mirror", "Mirror", "Repeat", angle(), progress()),
        spec(47, "film_grain", "Film grain", "Procedural", amount(0.15f), seed(), speed(12f)),
        spec(48, "checker", "Checker", "Procedural", count(8f), amount(0.6f)),
        spec(49, "stripes", "Stripes", "Procedural", count(8f), angle(45f), amount(0.65f)),
        spec(50, "halftone", "Halftone", "Procedural", param("size", "Cell size", 2f, 64f, 8f, "px"),
            angle(45f), amount()),
        spec(51, "clouds", "Clouds", "Procedural", frequency(5f), amount(0.5f), seed()),
        spec(52, "voronoi", "Voronoi", "Procedural", count(9f), amount(0.6f), seed()),
        spec(53, "stars", "Stars", "Procedural", count(14f), amount(0.7f), seed()),
        spec(54, "sphere_projection", "Sphere projection", "Geometry", angle(),
            param("radius", "Radius fraction", 0.1f, 1f, 0.95f), amount(0.6f)),
        spec(55, "cylinder_projection", "Cylinder projection", "Geometry", angle(),
            param("radius", "Radius fraction", 0.1f, 1f, 0.95f), amount(0.6f)),
        spec(56, "scanlines", "Scanlines", "Procedural",
            param("size", "Line spacing", 2f, 32f, 4f, "px"), amount(0.35f), speed(1f)),
    )

    private val byId = all.associateBy(EffectSpec::id)
    fun find(id: String): EffectSpec? = byId[id]

    /** Pixel parameters are authored in project units and scaled into layer texture pixels. */
    fun append(effect: Effect, timeUs: Long, output: MutableList<Float>, pixelScale: Float = 1f): Boolean {
        if (!effect.enabled) return false
        val spec = find(effect.type) ?: return false
        require(pixelScale.isFinite() && pixelScale > 0f) { "Invalid effect texture scale" }
        output += spec.opcode.toFloat()
        for (i in 0..2) {
            val parameter = spec.params.getOrNull(i)
            if (parameter == null) {
                output += 0f
                continue
            }
            val value = evaluate(effect.tracks[parameter.id].orEmpty(), timeUs,
                effect.params[parameter.id]?.takeIf(Float::isFinite) ?: parameter.default,
            ).takeIf(Float::isFinite)?.coerceIn(parameter.min, parameter.max) ?: parameter.default
            output += when {
                parameter.unit == "px" -> (value * pixelScale).coerceAtMost(4096f)
                parameter.type == EffectParameterType.INTEGER -> round(value)
                else -> value
            }
        }
        return true
    }
}
