
#version 450

layout(location = 0) in vec3 fragmentNormal;
layout(location = 1) in vec2 fragmentTexCoord;

layout(location = 0) out vec4 outColor;

void main() {
    vec3 normal = normalize(fragmentNormal);

    if (abs(normal.y) < 0.5) {
        normal = -normal;
    }

    vec3 lightDirection = normalize(vec3(-0.4, 0.8, 0.3));

    float diffuse = max(dot(normal, lightDirection), 0.0);
    float ambient = 0.38;
    float lighting = ambient + diffuse * 0.62;

    vec3 wallColor = vec3(0.72, 0.65, 0.43);

    if (normal.y > 0.5) {
        wallColor = vec3(0.48, 0.43, 0.30);
    } else if (normal.y < -0.5) {
        wallColor = vec3(0.62, 0.57, 0.43);
    }

    float variation = 0.97
    + 0.03 * sin(fragmentTexCoord.x * 18.0)
    * sin(fragmentTexCoord.y * 18.0);

    outColor = vec4(wallColor * lighting * variation, 1.0);
}
