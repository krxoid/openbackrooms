
#version 450

layout(location = 0) in vec3 fragmentPosition;
layout(location = 1) in vec3 fragmentNormal;
layout(location = 2) in vec2 fragmentTexCoord;

layout(location = 0) out vec4 outColor;

layout(push_constant) uniform Scene {
    mat4 viewProjection;
    vec4 lightDirection;
    vec4 lightColorIntensity;
    vec4 cameraPosition;
    vec4 materialAlbedoRoughness;
} scene;

const float PI = 3.14159265359;

float distributionGGX(vec3 N, vec3 H, float roughness) {
    float a = roughness * roughness;
    float a2 = a * a;

    float NdotH = max(dot(N, H), 0.0);
    float NdotH2 = NdotH * NdotH;

    float denominator =
    NdotH2 * (a2 - 1.0) + 1.0;

    return a2 / max(PI * denominator * denominator, 0.000001);
}

float geometrySchlickGGX(float NdotV, float roughness) {
    float r = roughness + 1.0;
    float k = (r * r) / 8.0;

    return NdotV / (NdotV * (1.0 - k) + k);
}

float geometrySmith(vec3 N, vec3 V, vec3 L, float roughness) {
    float NdotV = max(dot(N, V), 0.0);
    float NdotL = max(dot(N, L), 0.0);

    return geometrySchlickGGX(NdotV, roughness)
    * geometrySchlickGGX(NdotL, roughness);
}

vec3 fresnelSchlick(float cosTheta, vec3 F0) {
    return F0 + (1.0 - F0) *
    pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

void main() {
    vec3 N = normalize(fragmentNormal);
    vec3 V = normalize(scene.cameraPosition.xyz - fragmentPosition);
    vec3 L = normalize(scene.lightDirection.xyz);
    vec3 H = normalize(V + L);

    vec3 albedo = scene.materialAlbedoRoughness.rgb;
    float roughness = clamp(
            scene.materialAlbedoRoughness.a,
            0.04,
            1.0
    );

    // Dielectric material: metallic = 0.
    vec3 F0 = vec3(0.04);

    float NDF = distributionGGX(N, H, roughness);
    float G = geometrySmith(N, V, L, roughness);
    vec3 F = fresnelSchlick(max(dot(H, V), 0.0), F0);

    vec3 numerator = NDF * G * F;

    float denominator = max(
            4.0 * max(dot(N, V), 0.0)
            * max(dot(N, L), 0.0),
            0.001
    );

    vec3 specular = numerator / denominator;

    vec3 kS = F;
    vec3 kD = vec3(1.0) - kS;

    float NdotL = max(dot(N, L), 0.0);

    vec3 radiance =
    scene.lightColorIntensity.rgb
    * scene.lightColorIntensity.a;

    vec3 directLighting =
    (kD * albedo / PI + specular)
    * radiance
    * NdotL;

    // Temporary ambient approximation; IBL comes later.
    vec3 ambient = albedo * 0.035;

    vec3 color = ambient + directLighting;

    outColor = vec4(color, 1.0);
}
