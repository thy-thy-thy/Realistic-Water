#version 450

layout(std140, set = 0, binding = 0) uniform SoftSplats {
    mat4 proj;
    mat4 view;
    vec4 cam;      // camera block origin + time
    vec4 camFrac;  // how far into that block the camera sits
    vec4 screen;   // width, height, smallest node in pixels, spare
    vec4 look;     // opacity, node size, lifetime ticks, spare
    vec4 sky;      // sky colour + spare
} F;
layout(std430, binding = 1) readonly buffer Nodes { float nodes[]; };
layout(binding = 2) uniform sampler2D lightmapTex;

layout(location = 0) out vec2 vUV;
layout(location = 1) flat out vec4 vColor;

const vec2 CORNERS[6] = vec2[](vec2(-1, -1), vec2(1, -1), vec2(1, 1), vec2(-1, -1), vec2(1, 1), vec2(-1, 1));

void hide() {
    gl_Position = vec4(0.0, 0.0, -2.0, 1.0);
    vUV = vec2(0.0);
    vColor = vec4(0.0);
}

void main() {
    int base = gl_InstanceIndex * 12;
    float life = nodes[base + 6];
    float size = nodes[base + 8];
    if (life >= 1.0 || size <= 0.0) {
        hide();
        return;
    }
    vec3 rel = vec3(nodes[base], nodes[base + 1], nodes[base + 2]) - F.camFrac.xyz;
    vec3 vel = vec3(nodes[base + 3], nodes[base + 4], nodes[base + 5]);
    float kind = nodes[base + 7];

    vec3 center = (F.view * vec4(rel, 1.0)).xyz;
    float depth = max(-center.z, 0.05);
    float pixel = 2.0 * depth / (F.proj[1][1] * F.screen.y);
    float radius = max(size, F.screen.z * pixel);
    float thin = size / radius;

    // A wobbling node stretches along its travel so a moving blob reads as gel rather than a field of dots.
    vec3 dir = mat3(F.view) * vel;
    vec2 axis = dot(dir.xy, dir.xy) > 1e-8 ? normalize(dir.xy) : vec2(0.0, 1.0);
    vec2 side = vec2(-axis.y, axis.x);
    float streak = min(1.0 + length(vel) * 0.25, 2.0);
    vec2 c = CORNERS[gl_VertexIndex % 6];
    gl_Position = F.proj * vec4(center + vec3(axis * c.y * radius * streak + side * c.x * radius, 0.0), 1.0);
    vUV = vec2(c.x, c.y / streak);

    vec3 jelly;
    if (kind < 0.5) {
        jelly = vec3(0.30, 0.72, 0.42);
    } else if (kind < 1.5) {
        jelly = vec3(0.88, 0.58, 0.18);
    } else if (kind < 2.5) {
        jelly = vec3(0.80, 0.72, 0.42);
    } else {
        jelly = vec3(0.76, 0.76, 0.82);
    }

    vec2 light = vec2(nodes[base + 9], nodes[base + 10]);
    vec3 lit = texture(lightmapTex, (light * 15.0 + 0.5) / 16.0).rgb;
    vec3 tint = jelly * mix(lit, vec3(1.0), 0.3) + F.sky.rgb * 0.12 * thin;
    float alpha = min(F.look.x * (1.0 - life) * thin, 1.0);
    vColor = vec4(tint, alpha);
}
