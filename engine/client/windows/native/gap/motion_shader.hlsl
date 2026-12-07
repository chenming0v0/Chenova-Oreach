// SPDX-License-Identifier: LGPL-2.1-or-later
// 移植自 FFmpeg 的 ff_me_search_tss 和 ff_me_cmp_sad，Copyright (c) 2016 Davinder Singh。
cbuffer Shape : register(b0) { int width; int height; int lead256; int unused; };
StructuredBuffer<uint> previous : register(t0);
StructuredBuffer<uint> current : register(t1);
RWStructuredBuffer<int4> matches : register(u0);
RWStructuredBuffer<uint> layer : register(u1);

int lumaAt(int2 p, bool usePrevious) {
    int i = p.y * width + p.x;
    return int((usePrevious ? previous[i] : current[i]) >> 24);
}
int sadAt(int2 origin, int2 candidate, bool reverse) {
    int cost = 0;
    [loop] for (int y = 0; y < 8; ++y) {
        [loop] for (int x = 0; x < 8; ++x) {
            int2 at = int2(x, y);
            cost += abs(lumaAt(origin + at, reverse) - lumaAt(candidate + at, !reverse));
        }
    }
    return cost;
}
static const int2 neighbors[8] = {int2(0,-1),int2(0,1),int2(-1,0),int2(1,0),int2(-1,-1),int2(-1,1),int2(1,-1),int2(1,1)};
int2 searchSpan(int2 origin, bool reverse, int firstStep, int stationary, out int best) {
    best = stationary;
    int2 bestAt = origin;
    if (best != 0) {
        [loop] for (int stride = firstStep; stride > 0; stride >>= 1) {
            int2 center = bestAt;
            [unroll] for (int n = 0; n < 8; ++n) {
                int2 pos = center + neighbors[n] * stride;
                if (any(pos < 0) || any(pos > int2(width-8, height-8))) continue;
                int value = sadAt(origin, pos, reverse);
                if (value < best) { best = value; bestAt = pos; }
            }
        }
    }
    return bestAt;
}
[numthreads(8, 4, 1)]
void Search(uint3 tid : SV_DispatchThreadID) {
    int2 origin = int2(tid.xy) * 8;
    if (origin.x >= width || origin.y >= height) return;
    bool reverse = tid.z != 0;
    int stationary = sadAt(origin, origin, reverse), best;
    int2 bestAt = searchSpan(origin, reverse, 4, stationary, best);
    if (best > 2 * 64) {
        int cost;
        int2 wide = searchSpan(origin, reverse, 8, stationary, cost);
        if (cost < best) { best = cost; bestAt = wide; }
    }
    uint index = (tid.z * uint(height / 8) + tid.y) * uint(width / 8) + tid.x;
    matches[index] = int4(bestAt - origin, best, stationary);
}
int delta(int n) { return (n * lead256 + (n >= 0 ? 128 : -128)) / 256; }
[numthreads(8, 8, 1)]
void Warp(uint3 tid : SV_DispatchThreadID) {
    int2 at = int2(tid.xy);
    if (at.x >= width || at.y >= height) return;
    uint i = at.y * width + at.x;
    layer[i] = 0x010001;
    int4 v = matches[(at.y / 8) * (width / 8) + at.x / 8];
    if (v.z > 14 * 64 || v.w - v.z < 2 * 64) return;
    int2 source = at + int2(delta(v.x), delta(v.y));
    int2 old = source + v.xy;
    if (any(source < 0) || any(source >= int2(width,height)) || any(old < 0) || any(old >= int2(width,height))) return;
    int4 f = matches[((height / 8) + old.y / 8) * (width / 8) + old.x / 8];
    if (abs(v.x + f.x) + abs(v.y + f.y) <= 2) layer[i] = current[source.y * width + source.x] & 0xffffff;
}
