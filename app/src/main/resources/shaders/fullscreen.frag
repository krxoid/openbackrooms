#version 460

layout(location = 0) in vec2 inUV;
layout(location = 0) out vec4 outColor;

layout(set = 0, binding = 0) uniform sampler2D rayTracingOutput;

const float EXPOSURE = 1.0;
const float BLOOM_THRESHOLD = 1.2;
const float BLOOM_STRENGTH = 0.035;

float luminance(vec3 color) {
    return dot(color, vec3(0.2126, 0.7152, 0.0722));
}

// Newly visible/disoccluded pixels start with very little temporal history.
// A depth- and colour-aware spatial filter cleans those pixels while they
// accumulate, and fades out completely once history is established so the
// converged image is not blurred.
vec3 loadDenoisedRadiance(vec2 uv) {
    vec2 bufferSize = vec2(textureSize(rayTracingOutput, 0));
    ivec2 center = clamp(
            ivec2(floor(uv * bufferSize)),
            ivec2(0),
            ivec2(bufferSize) - 1
    );
    ivec2 maximumPixel = ivec2(bufferSize) - 1;

    vec4 centerValue = texelFetch(rayTracingOutput, center, 0);
    vec3 centerColor = max(centerValue.rgb, vec3(0.0));
    uint centerPacked = uint(round(centerValue.a));
    uint centerSamples = centerPacked & 1023u;
    float confidence = 1.0 - smoothstep(8.0, 40.0, float(centerSamples));
    if (confidence <= 0.0) {
        return centerColor;
    }

    uint centerDepth = centerPacked >> 10;
    float centerLuma = luminance(centerColor);
    float rangeSigma = max(0.04, 0.30 * centerLuma);

    vec3 sum = vec3(0.0);
    float weightSum = 0.0;

    for (int y = -2; y <= 2; y++) {
        for (int x = -2; x <= 2; x++) {
            ivec2 pixel = clamp(center + ivec2(x, y), ivec2(0), maximumPixel);
            vec4 value = texelFetch(rayTracingOutput, pixel, 0);
            uint packed = uint(round(value.a));
            uint depth = packed >> 10;

            int depthDifference = abs(int(depth) - int(centerDepth));
            float pixelDistance = float(max(abs(x), abs(y)));
            float depthWeight = exp(
                    -float(depthDifference) / (4.0 + 5.0 * pixelDistance)
            );
            if (depthWeight < 0.02) {
                continue;
            }

            vec3 color = max(value.rgb, vec3(0.0));
            float lumaDifference = abs(luminance(color) - centerLuma);
            float rangeWeight = exp(
                    -lumaDifference / (rangeSigma * (1.0 + 0.5 * pixelDistance))
            );
            float spatialWeight = exp(
                    -0.5 * float(x * x + y * y) / 1.8
            );
            float weight = depthWeight * rangeWeight * spatialWeight;

            sum += color * weight;
            weightSum += weight;
        }
    }

    vec3 filtered = weightSum > 0.0
            ? sum / weightSum
            : centerColor;
    return mix(centerColor, filtered, 0.85 * confidence);
}

vec3 acesToneMap(vec3 color) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;

    return clamp(
            (color * (a * color + b)) /
            (color * (c * color + d) + e),
            0.0,
            1.0
    );
}

vec3 colorGrade(vec3 color) {
    // Slightly warm fluorescent office character.
    color *= vec3(1.035, 1.0, 0.955);

    // Preserve natural color while avoiding excessive saturation.
    float luminance = dot(
            color,
            vec3(0.2126, 0.7152, 0.0722)
    );

    color = mix(
            vec3(luminance),
            color,
            1.06
    );

    return color;
}

vec3 sampleBloom(vec2 uv, vec2 texel) {
    vec3 bloom = vec3(0.0);

    // Two rotated rings of four taps give a smooth glow without the
    // texture traffic of a dense bloom disc.
    for (int i = 0; i < 8; i++) {
        float angle = float(i) * 2.39996323;
        float radius = (i % 2 == 0) ? 4.0 : 8.0;

        vec2 offset = vec2(cos(angle), sin(angle)) * texel * radius;
        vec3 sampleColor = texture(rayTracingOutput, uv + offset).rgb;
        bloom += max(sampleColor - vec3(BLOOM_THRESHOLD), vec3(0.0));
    }

    return bloom / 8.0;
}

void main() {
    vec2 texel = 1.0 / vec2(textureSize(rayTracingOutput, 0));

    vec3 hdr = loadDenoisedRadiance(inUV);
    hdr = max(hdr, vec3(0.0));
    hdr *= EXPOSURE;

    hdr += sampleBloom(inUV, texel) * BLOOM_STRENGTH;

    vec3 mapped = acesToneMap(hdr);
    mapped = colorGrade(mapped);

    outColor = vec4(mapped, 1.0);
}
