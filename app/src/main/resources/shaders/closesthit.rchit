#version 460
#extension GL_EXT_ray_tracing : require

struct Payload {
    // xyz: path throughput, w: bounce depth.
    vec4 throughputAndDepth;
    // xyz: radiance contribution of this segment, w: RNG seed bits.
    vec4 radianceAndSeed;
    // xyz: next bounce ray origin, w: 1 when the path ends.
    vec4 nextOriginAndStop;
    // xyz: next bounce direction.
    vec4 nextDirection;
};

struct AreaLight {
    vec4 position;
    vec4 right;
    vec4 up;
    // rgb: radiance, w: luminance
    vec4 radiance;
    // xyz: normalized emitter normal, w: emitter area
    vec4 normalAndArea;
};

layout(location = 0) rayPayloadInEXT Payload payload;
layout(location = 1) rayPayloadEXT bool shadowed;

// Camera state shared with the ray generation shader. lens.z is the
// vertical angular size of one pixel (radians), used to pick a
// resolution-correct texture mip.
layout(push_constant) uniform CameraData {
    vec4 position;
    vec4 front;
    vec4 right;
    vec4 up;
    vec4 lens;
    uvec4 frame;
    vec4 previousPosition;
    vec4 previousFront;
    vec4 previousRight;
    vec4 previousUp;
    vec4 previousLens;
} camera;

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

layout(set = 0, binding = 12, std430) readonly buffer LightBuffer {
    uint lightCount;
    uint lightPadding0;
    uint lightPadding1;
    uint lightPadding2;
    AreaLight lights[];
};

// Header layout in grid[]:
// 0: cells X, 1: cells Z, 2: min X bits, 3: min Z bits,
// 4: inverse cell size bits, 5..7: padding,
// then cell offsets (cellsX * cellsZ + 1 uints), then light indices.
layout(set = 0, binding = 14, std430) readonly buffer LightGrid {
    uint grid[];
};

hitAttributeEXT vec2 hitAttributes;

const float PI = 3.14159265359;
const float EPSILON = 0.0001;
const float TEXTURE_SCALE = 0.5;
const float TEXTURE_TEXELS_PER_METER = 1024.0;
const uint MAX_BOUNCES = 3u;
const float MAX_SAMPLE = 64.0;

uint pcg(inout uint state) {
    state = state * 747796405u + 2891336453u;
    uint word = ((state >> ((state >> 28u) + 4u)) ^ state)
              * 277803737u;
    return (word >> 22u) ^ word;
}

float random(inout uint state) {
    return float(pcg(state)) * (1.0 / 4294967296.0);
}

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

vec3 evaluateBRDF(
    vec3 albedo,
    float metallic,
    float roughness,
    vec3 N,
    vec3 V,
    vec3 L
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

    return (kD * albedo / PI + specular) * NdotL;
}

bool isVisible(
    vec3 origin,
    vec3 direction,
    float maxDistance
) {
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
        0.001,
        direction,
        maxDistance,
        1
    );

    return !shadowed;
}

