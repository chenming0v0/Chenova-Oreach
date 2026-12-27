// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "android_hooks.h"
#include "crypto.h"
namespace oreach::android_host {
bool pairing_allowed(std::string_view) { return false; }

bool authorized_certificate(std::string_view certificate) {
  auto host = active_host();
  if (!host) return false;
  Json receipt;
  {
    std::lock_guard lock(host->mutex);
    if (!host->ready || host->interrupted || !host->attempt || host->attempt->certificate != certificate) return false;
    if (host->attempt->verified) return true;
    host->attempt->verified = true;
    receipt = {{"schema_version",1},{"attempt",host->attempt->key}};
  }
  host->emit(OREACH_MEDIA_EVENT_PAIRING_VERIFIED, 0, &receipt);
  return true;
}

void arm_pairing(Host &host, const Json &body) {
  keys(body,{"schema_version","attempt","request"});
  const auto &key = body.at("attempt");
  keys(key,{"media_id","generation","attempt_id"});
  const auto &request = body.at("request");
  keys(request,{"client_unique_id","client_name","client_certificate"});
  auto pem = request.at("client_certificate").get<std::string>();
  require(!pem.empty() && pem.size() <= 16384, -2, 6, "Invalid client certificate length");
  auto certificate = crypto::x509(pem);
  require(bool(certificate), -2, 6, "Invalid client certificate");
  auto attempt = std::make_shared<PairAttempt>();
  attempt->key = key;
  attempt->certificate = crypto::pem(certificate);
  std::lock_guard lock(host.mutex);
  require(host.ready && !host.interrupted && !host.attempt, -8, 6, "Host unavailable");
  require(key.at("media_id")==host.context.media_id && key.at("generation")==host.context.generation,-6,6,"Session mismatch");
  require(host.used_attempts.insert(key.at("attempt_id").get<std::string>()).second,-6,6,"Attempt already used");
  host.attempt = std::move(attempt);
}

void cancel_pairing(Host &host, const Json *body) {
  std::lock_guard lock(host.mutex);
  if (body) require(host.attempt && body->at("attempt") == host.attempt->key,-6,6,"Session mismatch");
  host.attempt.reset();
}
}
