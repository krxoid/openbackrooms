
#version 450

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inTexCoord;

layout(location = 0) out vec3 fragmentNormal;
layout(location = 1) out vec2 fragmentTexCoord;

void main() {
    // Bypass the camera and push constants.
    gl_Position = vec4(
            inPosition.x / 6.0,
            inPosition.y / 2.0 - 1.0,
            0.5,
            1.0
    );

    fragmentNormal = inNormal;
    fragmentTexCoord = inTexCoord;
}
