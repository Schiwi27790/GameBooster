#version 450
layout(location = 0) in vec2 vUV;
layout(location = 0) out vec4 outColor;
layout(set = 0, binding = 0) uniform sampler2D texPrev;
layout(set = 0, binding = 1) uniform sampler2D texCurr;
layout(push_constant) uniform PC {
    vec2 texel;
    float blend;
    float strength;
} pc;

float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

void main() {
    vec2 uv = vUV;
    vec2 e = pc.texel;

    vec3 cC = texture(texCurr, uv).rgb;
    vec3 cP = texture(texPrev, uv).rgb;
    float it = luma(cC) - luma(cP);

    float lL = luma(texture(texPrev, uv - vec2(e.x, 0.0)).rgb);
    float lR = luma(texture(texPrev, uv + vec2(e.x, 0.0)).rgb);
    float lU = luma(texture(texPrev, uv - vec2(0.0, e.y)).rgb);
    float lD = luma(texture(texPrev, uv + vec2(0.0, e.y)).rgb);
    vec2 grad = vec2(lR - lL, lD - lU) * 0.5;

    vec2 gradUV = grad / max(e, vec2(1e-6));
    float denom = dot(gradUV, gradUV) + 1e-4;
    vec2 flow = -it * gradUV / denom;
    float fl = length(flow);
    flow *= min(1.0, 0.04 / max(fl, 1e-6));
    flow *= pc.strength;

    float conf = smoothstep(0.0, 0.25, length(grad)) * smoothstep(0.0, 0.015, abs(it));

    vec2 uvPrev = clamp(uv + flow * pc.blend, 0.0, 1.0);
    vec2 uvCurr = clamp(uv - flow * (1.0 - pc.blend), 0.0, 1.0);
    vec3 p = texture(texPrev, uvPrev).rgb;
    vec3 c = texture(texCurr, uvCurr).rgb;

    vec3 mixed = mix(cP, cC, pc.blend);
    vec3 warped = mix(p, c, pc.blend);
    vec3 col = mix(mixed, warped, conf);
    outColor = vec4(col, 1.0);
}
