// SPDX-License-Identifier: AGPL-3.0-only
package io.github.ivorisnoob.smoothmotion.core

/** 使用上游当前帧到上一帧的反向场找源像素，用正向场核对回程误差。输出预乘透明度。 */
internal const val GAP_WARP = """
uniform sampler2D uCur;
uniform sampler2D uBack;
uniform sampler2D uFore;
uniform sampler2D uMagnitude;
uniform sampler2D uState;
uniform vec2 uLevel;
uniform float uLead;
in vec2 vTexCoord;
out vec4 outColor;

vec2 grid(vec2 uv) {
    return uv * uLevel / (8.0 * vec2(textureSize(uBack, 0)));
}
void main() {
    if (texelFetch(uState, ivec2(0), 0).a > 0.5) {
        outColor = vec4(0.0);
        return;
    }
    vec2 g = grid(vTexCoord);
    vec2 back = texture(uBack, g).xy;
    vec2 source = vTexCoord + back * uLead / uLevel;
    vec2 previous = source + back / uLevel;
    vec2 forward = texture(uFore, grid(previous)).xy;
    float cost = texture(uMagnitude, grid(source)).g / 255.0;
    float confidence = (1.0 - smoothstep(0.25, 0.8, cost))
                     * (1.0 - smoothstep(1.0, 4.0, length(back + forward)));
    float alpha = confidence * smoothstep(0.12, 0.6, length(back) * uLead);
    if (any(lessThan(source, vec2(0.0))) || any(greaterThan(source, vec2(1.0)))) alpha = 0.0;
    outColor = vec4(texture(uCur, source).rgb * alpha, alpha);
}
"""