vec3 evaluateDirectLight(
    vec3 position,
    vec3 geometricNormal,
    vec3 N,
    vec3 V,
    vec3 albedo,
    float metallic,
    float roughness,
    inout uint rng
) {
    if (lightCount == 0u || grid[0] == 0u || grid[1] == 0u) {
        return vec3(0.0);
    }

    uint cellsX = grid[0];
    uint cellsZ = grid[1];
    float minX = uintBitsToFloat(grid[2]);
    float minZ = uintBitsToFloat(grid[3]);
    float inverseCellSize = uintBitsToFloat(grid[4]);

    uint cellCount = cellsX * cellsZ;
    uint offsetsBase = 8u;
    uint indicesBase = offsetsBase + cellCount + 1u;

    ivec2 baseCell = ivec2(floor(
        (position.xz - vec2(minX, minZ)) * inverseCellSize
    ));

    int minCellX = max(0, baseCell.x - 1);
    int maxCellX = min(int(cellsX) - 1, baseCell.x + 1);
    int minCellZ = max(0, baseCell.y - 1);
    int maxCellZ = min(int(cellsZ) - 1, baseCell.y + 1);

    // Weighted reservoir sampling over nearby lights.
    float totalWeight = 0.0;
    float chosenWeight = 0.0;
    uint chosenLight = 0u;
    bool hasChosen = false;

    for (int cellZ = minCellZ; cellZ <= maxCellZ; cellZ++) {
        for (int cellX = minCellX; cellX <= maxCellX; cellX++) {
            uint cell = uint(cellZ) * cellsX + uint(cellX);
            uint start = grid[offsetsBase + cell];
            uint end = grid[offsetsBase + cell + 1u];

            for (uint entry = start; entry < end; entry++) {
                uint lightIndex = grid[indicesBase + entry];
                AreaLight light = lights[lightIndex];

                vec3 toCenter = light.position.xyz - position;
                float centerDistanceSquared = dot(toCenter, toCenter);

                if (centerDistanceSquared < 0.0004) {
                    continue;
                }

                if (dot(light.normalAndArea.xyz, -toCenter) <= 0.0) {
                    continue;
                }

                float weight = light.radiance.w * light.normalAndArea.w
                    / (centerDistanceSquared + 0.25);

                if (weight <= 0.0) {
                    continue;
                }

                totalWeight += weight;

                if (random(rng) * totalWeight < weight) {
                    chosenLight = lightIndex;
                    chosenWeight = weight;
                    hasChosen = true;
                }
            }
        }
    }

    if (!hasChosen || totalWeight <= 0.0) {
        return vec3(0.0);
    }

    AreaLight light = lights[chosenLight];

    vec2 samplePoint = vec2(random(rng), random(rng)) * 2.0 - 1.0;
    vec3 lightPosition = light.position.xyz
                       + light.right.xyz * samplePoint.x
                       + light.up.xyz * samplePoint.y;

    vec3 toLight = lightPosition - position;
    float distanceSquared = dot(toLight, toLight);

    if (distanceSquared < 0.0004) {
        return vec3(0.0);
    }

    float distance = sqrt(distanceSquared);
    vec3 L = toLight / distance;

    float NdotL = max(dot(N, L), 0.0);
    if (NdotL <= 0.0) {
        return vec3(0.0);
    }

    float emitterCosine = max(
        dot(light.normalAndArea.xyz, -L),
        0.0
    );

    if (emitterCosine <= 0.0) {
        return vec3(0.0);
    }

    if (!isVisible(
        position + geometricNormal * 0.003,
        L,
        max(distance - 0.003, 0.001)
    )) {
        return vec3(0.0);
    }

    float area = light.normalAndArea.w;

    float selectionProbability = chosenWeight / totalWeight;
    vec3 brdf = evaluateBRDF(
        albedo,
        metallic,
        roughness,
        N,
        V,
        L
    );

    vec3 contribution = brdf * light.radiance.rgb
        * (emitterCosine * area)
        / (distanceSquared * selectionProbability);

    float peak = max(contribution.r, max(contribution.g, contribution.b));
    if (peak > MAX_SAMPLE) {
        contribution *= MAX_SAMPLE / peak;
    }

    return contribution;
}

