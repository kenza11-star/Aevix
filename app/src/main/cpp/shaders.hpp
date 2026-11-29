#pragma once

namespace shaders {
inline constexpr const char* vertex = R"glsl(#version 300 es
uniform vec2 uOrigin;
uniform vec2 uEdgeX;
uniform vec2 uEdgeY;
uniform bool uWindow;
out vec2 vUv;
void main() {
    vec2 corner = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vUv = corner;
    vec2 p = (uOrigin + corner.x * uEdgeX + corner.y * uEdgeY) * 2.0 - 1.0;
    gl_Position = vec4(p.x, uWindow ? -p.y : p.y, 0.0, 1.0);
}
)glsl";

inline constexpr const char* composite = R"glsl(#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
uniform highp sampler2D uSource;
uniform highp sampler2D uCoverage;
uniform highp sampler2D uBackdrop;
uniform vec2 uCanvas;
uniform float uOpacity;
uniform bool uClipped;
uniform int uBlend;
out vec4 outColor;

void main() {
    vec4 src = texture(uSource, vUv) * uOpacity;
    vec2 point = gl_FragCoord.xy / uCanvas;
    if (uClipped) src *= texture(uCoverage, point).r;
    if (uBlend == 0) {
        outColor = src;
        return;
    }
    vec4 dst = texture(uBackdrop, point);
    vec3 cs = src.a > 0.00001 ? src.rgb / src.a : vec3(0.0);
    vec3 cd = dst.a > 0.00001 ? dst.rgb / dst.a : vec3(0.0);
    vec3 mixed = vec3(0.0);
    if (uBlend == 1) mixed = min(cs + cd, vec3(1.0));
    if (uBlend == 2) mixed = cs * cd;
    if (uBlend == 3) mixed = cs + cd - cs * cd;
    if (uBlend == 4) mixed = abs(cs - cd);
    vec3 rgb = src.rgb * (1.0 - dst.a) + dst.rgb * (1.0 - src.a) + mixed * src.a * dst.a;
    outColor = vec4(rgb, src.a + dst.a * (1.0 - src.a));
}
)glsl";

inline constexpr const char* coverage = R"glsl(#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
uniform highp sampler2D uSource;
uniform vec2 uMaskOrigin;
uniform vec2 uMaskInverseX;
uniform vec2 uMaskInverseY;
uniform float uOpacity;
out vec4 outColor;

void main() {
    vec2 p = vUv - uMaskOrigin;
    vec2 uv = vec2(dot(p, uMaskInverseX), dot(p, uMaskInverseY));
    float alpha = 0.0;
    if (all(greaterThanEqual(uv, vec2(0.0))) && all(lessThanEqual(uv, vec2(1.0)))) {
        alpha = texture(uSource, uv).a * uOpacity;
    }
    outColor = vec4(alpha);
}
)glsl";

inline constexpr const char* present = R"glsl(#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
uniform highp sampler2D uSource;
uniform int uMatte;
out vec4 outColor;

void main() {
    vec4 src = texture(uSource, vUv);
    vec3 matte = vec3(0.0);
    if (uMatte == 1) {
        vec2 tiles = floor(gl_FragCoord.xy / 12.0);
        matte = vec3(mix(0.20, 0.29, mod(tiles.x + tiles.y, 2.0)));
    }
    if (uMatte == 2) matte = vec3(0.09, 0.10, 0.11);
    outColor = vec4(src.rgb + matte * (1.0 - src.a), 1.0);
}
)glsl";

inline constexpr const char* effects = R"glsl(#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
uniform highp sampler2D uSource;
uniform vec2 uSize;
uniform vec2 uAxis;
uniform vec3 uParams;
uniform float uSeconds;
uniform int uOp;
out vec4 outColor;

const float PI = 3.14159265358979;
const float TAU = 2.0 * PI;
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

vec4 sampleInside(vec2 uv) {
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return vec4(0.0);
    return texture(uSource, uv);
}

vec3 straight(vec4 color) {
    return color.a > 0.00001 ? color.rgb / color.a : vec3(0.0);
}

