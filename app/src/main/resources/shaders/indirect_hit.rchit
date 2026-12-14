#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 2) rayPayloadInEXT vec3 indirectRadiance;

layout(set = 0, binding = 2, std430) readonly buffer VertexBuffer {
    float vertices[];
};

layout(set = 0, binding = 3, std430) readonly buffer IndexBuffer {
    uint indices[];
};

layout(set = 0, binding = 4, std430) readonly buffer TriangleMaterialBuffer {
    uint triangleMaterialIndices[];
};

layout(set = 0, binding = 5, std430) readonly buffer MaterialLayerBuffer {
    uint materialTextureLayers[];
};

layout(set = 0, binding = 6) uniform sampler2DArray albedoTextures;

layout(set = 0, binding = 10, std430) readonly buffer MetadataBuffer {
    uint metadata[];
};

layout(set = 0, binding = 11, std430) readonly buffer MaterialEmissionBuffer {
    vec4 materialEmissions[];
};

hitAttributeEXT vec2 hitAttributes;

void main() {
    uint metadataBase = uint(gl_InstanceCustomIndexEXT) * 9u;

    uint vertexOffset = metadata[metadataBase];
    uint indexOffset = metadata[metadataBase + 2u];
    uint triangleMaterialOffset = metadata[metadataBase + 4u];
    uint materialLayerOffset = metadata[metadataBase + 6u];
    uint emissionOffset = metadata[metadataBase + 8u];

    uint triangle = uint(gl_PrimitiveID);
    uint firstIndex = indexOffset + triangle * 3u;

    uint i0 = indices[firstIndex];
    uint i1 = indices[firstIndex + 1u];
    uint i2 = indices[firstIndex + 2u];

    uint v0 = (vertexOffset + i0) * 8u;
    uint v1 = (vertexOffset + i1) * 8u;
    uint v2 = (vertexOffset + i2) * 8u;

    vec2 uv0 = vec2(vertices[v0 + 6u], vertices[v0 + 7u]);
    vec2 uv1 = vec2(vertices[v1 + 6u], vertices[v1 + 7u]);
    vec2 uv2 = vec2(vertices[v2 + 6u], vertices[v2 + 7u]);

    vec3 barycentrics = vec3(
        1.0 - hitAttributes.x - hitAttributes.y,
        hitAttributes.x,
        hitAttributes.y
    );

    vec2 uv = uv0 * barycentrics.x
            + uv1 * barycentrics.y
            + uv2 * barycentrics.z;

    uint materialIndex =
        triangleMaterialIndices[triangleMaterialOffset + triangle];

    uint textureLayer =
        materialTextureLayers[materialLayerOffset + materialIndex];

    vec3 albedo = texture(
        albedoTextures,
        vec3(uv, float(textureLayer))
    ).rgb;

    vec4 emission =
        materialEmissions[emissionOffset + materialIndex];

    // A small diffuse return plus actual material emission.
    // No further ray tracing occurs at this bounce.
    indirectRadiance =
        albedo * 0.12 +
        emission.rgb * emission.a;
}
