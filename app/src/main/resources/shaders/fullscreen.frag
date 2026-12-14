
#version 460

layout(location = 0) in vec2 inUV;
layout(location = 0) out vec4 outColor;

layout(set = 0, binding = 0) uniform sampler2D rayTracingOutput;

const float EXPOSURE = 1.0;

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

void main() {
    vec3 hdr = texture(rayTracingOutput, inUV).rgb;

    hdr = max(hdr, vec3(0.0));
    hdr *= EXPOSURE;

    vec3 mapped = acesToneMap(hdr);
    mapped = colorGrade(mapped);

    outColor = vec4(mapped, 1.0);
}
