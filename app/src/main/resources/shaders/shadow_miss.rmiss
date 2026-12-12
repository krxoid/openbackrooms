#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 1) rayPayloadInEXT bool shadowed;

void main() {
    // A missed shadow ray means the light is visible.
    shadowed = false;
}