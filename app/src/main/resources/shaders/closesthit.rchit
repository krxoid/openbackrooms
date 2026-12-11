
#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec3 hitColor;

hitAttributeEXT vec2 barycentrics;

layout(set = 0, binding = 2, std430) readonly buffer VertexBuffer {
    float vertexData[];
};

layout(set = 0, binding = 3, std430) readonly buffer IndexBuffer {
    uint indices[];
};

void main() {
    uint firstIndex = uint(gl_PrimitiveID) * 3u;

    uint i0 = indices[firstIndex + 0u];
    uint i1 = indices[firstIndex + 1u];
    uint i2 = indices[firstIndex + 2u];

    // Each packed vertex contains 8 floats:
    // position (3), normal (3), texture coordinates (2).

    uint v0 = i0 * 8u;
    uint v1 = i1 * 8u;
    uint v2 = i2 * 8u;

    vec3 n0 = vec3(
        vertexData[v0 + 3u],
        vertexData[v0 + 4u],
        vertexData[v0 + 5u]
    );

    vec3 n1 = vec3(
        vertexData[v1 + 3u],
        vertexData[v1 + 4u],
        vertexData[v1 + 5u]
    );

    vec3 n2 = vec3(
        vertexData[v2 + 3u],
        vertexData[v2 + 4u],
        vertexData[v2 + 5u]
    );

    float w = 1.0 - barycentrics.x - barycentrics.y;

    vec3 objectNormal = normalize(
        n0 * w +
        n1 * barycentrics.x +
        n2 * barycentrics.y
    );

    vec3 worldNormal = normalize(
        transpose(mat3(gl_WorldToObjectEXT)) * objectNormal
    );

    vec3 lightDirection = normalize(vec3(-0.4, 0.8, 0.5));

    float diffuse = max(dot(worldNormal, lightDirection), 0.0);
    float lighting = 0.18 + diffuse * 0.82;

    vec3 albedo = vec3(0.78, 0.72, 0.58);

    hitColor = albedo * lighting;
}
