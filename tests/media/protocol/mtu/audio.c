// SPDX-License-Identifier: AGPL-3.0-only
// 调用锁定Opus与OpenSSL库验证真实编码长度；不构造另一套媒体密码协议。
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <opus_multistream.h>
#include <openssl/evp.h>
#include "Limelight.h"
#include "RtpAudioQueue.h"
#define CHECK(v) do { if (!(v)) { fprintf(stderr, "check failed: %s:%d: %s\n", __FILE__, __LINE__, #v); exit(1); } } while (0)
struct Mode { int channels, streams, coupled, rate, ms; };
int main(void) {
    CHECK(getenv("GITHUB_ACTIONS") && !strcmp(getenv("GITHUB_ACTIONS"), "true"));
    CHECK(getenv("RUNNER_ENVIRONMENT") && !strcmp(getenv("RUNNER_ENVIRONMENT"), "github-hosted"));
    CHECK(sizeof(RTP_PACKET) == 12 && sizeof(AUDIO_FEC_HEADER) == 12);
    // 高质量环绕只协商5ms；普通档包含慢解码器10ms，另覆盖高质量立体声。
    const struct Mode modes[] = {
        {2,1,1,96000,5}, {2,1,1,96000,10}, {2,1,1,512000,5},
        {6,4,2,256000,5}, {6,4,2,256000,10}, {6,6,0,1536000,5},
        {8,5,3,450000,5}, {8,5,3,450000,10}, {8,8,0,2048000,5},
    };
    unsigned largest = 0;
    for (unsigned i = 0; i < sizeof(modes)/sizeof(modes[0]); ++i) {
        const struct Mode m = modes[i];
        unsigned char mapping[8], encoded[1400], cipher[1424], key[16] = {0}, iv[16] = {0};
        float pcm[480*8];
        for (int ch = 0; ch < m.channels; ++ch) mapping[ch] = (unsigned char)ch;
        int err = 0;
        OpusMSEncoder *encoder = opus_multistream_encoder_create(48000, m.channels, m.streams, m.coupled, mapping, OPUS_APPLICATION_RESTRICTED_LOWDELAY, &err);
        CHECK(encoder && err == OPUS_OK);
        CHECK(opus_multistream_encoder_ctl(encoder, OPUS_SET_BITRATE(m.rate)) == OPUS_OK);
        CHECK(opus_multistream_encoder_ctl(encoder, OPUS_SET_VBR(0)) == OPUS_OK);
        const int samples = m.ms * 48;
        const int bound = (m.rate * m.ms + 4000) / 8000;
        unsigned seed = 73, observed = 0;
        for (int frame = 0; frame < 96; ++frame) {
            for (int n = 0; n < samples * m.channels; ++n) {
                seed = seed * 1664525u + 1013904223u;
                pcm[n] = frame < 32 ? 0.0f : frame < 64 ? (n % 97 == 0 ? 1.0f : 0.0f) : ((float)(seed & 65535u) / 32768.0f - 1.0f);
            }
            int bytes = opus_multistream_encode_float(encoder, pcm, samples, encoded, sizeof(encoded));
            CHECK(bytes > 0 && bytes <= bound);
            EVP_CIPHER_CTX *ctx = EVP_CIPHER_CTX_new();
            int written = 0, final = 0;
            CHECK(ctx && EVP_EncryptInit_ex(ctx, EVP_aes_128_cbc(), NULL, key, iv) == 1);
            CHECK(EVP_EncryptUpdate(ctx, cipher, &written, encoded, bytes) == 1);
            CHECK(EVP_EncryptFinal_ex(ctx, cipher + written, &final) == 1);
            EVP_CIPHER_CTX_free(ctx);
            CHECK(written + final == (bytes / 16 + 1) * 16);
            unsigned fec_udp = (unsigned)(written + final + sizeof(RTP_PACKET) + sizeof(AUDIO_FEC_HEADER));
            CHECK(fec_udp <= 1320);
            if (fec_udp > observed) observed = fec_udp;
        }
        printf("{\"kind\":\"real-opus-cbc-length\",\"channels\":%d,\"bitrate\":%d,\"duration_ms\":%d,\"opus_bound\":%d,\"fec_udp_max\":%u,\"media_presented\":false}\n", m.channels, m.rate, m.ms, bound, observed);
        if (observed > largest) largest = observed;
        opus_multistream_encoder_destroy(encoder);
    }
    CHECK(largest == 1320);
    return 0;
}