vec4 premultiply(vec3 color, float alpha) {
    return vec4(clamp(color, 0.0, 1.0) * alpha, alpha);
}

vec4 over(vec4 front, vec4 back) {
    return front + back * (1.0 - front.a);
}

vec2 heading(float radians) {
    return vec2(cos(radians), sin(radians));
}

vec2 rotate(vec2 point, float turn) {
    vec2 h = heading(turn);
    return mat2(h.x, h.y, -h.y, h.x) * point;
}

float ramp(float value, float edge, float softness) {
    return softness <= 0.0001 ? step(edge, value) : smoothstep(edge - softness, edge + softness, value);
}

vec3 hue(float degrees) {
    vec3 sectors = abs(mod(degrees / 60.0 + vec3(0.0, 4.0, 2.0), 6.0) - 3.0);
    return clamp(sectors - 1.0, 0.0, 1.0);
}

uint hash(uint bits) {
    bits ^= bits >> 16u;
    bits *= 0x7feb352du;
    bits ^= bits >> 15u;
    bits *= 0x846ca68bu;
    return bits ^ (bits >> 16u);
}

float randomValue(vec2 cell, float seed) {
    ivec2 coord = ivec2(floor(cell));
    uint bits = uint(coord.x) ^ (uint(coord.y) * 0x9e3779b9u) ^ (uint(int(seed)) * 0x85ebca6bu);
    return float(hash(bits) & 0xffffffu) / 16777216.0;
}

float noise(vec2 point, float seed) {
    vec2 cell = floor(point);
    vec2 blend = fract(point);
    blend = blend * blend * (3.0 - 2.0 * blend);
    float top = mix(randomValue(cell, seed), randomValue(cell + vec2(1.0, 0.0), seed), blend.x);
    float bottom = mix(randomValue(cell + vec2(0.0, 1.0), seed), randomValue(cell + 1.0, seed), blend.x);
    return mix(top, bottom, blend.y);
}

vec4 lineBlur(vec2 uv, vec2 offset, bool gaussian) {
    vec4 sum = vec4(0.0);
    float weights = 0.0;
    for (int i = -4; i <= 4; ++i) {
        float t = float(i) / 4.0;
        float weight = gaussian ? exp(-3.0 * t * t) : 1.0;
        sum += sampleInside(uv + t * offset) * weight;
        weights += weight;
    }
    return sum / weights;
}

vec4 softDisk(vec2 uv, float radius, float lumaThreshold) {
    vec4 sum = vec4(0.0);
    for (int i = 0; i < 13; ++i) {
        float t = float(i);
        vec2 offset = heading(t * 2.39996323) * sqrt(t / 12.0) * radius / uSize;
        vec4 color = sampleInside(uv + offset);
        if (lumaThreshold > 0.0) color *= ramp(dot(straight(color), LUMA), lumaThreshold, 0.05);
        sum += color;
    }
    return sum / 13.0;
}

vec4 changeMatte(vec2 uv, float radius, bool expand) {
    vec4 selected = sampleInside(uv);
    for (int ring = 1; ring <= 3; ++ring) {
        for (int i = 0; i < 8; ++i) {
            vec2 offset = heading(float(i) * TAU / 8.0) * (float(ring) / 3.0) * radius / uSize;
            vec4 candidate = sampleInside(uv + offset);
            if ((expand && candidate.a > selected.a) || (!expand && candidate.a < selected.a)) {
                selected = candidate;
            }
        }
    }
    return selected;
}

float boundaries(vec2 uv, float radius) {
    vec2 px = vec2(radius / uSize.x, 0.0);
    vec2 py = vec2(0.0, radius / uSize.y);
    vec4 dx = sampleInside(uv + px) - sampleInside(uv - px);
    vec4 dy = sampleInside(uv + py) - sampleInside(uv - py);
    float gx = dot(dx.rgb, LUMA) + 0.5 * dx.a;
    float gy = dot(dy.rgb, LUMA) + 0.5 * dy.a;
    return length(vec2(gx, gy));
}

