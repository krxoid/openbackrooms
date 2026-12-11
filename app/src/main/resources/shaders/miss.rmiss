
#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec3 hitColor;

void main() {
    vec3 direction = normalize(gl_WorldRayDirectionEXT);

    float horizon = clamp(direction.y * 0.5 + 0.5, 0.0, 1.0);

    vec3 bottomColor = vec3(0.035, 0.040, 0.050);
    vec3 topColor = vec3(0.12, 0.16, 0.20);

    hitColor = mix(bottomColor, topColor, horizon);
}
