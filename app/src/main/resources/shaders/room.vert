#version 450

layout(location = 0) in vec3 inPosition;
layout(location = 1) in vec3 inNormal;
layout(location = 2) in vec2 inTexCoord;

layout(push_constant) uniform Scene {
    mat4 viewProjection;
    vec4 lightDirection;
    vec4 lightColorIntensity;
    vec4 cameraPosition;
    vec4 materialAlbedoRoughness;
} scene;

layout(location = 0) out vec3 fragmentPosition;
layout(location = 1) out vec3 fragmentNormal;
layout(location = 2) out vec2 fragmentTexCoord;

void main() {
    fragmentPosition = inPosition;
    fragmentNormal = normalize(inNormal);
    fragmentTexCoord = inTexCoord;

    gl_Position = scene.viewProjection * vec4(inPosition, 1.0);
}