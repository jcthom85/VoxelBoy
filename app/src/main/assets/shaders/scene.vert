#version 300 es

// Scene geometry. Lighting is still evaluated per vertex here, matching the
// original GLES 2 shader exactly; moving it to the fragment stage is a separate
// change so this one can be verified as producing identical output.

in vec3 aPosition;
in vec4 aColor;
in vec3 aNormal;

uniform mat4 uMvp;
uniform mat4 uModel;

out vec4 vColor;

void main() {
    vec3 normal = normalize((uModel * vec4(aNormal, 0.0)).xyz);

    vec3 key = normalize(vec3(-0.54, 0.46, 0.70));
    vec3 fill = normalize(vec3(0.44, -0.28, 0.30));
    vec3 rim = normalize(vec3(0.36, 0.68, 0.26));

    float diffuse = max(dot(normal, key), 0.0);
    float fillLight = max(dot(normal, fill), 0.0);
    float rimLight = pow(max(dot(normal, rim), 0.0), 2.0);

    float topness = abs(normal.z);
    float sideFalloff = mix(0.58, 1.04, topness);
    float grazing = mix(0.10, 0.0, topness);

    float lighting = (0.74 + diffuse * 0.58 + fillLight * 0.15
            + rimLight * 0.10 + topness * 0.16 + grazing) * sideFalloff;
    lighting = clamp(lighting, 0.42, 1.42);

    vec3 lit = aColor.rgb * lighting;
    lit = mix(vec3(dot(lit, vec3(0.30, 0.59, 0.11))), lit, 1.08);

    vColor = vec4(clamp(lit, 0.0, 1.0), aColor.a);
    gl_Position = uMvp * vec4(aPosition, 1.0);
}
