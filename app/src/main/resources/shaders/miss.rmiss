#version 460
#extension GL_EXT_ray_tracing : require

struct Payload {
    vec4 throughputAndDepth;
    vec4 radianceAndSeed;
    vec4 nextOriginAndStop;
    vec4 nextDirection;
};

layout(location = 0) rayPayloadInEXT Payload payload;

vec3 environment(vec3 direction) {
    float horizon = clamp(direction.y * 0.5 + 0.5, 0.0, 1.0);
    return mix(
        vec3(0.0020, 0.0025, 0.0035),
        vec3(0.0045, 0.0055, 0.0080),
        horizon
    );
}

void main() {
    vec3 direction = normalize(gl_WorldRayDirectionEXT);
    vec3 radiance = payload.throughputAndDepth.xyz
                  * environment(direction);

    payload.radianceAndSeed = vec4(
        radiance,
        payload.radianceAndSeed.w
    );
    payload.nextOriginAndStop.w = 1.0;
}
