// SPDX-License-Identifier: AGPL-3.0-only
package io.github.ivorisnoob.smoothmotion.core

/** 在预测位置反求当前帧的源坐标，整幅画面从清晰真帧合成；边缘不混合不同物体的速度。 */
internal const val GAP_MAP = """
uniform sampler2D uBack;
uniform sampler2D uFore;
uniform sampler2D uMagnitude;
uniform sampler2D uState;
uniform sampler2D uHistory;
uniform int uHasHistory;
uniform float uHistoryScale;
uniform vec2 uLevel;
uniform float uLead;
layout(local_size_x = 8, local_size_y = 8) in;
layout(rgba16f, binding = 0) writeonly uniform highp image2D uMap;

vec2 grid(vec2 uv) {
    return uv * uLevel / (8.0 * vec2(textureSize(uBack, 0)));
}
bool inside(vec2 uv) { return all(greaterThanEqual(uv, vec2(0.0))) && all(lessThanEqual(uv, vec2(1.0))); }

// 先保留最近块的物体归属，只有运动接近的邻块才参与平滑。
vec2 flowAt(sampler2D field, vec2 uv) {
    vec2 p = grid(uv) * vec2(textureSize(field, 0)) - 0.5;
    ivec2 limit = textureSize(field, 0) - 1;
    ivec2 nearest = clamp(ivec2(floor(p + 0.5)), ivec2(0), limit);
    vec2 anchor = texelFetch(field, nearest, 0).xy;
    ivec2 base = ivec2(floor(p));
    vec2 f = fract(p);
    vec2 sum = vec2(0.0);
    float weight = 0.0;
    for (int y = 0; y < 2; ++y) for (int x = 0; x < 2; ++x) {
        vec2 v = texelFetch(field, clamp(base + ivec2(x, y), ivec2(0), limit), 0).xy;
        vec2 w = mix(1.0 - f, f, vec2(x, y));
        float k = w.x * w.y * (1.0 - smoothstep(0.75, 2.5, length(v - anchor)));
        sum += v * k;
        weight += k;
    }
    return weight > 0.001 ? sum / weight : anchor;
}
vec4 project(vec2 uv, vec2 seed) {
    float scene = texelFetch(uState, ivec2(0), 0).a;
    if (scene > 0.5 || uLead <= 0.0) return vec4(0.0);
    vec2 source = uv;
    vec2 back = seed;
    // 两次定点迭代把 B 网格上的速度拉回 B 的源点。
    for (int i = 0; i < 2; ++i) {
        source = uv + back * uLead / uLevel;
        back = flowAt(uBack, source);
    }
    vec2 residual = (source - uv) * uLevel - back * uLead;
    vec2 previous = source + back / uLevel;
    if (!inside(source) || !inside(previous)) return vec4(0.0);
    vec2 forward = flowAt(uFore, previous);
    float cost = texture(uMagnitude, grid(source)).g / 255.0;
    float confidence = (1.0 - smoothstep(0.5, 2.0, length(back + forward)))
                     * (1.0 - smoothstep(0.5, 1.5, length(residual)))
                     * (1.0 - smoothstep(0.15, 0.55, cost))
                     * smoothstep(0.15, 0.6, length(back) * uLead)
                     * (1.0 - smoothstep(0.2, 0.5, scene));
    if (uHasHistory != 0) {
        vec2 velocity = flowAt(uHistory, previous) * uHistoryScale;
        confidence *= 1.0 - smoothstep(0.75, 3.0, length(back - velocity));
    }
    return vec4(source - uv, confidence, 0.0);
}
void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec2 size = imageSize(uMap);
    if (any(greaterThanEqual(p, size))) return;
    if (texelFetch(uState, ivec2(0), 0).a > 0.5) { imageStore(uMap, p, vec4(0.0)); return; }
    vec2 uv = (vec2(p) + 0.5) / vec2(size);
    vec2 center = flowAt(uBack, uv);
    vec4 result = project(uv, center);
    // 目标位置尚未被前景占据时，从邻块的运动尝试反求；否则前缘会永远留在原位置。
    if (result.z < 0.95) {
        for (int y = -1; y <= 1; ++y) for (int x = -1; x <= 1; ++x) {
            if (x == 0 && y == 0) continue;
            vec2 candidate = flowAt(uBack, uv + vec2(x, y) * 8.0 / uLevel);
            if (length(candidate - center) < 0.5) continue;
            vec4 projected = project(uv, candidate);
            if (projected.z > result.z) result = projected;
        }
    }
    // 前景移走时，只恢复上一真帧中被验证为静止的背景，不编造新露出的纹理。
    if (result.z < 0.1 && length(center) * uLead > 0.6) {
        vec2 fore = flowAt(uFore, uv);
        float cost = texture(uMagnitude, grid(uv)).r / 255.0;
        float background = (1.0 - smoothstep(0.15, 0.5, length(fore)))
                         * (1.0 - smoothstep(0.1, 0.4, cost));
        if (background > 0.5) result = vec4(0.0, 0.0, background, 1.0);
    }
    imageStore(uMap, p, result);
}
"""

/** 全尺寸输出只读映射和真实颜色；像素级残差保护细字，避免把低清预测图放大。 */
internal const val GAP_WARP = """
uniform sampler2D uCur;
uniform sampler2D uPrev;
uniform sampler2D uMap;
uniform float uLead;
in vec2 vTexCoord;
out vec4 outColor;
float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
void main() {
    vec3 held = texture(uCur, vTexCoord).rgb;
    vec4 warp = texture(uMap, vTexCoord);
    if (warp.z <= 0.001) { outColor = vec4(held, 1.0); return; }
    if (warp.w > 0.5) {
        outColor = vec4(mix(held, texture(uPrev, vTexCoord).rgb, warp.z), 1.0); return;
    }
    vec2 source = vTexCoord + warp.xy;
    vec2 previous = source + warp.xy / max(uLead, 0.001);
    if (any(lessThan(previous, vec2(0.0))) || any(greaterThan(previous, vec2(1.0))) ||
        any(lessThan(source, vec2(0.0))) || any(greaterThan(source, vec2(1.0)))) {
        outColor = vec4(held, 1.0); return;
    }
    vec3 moved = texture(uCur, source).rgb;
    float error = abs(luma(moved) - luma(texture(uPrev, previous).rgb));
    float changed = abs(luma(moved) - luma(texture(uPrev, source).rgb));
    float confidence = warp.z * (1.0 - smoothstep(0.04, 0.14, error))
                     * smoothstep(0.005, 0.035, changed - error);
    outColor = vec4(mix(held, moved, confidence), 1.0);
}
"""
