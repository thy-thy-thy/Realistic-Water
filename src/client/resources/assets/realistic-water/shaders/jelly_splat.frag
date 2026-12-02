#version 450
layout(location = 0) in vec2 vUV;
layout(location = 1) flat in vec4 vColor;
layout(location = 0) out vec4 outColor;

void main() {
    float r = length(vUV);
    float a = vColor.a * (1.0 - smoothstep(0.35, 1.0, r));
    // Jelly keeps a soft core so overlapping nodes blend into one blob instead of a grid of dots.
    a *= 1.0 + 0.35 * (1.0 - smoothstep(0.0, 0.6, r));
    a = min(a, 1.0);
    if (a <= 0.002) {
        discard;
    }
    outColor = vec4(vColor.rgb * a, a);
}
