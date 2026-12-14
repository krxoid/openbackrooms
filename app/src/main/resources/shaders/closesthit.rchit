
#version 460
#extension GL_EXT_ray_tracing : require

layout(location = 0) rayPayloadInEXT vec3 hitColor;
layout(location = 1) rayPayloadEXT bool shadowed;
layout(location = 2) rayPayloadEXT vec3 indirectRadiance;

layout(set = 0, binding = 1) uniform accelerationStructureEXT topLevelAS;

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
layout(set = 0, binding = 7) uniform sampler2DArray normalTextures;
layout(set = 0, binding = 8) uniform sampler2DArray roughnessTextures;
layout(set = 0, binding = 9) uniform sampler2DArray metallicTextures;

layout(set = 0, binding = 10, std430) readonly buffer MetadataBuffer {
    uint metadata[];
};

layout(set = 0, binding = 11, std430) readonly buffer MaterialEmissionBuffer {
    vec4 materialEmissions[];
};

struct AreaLight {
    vec4 position;
    vec4 right;
    vec4 up;
    vec4 radiance;
};

layout(set = 0, binding = 12, std430) readonly buffer LightBuffer {
    uint lightCount;
    uint lightPadding0;
    uint lightPadding1;
    uint lightPadding2;
    AreaLight lights[];
};

hitAttributeEXT vec2 hitAttributes;

const float PI = 3.14159265359;
const float EPSILON = 0.0001;
const int SHADOW_SAMPLES = 4;

