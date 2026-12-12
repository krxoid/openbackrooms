
#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec3 hitColor;
layout(location = 1) rayPayloadEXT bool shadowed;

hitAttributeEXT vec2 barycentrics;

const float PI = 3.14159265359;

layout(set = 0, binding = 2, std430) readonly buffer VertexBuffer {
    float vertexData[];
};

layout(set = 0, binding = 3, std430) readonly buffer IndexBuffer {
    uint indices[];
};

layout(set = 0, binding = 4, std430) readonly buffer TriangleMaterialBuffer {
    uint triangleMaterialIndices[];
};

layout(set = 0, binding = 5, std430) readonly buffer MaterialTextureLayerBuffer {
    uint materialTextureLayers[];
};

layout(set = 0, binding = 6) uniform sampler2DArray albedoTextures;
layout(set = 0, binding = 7) uniform sampler2DArray normalTextures;
layout(set = 0, binding = 8) uniform sampler2DArray roughnessTextures;
layout(set = 0, binding = 9) uniform sampler2DArray metallicTextures;
layout(set = 0, binding = 1)
uniform accelerationStructureEXT scene;


// GGX normal distribution function.
float distributionGGX(
    float NdotH,
    float roughness
) {
    float alpha = roughness * roughness;
    float alphaSquared = alpha * alpha;

    float denominator =
        NdotH * NdotH * (alphaSquared - 1.0) + 1.0;

    return alphaSquared /
        max(PI * denominator * denominator, 0.000001);
}


// Schlick-GGX geometry approximation.
float geometrySchlickGGX(
    float NdotV,
    float roughness
) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;

    return NdotV /
        max(NdotV * (1.0 - k) + k, 0.000001);
}


// Smith geometry function.
float geometrySmith(
    float NdotV,
    float NdotL,
    float roughness
) {
    return geometrySchlickGGX(NdotV, roughness) *
           geometrySchlickGGX(NdotL, roughness);
}


// Schlick Fresnel approximation.
vec3 fresnelSchlick(
    float cosTheta,
    vec3 F0
) {
    return F0 +
        (1.0 - F0) *
        pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}