vec4 applyEffect() {
    vec2 uv = vUv;
    vec2 centered = uv - 0.5;
    vec4 original = sampleInside(uv);
    vec3 rgb = straight(original);
    float luminance = dot(rgb, LUMA);
    float a = uParams.x, b = uParams.y, c = uParams.z;
    if (uOp == 1) {
        return premultiply((rgb - 0.5) * max(0.0, 1.0 + b) + 0.5 + a, original.a);
    }
    if (uOp == 2) {
        return premultiply(pow(max(rgb * exp2(a), vec3(0.0)), vec3(1.0 / max(b, 0.2))), original.a);
    }
    if (uOp == 3) {
        vec3 yiq = vec3(dot(rgb, vec3(0.299, 0.587, 0.114)),
            dot(rgb, vec3(0.596, -0.274, -0.322)), dot(rgb, vec3(0.211, -0.523, 0.312)));
        vec2 iq = rotate(yiq.yz, radians(a)) * b;
        rgb = yiq.x + vec3(dot(iq, vec2(0.956, 0.621)), dot(iq, vec2(-0.272, -0.647)),
            dot(iq, vec2(-1.106, 1.703)));
        return premultiply(rgb, original.a);
    }
    if (uOp == 4) return premultiply(mix(rgb, 1.0 - rgb, a), original.a);
    if (uOp == 5) return premultiply(mix(rgb, vec3(luminance), a), original.a);
    if (uOp == 6) return premultiply(rgb + vec3(a, b, -a) * 0.25, original.a);
    if (uOp == 7) {
        float levels = max(1.0, round(a) - 1.0);
        return premultiply(round(rgb * levels) / levels, original.a);
    }
    if (uOp == 8) return premultiply(vec3(ramp(luminance, a, b)), original.a);
    if (uOp == 9) {
        float vignette = smoothstep(max(0.0, 0.6 - b * 1.5), 0.72, length(centered));
        return vec4(original.rgb * (1.0 - vignette * a), original.a);
    }
    if (uOp == 10) {
        vec2 offset = a * heading(radians(b)) / uSize;
        vec4 red = sampleInside(uv + offset);
        vec4 blue = sampleInside(uv - offset);
        float alpha = max(original.a, max(red.a, blue.a));
        return vec4(red.r, original.g, blue.b, alpha);
    }
    if (uOp == 11) {
        float change = (a * luminance * luminance + b * (1.0 - luminance) * (1.0 - luminance)) * 0.45;
        return premultiply(rgb + change, original.a);
    }
    if (uOp == 12) {
        float range = max(rgb.r, max(rgb.g, rgb.b)) - min(rgb.r, min(rgb.g, rgb.b));
        return premultiply(luminance + (rgb - luminance) * (1.0 + a * (1.0 - range)), original.a);
    }
    if (uOp == 13) {
        vec3 gradient = mix(hue(a) * 0.3, mix(hue(b), vec3(1.0), 0.35), luminance);
        return premultiply(mix(rgb, gradient, c), original.a);
    }
    if (uOp == 14) return premultiply(rgb * uParams, original.a);
    if (uOp == 15 || uOp == 16) return lineBlur(uv, a * uAxis / uSize, uOp == 16);
    if (uOp == 17) return lineBlur(uv, a * heading(radians(b)) / uSize, true);
    if (uOp == 18 || uOp == 19) {
        vec4 sum = vec4(0.0);
        for (int i = 0; i < 9; ++i) {
            float t = float(i) / 8.0;
            vec2 offset = uOp == 18 ? centered * (1.0 - a * t) : rotate(centered, radians(a) * (t - 0.5));
            sum += sampleInside(offset + 0.5);
        }
        return sum / 9.0;
    }
    if (uOp == 20) {
        vec3 blur = straight(softDisk(uv, b, 0.0));
        return premultiply(rgb + a * (rgb - blur), original.a);
    }
    if (uOp == 21) {
        vec4 bloom = softDisk(uv, a, c) * b;
        vec4 halo = over(original, bloom);
        return vec4(min(halo.rgb + bloom.rgb * original.a, vec3(halo.a)), halo.a);
    }
    if (uOp == 22) {
        vec2 offset = b * heading(radians(c)) / uSize;
        float alpha = softDisk(uv - offset, a, 0.0).a * 0.72;
        return over(original, vec4(0.0, 0.0, 0.0, alpha));
    }
    if (uOp == 23) return premultiply(mix(rgb, vec3(boundaries(uv, a)), b), original.a);
    if (uOp == 24) {
        vec2 offset = heading(radians(b)) * a / uSize;
        float highlight = dot(sampleInside(uv - offset).rgb - sampleInside(uv + offset).rgb, LUMA);
        return premultiply(mix(rgb, vec3(0.5 + highlight * 0.5), c), original.a);
    }
    if (uOp == 25) {
        float alpha = changeMatte(uv, a, true).a * b;
        return over(original, vec4(vec3(alpha), alpha));
    }
    if (uOp == 26) return mix(original, softDisk(uv, a, 0.0), b);
    if (uOp == 27) return premultiply(rgb, changeMatte(uv, a, false).a);
    if (uOp == 28) return changeMatte(uv, a, true);
    if (uOp == 29) return original * ramp(luminance, a, b);
    if (uOp == 30) {
        vec3 key = hue(a);
        float separation = length((rgb - luminance) - (key - dot(key, LUMA))) / sqrt(3.0);
        return original * ramp(separation, b, c);
    }
    if (uOp == 31 || uOp == 32) {
        if (a <= 0.0) return vec4(0.0);
        if (a >= 1.0) return original;
        vec2 axis = heading(radians(b));
        float position = dot(centered, axis) / (abs(axis.x) + abs(axis.y)) + 0.5;
        if (uOp == 32) position = fract((atan(centered.y, centered.x) - radians(b)) / TAU);
        return original * (1.0 - ramp(position, a, c));
    }
    if (uOp == 33) return original * float(randomValue(floor(uv * uSize), b) < a);
    if (uOp == 34) {
        float phase = fract(uSeconds * a);
        return original * (1.0 - b * step(c, phase));
    }
    if (uOp == 35) return original * (1.0 - b * (0.5 - 0.5 * cos(uSeconds * a * TAU)));
    if (uOp == 36) {
        float tick = floor(uSeconds * b);
        vec2 jitter = vec2(randomValue(vec2(tick, 0.0), c), randomValue(vec2(tick, 1.0), c));
        return sampleInside(uv + (jitter * 2.0 - 1.0) * a / uSize);
    }
    if (uOp == 37) {
        vec2 offset = heading(radians(c)) * sin(uSeconds * b * TAU) * a / uSize;
        return sampleInside(uv + offset);
    }
    if (uOp == 38) {
        float displacement = sin(TAU * (b * uv.y - c * uSeconds));
        return sampleInside(uv + vec2(displacement * a / uSize.x, 0.0));
    }
    if (uOp == 39) {
        vec2 direction = centered / max(length(centered), 0.0001);
        float displacement = sin(TAU * (b * length(centered) - c * uSeconds));
        return sampleInside(uv + direction * displacement * a / uSize);
    }
    if (uOp == 40) {
        float turn = max(0.0, 1.0 - length(centered) / max(0.0001, b * 0.71));
        return sampleInside(0.5 + rotate(centered, radians(a) * turn * turn));
    }
    if (uOp == 41) {
        float strength = max(0.0, 1.0 - length(centered) / max(0.0001, b * 0.71));
        return sampleInside(0.5 + centered * (1.0 - a * strength));
    }
    if (uOp == 42) {
        vec2 offset = vec2(noise(uv * b, c), noise(uv * b + 11.0, c)) * 2.0 - 1.0;
        return sampleInside(uv + offset * a / uSize);
    }
    if (uOp == 43) {
        vec2 pixel = (floor(uv * uSize / a) + 0.5) * a;
        return sampleInside(min(pixel / uSize, vec2(1.0)));
    }
    if (uOp == 44) {
        vec2 position = uv * round(uParams.xy);
        vec2 tile = fract(position);
        vec2 mirror = mix(tile, 1.0 - tile, mod(floor(position), 2.0));
        return sampleInside(mix(tile, mirror, c));
    }
    if (uOp == 45) {
        float segment = TAU / max(2.0, round(a));
        float theta = abs(mod(atan(centered.y, centered.x) - radians(b), segment) - segment * 0.5);
        return sampleInside(0.5 + length(centered) * heading(theta + radians(b)));
    }
    if (uOp == 46) {
        vec2 axis = heading(radians(a));
        float distanceToLine = dot(centered, axis) - (b - 0.5);
        return sampleInside(uv - axis * 2.0 * max(0.0, distanceToLine));
    }
    if (uOp == 47) {
        float grain = randomValue(floor(uv * uSize), b + floor(uSeconds * c)) - 0.5;
        return premultiply(rgb + grain * a, original.a);
    }
    if (uOp == 48) {
        vec2 tile = floor(uv * round(a));
        float pattern = mod(tile.x + tile.y, 2.0);
        return premultiply(mix(rgb, vec3(pattern), b), original.a);
    }
    if (uOp == 49) {
        float stripe = step(0.5, fract(dot(centered, heading(radians(b))) * round(a)));
        return premultiply(mix(rgb, vec3(stripe), c), original.a);
    }
    if (uOp == 50) {
        vec2 tilted = rotate(centered * uSize, radians(b)) / a;
        vec2 cell = fract(tilted) - 0.5;
        vec2 samplePos = rotate((floor(tilted) + 0.5) * a, -radians(b)) / uSize + 0.5;
        float radius = sqrt(1.0 - dot(straight(sampleInside(samplePos)), LUMA)) * 0.55;
        float pattern = smoothstep(radius - 0.07, radius + 0.07, length(cell));
        return premultiply(mix(rgb, vec3(pattern), c), original.a);
    }
    if (uOp == 51) {
        vec2 p = uv * a;
        float cloud = (noise(p, c) + 0.5 * noise(p * 2.0, c) + 0.25 * noise(p * 4.0, c)) / 1.75;
        return premultiply(mix(rgb, vec3(cloud), b), original.a);
    }
    if (uOp == 52) {
        vec2 p = uv * round(a);
        vec2 cell = floor(p);
        float distanceToPoint = 2.0;
        for (int y = -1; y <= 1; ++y) {
            for (int x = -1; x <= 1; ++x) {
                vec2 adjacent = cell + vec2(float(x), float(y));
                vec2 point = adjacent + vec2(randomValue(adjacent, c), randomValue(adjacent, c + 31.0));
                distanceToPoint = min(distanceToPoint, length(point - p));
            }
        }
        return premultiply(mix(rgb, vec3(distanceToPoint), b), original.a);
    }
    if (uOp == 53) {
        vec2 p = uv * round(a);
        vec2 cell = floor(p);
        vec2 position = vec2(randomValue(cell, c), randomValue(cell, c + 31.0)) * 0.7 + 0.15;
        float radius = 0.06 + 0.09 * randomValue(cell, c + 57.0);
        float light = 1.0 - smoothstep(0.0, radius, length(fract(p) - position));
        return premultiply(mix(rgb, vec3(1.0), light * b), original.a);
    }
    if (uOp == 54 || uOp == 55) {
        vec2 p = centered * 2.0 / b;
        float radius = uOp == 54 ? length(p) : abs(p.x);
        if (radius > 1.0) return vec4(0.0);
        float depth = sqrt(max(0.0, 1.0 - radius * radius));
        float longitude = fract(atan(p.x, depth) / TAU + a / 360.0 + 0.5);
        float latitude = uOp == 54 ? asin(clamp(p.y, -1.0, 1.0)) / PI + 0.5 : uv.y;
        vec4 color = sampleInside(vec2(longitude, latitude));
        return vec4(color.rgb * mix(1.0, 0.3 + 0.7 * depth, c), color.a);
    }
    if (uOp == 56) {
        float line = 0.5 + 0.5 * cos(TAU * (uv.y * uSize.y / a - uSeconds * c));
        return vec4(original.rgb * (1.0 - b * line), original.a);
    }
    return original;
}

void main() {
    outColor = applyEffect();
}
)glsl";
}
