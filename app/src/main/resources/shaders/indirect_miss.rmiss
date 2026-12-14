#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 2) rayPayloadInEXT vec3 indirectRadiance;

void main() {
    // Very low indoor ambient contribution for rays that escape geometry.
    indirectRadiance = vec3(0.015, 0.018, 0.022);
}
