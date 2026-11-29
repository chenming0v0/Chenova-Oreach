// SPDX-License-Identifier: AGPL-3.0-only
#pragma once
#include <stddef.h>
#include <stdint.h>
#include <openssl/x509.h>
#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <winsock2.h>
#else
#include <arpa/inet.h>
#endif
#ifdef __cplusplus
extern "C" {
#endif
typedef unsigned char uuid_t[16];
void uuid_generate_random(uuid_t value);
void uuid_unparse(const uuid_t value, char* output);
int oreach_gs_identity(char* id, size_t id_size, X509** cert, EVP_PKEY** key, char* hex, size_t hex_size);
unsigned short oreach_gs_https_port(void);
int oreach_gs_has_pin(void);
int oreach_gs_candidate(const char* pem);
int oreach_gs_commit_candidate(void);
int oreach_gs_valid_hex(const char* text, size_t min, size_t max);
int oreach_gs_resume(void);
void gs_reset_identity(void);
int oreach_moonlight_cancelled(void);
unsigned short oreach_moonlight_map_port(unsigned short port, int udp);
#ifdef __cplusplus
}
#endif