void main() {
    uint triangle = uint(gl_PrimitiveID);
    uint firstIndex = triangle * 3u;

    uint i0 = indices[firstIndex];
    uint i1 = indices[firstIndex + 1u];
    uint i2 = indices[firstIndex + 2u];

    // Eight floats per vertex:
    // position (3), normal (3), UV (2).

    uint v0 = i0 * 8u;
    uint v1 = i1 * 8u;
    uint v2 = i2 * 8u;

    vec3 p0 = vec3(
        vertexData[v0],
        vertexData[v0 + 1u],
        vertexData[v0 + 2u]
    );

    vec3 p1 = vec3(
        vertexData[v1],
        vertexData[v1 + 1u],
        vertexData[v1 + 2u]
    );

    vec3 p2 = vec3(
        vertexData[v2],
        vertexData[v2 + 1u],
        vertexData[v2 + 2u]
    );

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

    vec2 uv0 = vec2(
        vertexData[v0 + 6u],
        vertexData[v0 + 7u]
    );

    vec2 uv1 = vec2(
        vertexData[v1 + 6u],
        vertexData[v1 + 7u]
    );

    vec2 uv2 = vec2(
        vertexData[v2 + 6u],
        vertexData[v2 + 7u]
    );

    // Interpolate the vertex attributes.
    float w = 1.0 - barycentrics.x - barycentrics.y;

    vec3 objectPosition =
        p0 * w +
        p1 * barycentrics.x +
        p2 * barycentrics.y;

    vec3 objectNormal = normalize(
        n0 * w +
        n1 * barycentrics.x +
        n2 * barycentrics.y
    );

    vec2 uv =
        uv0 * w +
        uv1 * barycentrics.x +
        uv2 * barycentrics.y;

    // Resolve material and texture layer.
    uint materialIndex = triangleMaterialIndices[triangle];
    uint textureLayer = materialTextureLayers[materialIndex];

    // Surface-specific texture tiling.
    float tiling = 4.0;

    if (textureLayer == 2u) {
        tiling = 10.0;
    } else if (textureLayer == 3u) {
        tiling = 3.0;
    }

    uv *= tiling;

    // Explicit LOD is used because ray tracing shaders do not
    // have fragment-shader implicit texture derivatives.
    vec3 albedo = textureLod(
        albedoTextures,
        vec3(uv, float(textureLayer)),
        0.0
    ).rgb;

    float roughness = textureLod(
        roughnessTextures,
        vec3(uv, float(textureLayer)),
        0.0
    ).r;

    float metallic = textureLod(
        metallicTextures,
        vec3(uv, float(textureLayer)),
        0.0
    ).r;

    roughness = clamp(roughness, 0.04, 1.0);
    metallic = clamp(metallic, 0.0, 1.0);

    // Construct tangent and bitangent from triangle geometry.
    vec3 edge1 = p1 - p0;
    vec3 edge2 = p2 - p0;

    vec2 deltaUV1 = uv1 - uv0;
    vec2 deltaUV2 = uv2 - uv0;

    float determinant =
        deltaUV1.x * deltaUV2.y -
        deltaUV1.y * deltaUV2.x;

    vec3 objectTangent;
    vec3 objectBitangent;

    if (abs(determinant) > 0.000001) {
        float inverseDeterminant = 1.0 / determinant;

        objectTangent =
            (edge1 * deltaUV2.y -
             edge2 * deltaUV1.y) * inverseDeterminant;

        objectBitangent =
            (edge2 * deltaUV1.x -
             edge1 * deltaUV2.x) * inverseDeterminant;
    } else {
        objectTangent = normalize(
            abs(objectNormal.y) < 0.999
                ? cross(vec3(0.0, 1.0, 0.0), objectNormal)
                : cross(vec3(1.0, 0.0, 0.0), objectNormal)
        );

        objectBitangent = cross(
            objectNormal,
            objectTangent
        );
    }

    // Orthonormalize the object-space tangent.
    objectTangent = normalize(
        objectTangent -
        objectNormal * dot(objectNormal, objectTangent)
    );

    float handedness =
        dot(
            cross(objectNormal, objectTangent),
            objectBitangent
        ) < 0.0 ? -1.0 : 1.0;

    // Transform the tangent frame into world space.
    mat3 objectToWorld = mat3(gl_ObjectToWorldEXT);
    mat3 normalMatrix = transpose(
        mat3(gl_WorldToObjectEXT)
    );

    vec3 worldNormal = normalize(
        normalMatrix * objectNormal
    );

    vec3 worldTangent = normalize(
        objectToWorld * objectTangent
    );

    worldTangent = normalize(
        worldTangent -
        worldNormal * dot(worldNormal, worldTangent)
    );

    vec3 worldBitangent = normalize(
        cross(worldNormal, worldTangent) * handedness
    );

    // Decode the tangent-space normal.

    // Decode tangent-space normal.
    vec3 tangentNormal = textureLod(
        normalTextures,
        vec3(uv, float(textureLayer)),
        0.0
    ).xyz * 2.0 - 1.0;

    tangentNormal = normalize(tangentNormal);

    // Transform tangent-space normal into world space.
    mat3 TBN = mat3(
        worldTangent,
        worldBitangent,
        worldNormal
    );

    vec3 N = normalize(TBN * tangentNormal);

    // World-space view and light directions.
    // World-space surface position.
    vec3 worldPosition = gl_ObjectToWorldEXT *
        vec4(objectPosition, 1.0);

    // World-space view and light directions.
    vec3 V = normalize(-gl_WorldRayDirectionEXT);
    vec3 L = normalize(vec3(-0.4, 0.8, 0.5));
    vec3 H = normalize(V + L);

    float NdotV = max(dot(N, V), 0.0001);
    float NdotL = max(dot(N, L), 0.0);
    float NdotH = max(dot(N, H), 0.0);
    float HdotV = max(dot(H, V), 0.0);

    // Dielectric F0 is approximately 0.04.
    vec3 F0 = mix(
        vec3(0.04),
        albedo,
        metallic
    );

    // Cook-Torrance BRDF.
    vec3 F = fresnelSchlick(HdotV, F0);

    float D = distributionGGX(NdotH, roughness);

    float G = geometrySmith(
        NdotV,
        NdotL,
        roughness
    );

    vec3 numerator = D * G * F;

    float denominator =
        max(4.0 * NdotV * max(NdotL, 0.0001), 0.0001);

    vec3 specular = numerator / denominator;

    // Energy-conserving diffuse contribution.
    vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);

    vec3 diffuse = kD * albedo / PI;

    // Directional light radiance.
    vec3 lightRadiance = vec3(3.0);
// Assume the light is blocked until the visibility ray misses.
shadowed = true;

if (NdotL > 0.0) {
    // Offset the origin to avoid intersecting the surface itself.
    vec3 shadowOrigin =
        worldPosition + worldNormal * 0.01;

    traceRayEXT(
        scene,
        gl_RayFlagsOpaqueEXT |
        gl_RayFlagsTerminateOnFirstHitEXT |
        gl_RayFlagsSkipClosestHitShaderEXT,
        0xFF,
        0,
        0,
        0,
        shadowOrigin,
        0.001,
        L,
        1000.0,
        1
    );
}

vec3 directLighting = vec3(0.0);

if (!shadowed) {
    directLighting =
        (diffuse + specular) *
        lightRadiance *
        NdotL;
}

    // Temporary indoor ambient approximation.
    vec3 ambientLighting = albedo * 0.20;

    // Final linear HDR lighting result.
    hitColor = directLighting + ambientLighting;
}
