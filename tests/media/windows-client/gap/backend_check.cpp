// SPDX-License-Identifier: GPL-3.0-only
#include "gpu.h"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <stdexcept>
using namespace oreach::windows::gap;

namespace {
void check(bool ok, const char* detail) { if (!ok) throw std::runtime_error(detail); }
Image shifted(int dx, int dy) {
    Image result{160, 96, {}};
    for (int y = 0; y < result.height; ++y) {
        for (int x = 0; x < result.width; ++x) {
            const int sx = x - dx, sy = y - dy;
            const auto gray = uint32_t(125 + 50 * std::sin(sx * .17 + sy * .19) + 42 * std::cos(sx * .31 - sy * .07)
                                       + 25 * std::sin(sx * .27 + sy * .29));
            result.pixels.push_back(withLuma(gray * 0x010101));
        }
    }
    return result;
}
class Failure final : public Backend {
    bool canEstimate_;
public:
    explicit Failure(bool canEstimate) : canEstimate_(canEstimate) {}
    const std::string& name() const override { static const std::string label = "injected"; return label; }
    bool estimate(const Image&, const Image&) override { return canEstimate_; }
    bool predict(const Image&, int, std::vector<uint32_t>&) override { return false; }
};
void compareMotion(Motion& actual, Motion& cpu, int dx, int dy) {
    auto a = shifted(0, 0), b = shifted(dx, dy), truth = shifted(2 * dx, 2 * dy);
    actual.estimate(a, b); cpu.estimate(a, b);
    std::vector<uint32_t> image, reference;
    for (int lead : {128, 256, 512}) {
        actual.predict(a, b, lead, image); cpu.predict(a, b, lead, reference);
        check(image == reference, "GPU and CPU pixels differ");
        if (lead != 256) continue;
        int held = 0, predicted = 0;
        for (int y = 16; y < b.height - 16; ++y) for (int x = 24; x < b.width - 24; ++x) {
            const int i = y * b.width + x, target = truth.pixels[i] & 255, real = b.pixels[i] & 255;
            const int generated = image[i] == clearPixel ? real : int(image[i] & 255);
            held += std::abs(real - target); predicted += std::abs(generated - target);
        }
        std::printf("dx=%d dy=%d held=%d predicted=%d\n", dx, dy, held, predicted);
        check(held > 0 && predicted < held / 2, "prediction did not follow the known motion");
    }
    actual.estimate(b, b);
    actual.predict(b, b, 256, image);
    check(std::all_of(image.begin(), image.end(), [](auto px) { return px == clearPixel; }), "static pixels moved");
    std::fill(a.pixels.begin(), a.pixels.end(), withLuma(0));
    std::fill(b.pixels.begin(), b.pixels.end(), withLuma(0xffffff));
    actual.estimate(a, b); actual.predict(a, b, 256, image);
    check(std::all_of(image.begin(), image.end(), [](auto px) { return px == clearPixel; }), "scene cut extrapolated");
}
void failover() {
    int attempt = 0;
    Motion motion([&]() -> std::unique_ptr<Backend> {
        ++attempt;
        if (attempt <= 2) return std::make_unique<Failure>(attempt == 2);
        return {};
    });
    Motion cpu({});
    compareMotion(motion, cpu, 4, 0);
    check(attempt == 3 && motion.name() == "CPU", "fallback chain did not reach CPU");
}
}
int main(int argc, char** argv) {
    try {
        const char* mode = argc > 1 ? argv[1] : "auto";
        Motion actual(hardwareBackends(mode)), cpu({});
        const auto chosen = actual.name();
        std::printf("backend=%s\n", chosen.c_str());
        if (std::string(mode) == "amd" || std::string(mode) == "nvidia") check(chosen != "CPU", "requested hardware unavailable");
        if (std::string(mode) == "cpu") check(chosen == "CPU", "forced CPU not selected");
        compareMotion(actual, cpu, 4, 0);
        compareMotion(actual, cpu, 0, -4);
        check(actual.name() == chosen, "hardware unexpectedly fell back during the pixel check");
        failover();
        return 0;
    } catch (const std::exception& e) { std::fprintf(stderr, "%s\n", e.what()); return 1; }
}
