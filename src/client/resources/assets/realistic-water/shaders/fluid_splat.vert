#version 450

layout(std140, set = 0, binding = 0) uniform FluidSplats {
    mat4 proj;
    mat4 view;
    vec4 cam;      // camera block origin + time
    vec4 camFrac;  // how far into that block the camera sits
    vec4 screen;   // width, height, smallest droplet in pixels, spare
    vec4 look;     // opacity, droplet size, lifetime seconds, spare
    vec4 sky;      // sky colour + spare
} F;
layout(std430, binding = 1) readonly buffer Droplets { float droplets[]; };
layout(binding = 2) uniform sampler2D lightmapTex;

layout(location = 0) out vec2 vUV;
layout(location = 1) flat out vec4 vColor;
layout(location = 2) flat out float vLava;

const vec2 CORNERS[6] = vec2[](vec2(-1, -1), vec2(1, -1), vec2(1, 1), vec2(-1, -1), vec2(1, 1), vec2(-1, 1));

void hide() {
    gl_Position = vec4(0.0, 0.0, -2.0, 1.0);
    vUV = vec2(0.0);
    vColor = vec4(0.0);
    vLava = 0.0;
}

void main() {
    int base = gl_InstanceIndex * 12;
    float life = droplets[base + 6];
    float size = droplets[base + 8];
    if (life >= 1.0 || size <= 0.0) {
        hide();
        return;
    }
    vec3 rel = vec3(droplets[base], droplets[base + 1], droplets[base + 2]) - F.camFrac.xyz;
    vec3 vel = vec3(droplets[base + 3], droplets[base + 4], droplets[base + 5]);
    float kind = droplets[base + 7];

    vec3 center = (F.view * vec4(rel, 1.0)).xyz;
    float depth = max(-center.z, 0.05);
    float pixel = 2.0 * depth / (F.proj[1][1] * F.screen.y);
    float radius = max(size, F.screen.z * pixel);
    float thin = size / radius;

    // A fast droplet stretches along its travel so it reads as a streak instead of a dot.
    vec3 dir = mat3(F.view) * vel;
    vec2 axis = dot(dir.xy, dir.xy) > 1e-8 ? normalize(dir.xy) : vec2(0.0, 1.0);
    vec2 side = vec2(-axis.y, axis.x);
    float streak = min(1.0 + length(vel) * 0.3, 2.5);
    vec2 c = CORNERS[gl_VertexIndex % 6];
    gl_Position = F.proj * vec4(center + vec3(axis * c.y * radius * streak + side * c.x * radius, 0.0), 1.0);
    vUV = vec2(c.x, c.y / streak);

    vec2 light = vec2(droplets[base + 9], droplets[base + 10]);
    vec3 lit = texture(lightmapTex, (light * 15.0 + 0.5) / 16.0).rgb;
    vec3 water = mix(vec3(0.45, 0.62, 0.8), F.sky.rgb, 0.55 * thin) * mix(lit, vec3(1.0), 0.25);
    vec3 molten = vec3(1.0, 0.42, 0.12) * (1.25 - 0.35 * life) * mix(lit, vec3(1.0), 0.7);
    float alpha = min(F.look.x * (1.0 - life) * thin * (kind > 0.5 ? 1.15 : 1.0), 1.0);
    vColor = vec4(kind > 0.5 ? molten : water, alpha);
    vLava = kind;
}