vec3 fresnelSchlick(float cosTheta, vec3 F0) {
    return F0 + (1.0 - F0) *
        pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

float distributionGGX(vec3 N, vec3 H, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;
    float NdotH = max(dot(N, H), 0.0);
    float denominator = NdotH * NdotH * (a2 - 1.0) + 1.0;

    return a2 / max(PI * denominator * denominator, EPSILON);
}

float geometrySchlickGGX(float NdotV, float roughness) {
    float r = roughness + 1.0;
    float k = r * r / 8.0;

    return NdotV / max(NdotV * (1.0 - k) + k, EPSILON);
}

float geometrySmith(vec3 N, vec3 V, vec3 L, float roughness) {
    return geometrySchlickGGX(max(dot(N, V), 0.0), roughness)
         * geometrySchlickGGX(max(dot(N, L), 0.0), roughness);
}

float traceShadow(vec3 origin, vec3 direction, float maxDistance) {
    // Assume occluded unless the ray misses everything.
    shadowed = true;

    traceRayEXT(
        topLevelAS,
        gl_RayFlagsOpaqueEXT |
        gl_RayFlagsTerminateOnFirstHitEXT |
        gl_RayFlagsSkipClosestHitShaderEXT,
        0xFF,
        0,
        0,
        1,
        origin,
        0.01,
        direction,
        maxDistance,
        1
    );

    return shadowed ? 0.0 : 1.0;
}

vec3 traceIndirect(vec3 origin, vec3 direction) {
    indirectRadiance = vec3(0.0);

    traceRayEXT(
        topLevelAS,
        gl_RayFlagsOpaqueEXT |
        gl_RayFlagsCullBackFacingTrianglesEXT,
        0xFF,
        1,
        0,
        2,
        origin,
        0.01,
        direction,
        1000.0,
        2
    );

    return indirectRadiance;
}

float softShadow(vec3 position, vec3 normal, vec3 lightDirection) {
    vec3 tangentCandidate =
        cross(lightDirection, vec3(0.0, 0.0, 1.0));

    if (dot(tangentCandidate, tangentCandidate) < 0.0001) {
        tangentCandidate =
            cross(lightDirection, vec3(0.0, 1.0, 0.0));
    }

    vec3 tangent = normalize(tangentCandidate);

    vec3 bitangent = normalize(cross(lightDirection, tangent));

    const vec2 offsets[4] = vec2[](
        vec2(-0.5, -0.5),
        vec2( 0.5, -0.5),
        vec2(-0.5,  0.5),
        vec2( 0.5,  0.5)
    );

    const float angularRadius = 0.012;

    float visibility = 0.0;

    for (int i = 0; i < SHADOW_SAMPLES; i++) {
        vec3 sampleDirection = normalize(
            lightDirection
            + tangent * offsets[i].x * angularRadius
            + bitangent * offsets[i].y * angularRadius
        );

        visibility += traceShadow(
            position + normal * 0.01,
            sampleDirection,
            1000.0
        );
    }

    return visibility / float(SHADOW_SAMPLES);
}

vec3 evaluateBRDF(
    vec3 albedo,
    float metallic,
    float roughness,
    vec3 N,
    vec3 V,
    vec3 L,
    vec3 radiance
) {
    float NdotL = max(dot(N, L), 0.0);
    float NdotV = max(dot(N, V), 0.0);

    if (NdotL <= 0.0 || NdotV <= 0.0) {
        return vec3(0.0);
    }

    vec3 H = normalize(V + L);
    vec3 F0 = mix(vec3(0.04), albedo, metallic);

    vec3 F = fresnelSchlick(max(dot(H, V), 0.0), F0);
    float D = distributionGGX(N, H, roughness);
    float G = geometrySmith(N, V, L, roughness);

    vec3 specular = D * G * F / max(
        4.0 * NdotV * NdotL,
        EPSILON
    );

    vec3 kS = F;
    vec3 kD = (vec3(1.0) - kS) * (1.0 - metallic);

    return (kD * albedo / PI + specular) * radiance * NdotL;
}


vec3 evaluateAreaLights(
    vec3 position,
    vec3 N,
    vec3 V,
    vec3 albedo,
    float metallic,
    float roughness
) {
    const float MAX_LIGHT_DISTANCE = 8.0;
    const uint MAX_LIGHTS_PER_HIT = 4u;

    vec3 result = vec3(0.0);
    uint evaluatedLights = 0u;

    for (uint lightIndex = 0u;
         lightIndex < lightCount && evaluatedLights < MAX_LIGHTS_PER_HIT;
         lightIndex++) {

        AreaLight light = lights[lightIndex];

        vec3 toLight = light.position.xyz - position;
        float distanceSquared = dot(toLight, toLight);

        if (distanceSquared >= MAX_LIGHT_DISTANCE * MAX_LIGHT_DISTANCE ||
            distanceSquared <= 0.0004) {
            continue;
        }

        float lightDistance = sqrt(distanceSquared);
        vec3 L = toLight / lightDistance;

        float NdotL = max(dot(N, L), 0.0);
        if (NdotL <= 0.0) {
            continue;
        }

        vec3 emitterNormal = normalize(
            cross(light.right.xyz, light.up.xyz)
        );

        float emitterCosine = max(dot(emitterNormal, -L), 0.0);
        if (emitterCosine <= 0.0) {
            continue;
        }

        evaluatedLights++;

        float visibility = traceShadow(
            position + N * 0.01,
            L,
            max(lightDistance - 0.02, 0.01)
        );

        if (visibility <= 0.0) {
            continue;
        }

        float emitterArea =
            4.0 * length(light.right.xyz) * length(light.up.xyz);

        vec3 brdf = evaluateBRDF(
            albedo,
            metallic,
            roughness,
            N,
            V,
            L,
            light.radiance.rgb
        );

        float attenuation =
            emitterArea * emitterCosine /
            max(distanceSquared, 0.01);

        result += brdf * attenuation * visibility;
    }

    return result;
}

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

    vec3 p0 = vec3(vertices[v0], vertices[v0 + 1u], vertices[v0 + 2u]);
    vec3 p1 = vec3(vertices[v1], vertices[v1 + 1u], vertices[v1 + 2u]);
    vec3 p2 = vec3(vertices[v2], vertices[v2 + 1u], vertices[v2 + 2u]);

    vec3 n0 = vec3(vertices[v0 + 3u], vertices[v0 + 4u], vertices[v0 + 5u]);
    vec3 n1 = vec3(vertices[v1 + 3u], vertices[v1 + 4u], vertices[v1 + 5u]);
    vec3 n2 = vec3(vertices[v2 + 3u], vertices[v2 + 4u], vertices[v2 + 5u]);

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

    vec3 objectNormal = normalize(
        n0 * barycentrics.x
        + n1 * barycentrics.y
        + n2 * barycentrics.z
    );

    vec3 worldPosition = gl_WorldRayOriginEXT
                       + gl_HitTEXT * gl_WorldRayDirectionEXT;

    vec3 N = normalize(
        gl_ObjectToWorldEXT * vec4(objectNormal, 0.0)
    );

    if (dot(N, gl_WorldRayDirectionEXT) > 0.0) {
        N = -N;
    }

    uint materialIndex =
        triangleMaterialIndices[triangleMaterialOffset + triangle];

    uint textureLayer =
        materialTextureLayers[materialLayerOffset + materialIndex];

    vec4 emission =
        materialEmissions[emissionOffset + materialIndex];

    vec3 albedo = texture(
        albedoTextures, vec3(uv, float(textureLayer))
    ).rgb;

    float roughness = clamp(texture(
        roughnessTextures, vec3(uv, float(textureLayer))
    ).r, 0.04, 1.0);

    float metallic = texture(
        metallicTextures, vec3(uv, float(textureLayer))
    ).r;

    vec3 tangentNormal = texture(
        normalTextures, vec3(uv, float(textureLayer))
    ).xyz * 2.0 - 1.0;

    vec3 dp1 = p1 - p0;
    vec3 dp2 = p2 - p0;
    vec2 duv1 = uv1 - uv0;
    vec2 duv2 = uv2 - uv0;

    float determinant = duv1.x * duv2.y - duv1.y * duv2.x;

    vec3 T;
    vec3 B;

    if (abs(determinant) > EPSILON) {
        float inverseDeterminant = 1.0 / determinant;

        T = normalize(
            (dp1 * duv2.y - dp2 * duv1.y) * inverseDeterminant
        );

        B = normalize(
            (-dp1 * duv2.x + dp2 * duv1.x) * inverseDeterminant
        );
    } else {
        T = normalize(cross(N, vec3(0.0, 0.0, 1.0)));
        B = normalize(cross(N, T));
    }

    T = normalize(T - N * dot(N, T));
    B = normalize(cross(N, T));

    N = normalize(mat3(T, B, N) * tangentNormal);

    vec3 V = normalize(-gl_WorldRayDirectionEXT);

    // Directional fill light.
    vec3 L = normalize(vec3(0.4, 1.0, 0.3));

    float visibility = softShadow(worldPosition, N, L);

    vec3 directionalLighting = evaluateBRDF(
        albedo,
        metallic,
        roughness,
        N,
        V,
        L,
        vec3(3.0)
    ) * visibility;

    vec3 areaLighting = evaluateAreaLights(
        worldPosition,
        N,
        V,
        albedo,
        metallic,
        roughness
    );

    // One cosine-weighted diffuse secondary sample.
    float random1 = fract(
        sin(dot(worldPosition, vec3(12.9898, 78.233, 37.719)))
        * 43758.5453
    );

    float random2 = fract(
        sin(dot(worldPosition, vec3(39.3468, 11.1351, 83.155)))
        * 24634.6345
    );

    vec3 helperAxis = abs(N.z) < 0.999
        ? vec3(0.0, 0.0, 1.0)
        : vec3(0.0, 1.0, 0.0);

    vec3 tangent = normalize(cross(helperAxis, N));
    vec3 bitangent = cross(N, tangent);

    float radius = sqrt(random1);
    float angle = 2.0 * PI * random2;

    vec3 indirectDirection = normalize(
        tangent * (radius * cos(angle)) +
        bitangent * (radius * sin(angle)) +
        N * sqrt(1.0 - random1)
    );

    vec3 indirectSample = traceIndirect(
        worldPosition + N * 0.015,
        indirectDirection
    );

    // Cosine-weighted diffuse GI.
    // The cosine/pdf terms cancel for Lambertian diffuse reflection.
    vec3 indirectLighting = vec3(0.0);

    vec3 ambientLighting = albedo * 0.04;
    vec3 emissionLighting = emission.rgb * emission.a;

    hitColor = directionalLighting
             + areaLighting
             + indirectLighting
             + ambientLighting
             + emissionLighting;
}