vec3 sampleCosineHemisphere(vec3 N, inout uint rng) {
    vec3 helper = abs(N.y) < 0.999
        ? vec3(0.0, 1.0, 0.0)
        : vec3(1.0, 0.0, 0.0);

    vec3 tangent = normalize(cross(helper, N));
    vec3 bitangent = cross(N, tangent);

    float r1 = random(rng);
    float r2 = random(rng);

    float radius = sqrt(r1);
    float angle = 2.0 * PI * r2;

    return normalize(
        tangent * (radius * cos(angle)) +
        bitangent * (radius * sin(angle)) +
        N * sqrt(max(0.0, 1.0 - r1))
    );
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

    vec3 barycentrics = vec3(
        1.0 - hitAttributes.x - hitAttributes.y,
        hitAttributes.x,
        hitAttributes.y
    );

    vec3 rayDirection = gl_WorldRayDirectionEXT;
    vec3 worldPosition = gl_WorldRayOriginEXT
                       + gl_HitTEXT * rayDirection;

    vec3 geometricNormal = normalize(cross(p1 - p0, p2 - p0));
    if (dot(geometricNormal, rayDirection) > 0.0) {
        geometricNormal = -geometricNormal;
    }

    vec3 objectNormal = normalize(
        n0 * barycentrics.x
        + n1 * barycentrics.y
        + n2 * barycentrics.z
    );

    vec3 N = normalize(
        (gl_ObjectToWorldEXT * vec4(objectNormal, 0.0)).xyz
    );
    if (dot(N, geometricNormal) < 0.0) {
        N = -N;
    }

    vec3 throughput = payload.throughputAndDepth.xyz;
    uint depth = uint(payload.throughputAndDepth.w + 0.5);
    uint rng = floatBitsToUint(payload.radianceAndSeed.w);

    payload.nextOriginAndStop = vec4(0.0, 0.0, 0.0, 1.0);
    payload.nextDirection = depth == 0u
        ? vec4(0.0, 0.0, 0.0, gl_HitTEXT)
        : vec4(0.0);

    uint materialIndex =
        triangleMaterialIndices[triangleMaterialOffset + triangle];
    uint textureLayer =
        materialTextureLayers[materialLayerOffset + materialIndex];

    vec4 emission = materialEmissions[emissionOffset + materialIndex];

    if (emission.a > 0.0) {
        // The panel itself is visible to the camera, but direct light
        // sampling already accounts for its illumination of other surfaces.
        vec3 contribution = depth == 0u
            ? throughput * emission.rgb * emission.a
            : vec3(0.0);

        payload.radianceAndSeed = vec4(
            contribution,
            uintBitsToFloat(rng)
        );
        return;
    }

    // World-space planar tangent frame: avoids stretched per-quad UVs and
    // gives consistent texel density across walls, floors and ceilings.
    vec3 referenceTangent;
    if (abs(geometricNormal.y) > 0.5) {
        referenceTangent = vec3(1.0, 0.0, 0.0);
    } else if (abs(geometricNormal.x) > 0.5) {
        referenceTangent = vec3(0.0, 0.0, 1.0);
    } else {
        referenceTangent = vec3(1.0, 0.0, 0.0);
    }

    vec3 tangent = normalize(
        referenceTangent - N * dot(N, referenceTangent)
    );
    vec3 bitangent = cross(N, tangent);

    vec2 worldUV = vec2(
        dot(worldPosition, tangent),
        dot(worldPosition, bitangent)
    ) * TEXTURE_SCALE;

    // Match the mip level to the actual screen footprint instead of a fixed
    // distance constant, so larger windows stay sharp and smaller windows
    // stay stable. A small negative bias preserves surface detail while
    // temporal accumulation handles the remaining sub-texel aliasing.
    float pixelAngularSize = max(camera.lens.z, 1.0e-6);
    float footprint = max(
        gl_HitTEXT * pixelAngularSize * TEXTURE_TEXELS_PER_METER,
        1.0
    );
    if (depth > 0u) {
        footprint *= 2.0;
    }
    float lod = clamp(log2(footprint) - 0.65, 0.0, 8.0);

    vec3 albedo = textureLod(
        albedoTextures,
        vec3(worldUV, float(textureLayer)),
        lod
    ).rgb;

    float roughness = clamp(
        textureLod(
            roughnessTextures,
            vec3(worldUV, float(textureLayer)),
            lod
        ).r,
        0.04,
        1.0
    );

    float metallic = textureLod(
        metallicTextures,
        vec3(worldUV, float(textureLayer)),
        lod
    ).r;

    vec3 tangentNormal = textureLod(
        normalTextures,
        vec3(worldUV, float(textureLayer)),
        lod
    ).xyz * 2.0 - 1.0;

    tangentNormal = normalize(tangentNormal);
    N = normalize(
        tangent * tangentNormal.x +
        bitangent * tangentNormal.y +
        N * tangentNormal.z
    );
    if (dot(N, geometricNormal) < 0.0) {
        N = -N;
    }

    vec3 V = normalize(-rayDirection);

    vec3 direct = evaluateDirectLight(
        worldPosition,
        geometricNormal,
        N,
        V,
        albedo,
        metallic,
        roughness,
        rng
    );

    payload.radianceAndSeed = vec4(
        throughput * direct,
        uintBitsToFloat(rng)
    );

    if (depth >= MAX_BOUNCES) {
        return;
    }

    vec3 bounceDirection = sampleCosineHemisphere(N, rng);

    if (dot(bounceDirection, geometricNormal) <= 0.0) {
        return;
    }

    vec3 F0 = mix(vec3(0.04), albedo, metallic);
    vec3 F = fresnelSchlick(max(dot(N, V), 0.0), F0);
    vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);

    vec3 nextThroughput = throughput * kD * albedo;

    // Russian roulette only on secondary bounces, with a conservative
    // survival floor so temporal accumulation stays clean.
    if (depth >= 1u) {
        float survival = clamp(
            max(nextThroughput.r,
                max(nextThroughput.g, nextThroughput.b)),
            0.35,
            0.95
        );

        if (random(rng) >= survival) {
            payload.radianceAndSeed.w = uintBitsToFloat(rng);
            return;
        }

        nextThroughput /= survival;
    }

    // Keep throughput bounded to avoid rare extreme paths.
    float throughputPeak = max(
        nextThroughput.r,
        max(nextThroughput.g, nextThroughput.b)
    );
    if (throughputPeak > 16.0) {
        nextThroughput *= 16.0 / throughputPeak;
    }

    payload.radianceAndSeed.w = uintBitsToFloat(rng);
    payload.throughputAndDepth = vec4(
        nextThroughput,
        payload.throughputAndDepth.w
    );
    payload.nextOriginAndStop = vec4(
        worldPosition + geometricNormal * 0.002,
        0.0
    );
    payload.nextDirection = vec4(
        bounceDirection,
        depth == 0u ? gl_HitTEXT : 0.0
    );
}
