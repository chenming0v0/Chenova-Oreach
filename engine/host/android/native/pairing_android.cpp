// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "nvhttp.h"
#include <openssl/crypto.h>
namespace oreach::android_host {
namespace {
void validate_key(const Host &h,const Json &key) {
  keys(key,{"media_id","generation","attempt_id"});
  require(key.at("media_id")==h.context.media_id && key.at("generation")==h.context.generation,-6,6,"Pairing context mismatch");
  auto id=key.at("attempt_id").get<std::string>();require(!id.empty()&&id.size()<=128,-2,6,"Invalid attempt id");
}
}
bool pairing_allowed(std::string_view unique) {
  auto h=active_host();if(!h||!h->ready||h->interrupted)return false;
  std::lock_guard lock(h->mutex);
  return h->attempt&&!h->attempt->cancelled&&!h->attempt->submitted&&h->attempt->error==0&&h->attempt->unique_id==unique;
}
void arm_pairing(Host &h,const Json &j) {
  keys(j,{"schema_version","attempt","request"});validate_key(h,j.at("attempt"));
  const auto &r=j.at("request");keys(r,{"client_unique_id","client_name","pin"});
  auto a=std::make_shared<PairAttempt>();a->key=j.at("attempt");
  a->unique_id=r.at("client_unique_id").get<std::string>();a->name=r.at("client_name").get<std::string>();a->pin=r.at("pin").get<std::string>();
  require(nvhttp::is_valid_pairing_pin(a->pin)&&nvhttp::is_valid_pairing_name(a->name)&&!a->unique_id.empty()&&a->unique_id.size()<=128,-2,6,"Invalid pairing request");
  require(h.ready&&!h.interrupted,-8,6,"Host not ready for pairing");
  {std::lock_guard lock(h.mutex);require(!h.attempt||h.attempt->cancelled||h.attempt->submitted||h.attempt->error,-4,6,"Another pairing attempt is armed");}
  if(h.pair_watcher.joinable())h.pair_watcher.join();
  // 拒绝已有 pending，避免把上一尝试的未批准请求绑定到新 attempt。
  require(nvhttp::get_pending_pairings().empty(),-18,6,"Unassociated pending pairing exists");
  {
    std::lock_guard lock(h.mutex);
    require(h.used_attempts.insert(a->key.at("attempt_id").get<std::string>()).second,-6,6,"Pairing attempt cannot be reused");h.attempt=a;
  }
  h.pair_watcher=std::jthread([&h,a] {
    try {
      auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(30);
      for(;;) {
        {std::lock_guard lock(h.mutex);if(a->cancelled||h.interrupted)return;}
        auto pending=nvhttp::get_pending_pairings();
        std::unique_lock lock(h.mutex);
        if(a->cancelled||h.interrupted) {
          lock.unlock();for(const auto &p:pending)nvhttp::cancel_pairing(p.id);return;
        }
        if(pending.size()>1){a->error=-18;h.wake.notify_all();lock.unlock();for(const auto &p:pending)nvhttp::cancel_pairing(p.id);return;}
        if(pending.size()==1){a->upstream_id=pending.front().id;h.wake.notify_all();return;}
        if(std::chrono::steady_clock::now()>=deadline){a->error=-21;h.wake.notify_all();return;}
        h.wake.wait_for(lock,std::chrono::milliseconds(20),[&]{return a->cancelled||h.interrupted;});
      }
    } catch(...){std::lock_guard lock(h.mutex);a->error=-25;h.wake.notify_all();}
  });
}
void submit_pin(Host &h,const Json &j) {
  keys(j,{"schema_version","media_id","generation","attempt_id","pin"});
  Json key={{"media_id",j.at("media_id")},{"generation",j.at("generation")},{"attempt_id",j.at("attempt_id")}};validate_key(h,key);
  std::shared_ptr<PairAttempt>a;std::string upstream,pin,name;
  {
    std::unique_lock lock(h.mutex);a=h.attempt;
    require(a&&a->key==key,-6,6,"No matching armed attempt");
    require(j.at("pin")==a->pin,-2,6,"PIN does not match armed attempt");
    h.wake.wait(lock,[&]{return a->cancelled||h.interrupted||a->error||!a->upstream_id.empty();});
    require(!a->cancelled&&!h.interrupted,-17,6,"Pairing cancelled");
    require(!a->error,a->error,6,a->error==-18?"Multiple pending pairings":"Pending pairing unavailable");
    require(!a->submitted,-8,6,"PIN already submitted");
    a->submitted=true;upstream=a->upstream_id;pin=a->pin;name=a->name;
  }
  auto cleanse=util::fail_guard([&]{OPENSSL_cleanse(pin.data(),pin.size());std::lock_guard lock(h.mutex);OPENSSL_cleanse(a->pin.data(),a->pin.size());a->pin.clear();});
  Json payload={{"schema_version",1},{"attempt",key}};
  h.emit(OREACH_MEDIA_EVENT_PAIRING_SUBMITTED,0,&payload);
  // 上游在自己的 completion condition 上等待；不持 Host::mutex，因此 cancel 可立即进入。
  bool verified=nvhttp::pin(upstream,pin,name);
  {std::lock_guard lock(h.mutex);require(!a->cancelled&&!h.interrupted,-17,6,"Pairing cancelled");}
  h.emit(OREACH_MEDIA_EVENT_PAIRING_VERIFIED,verified?0:-16,&payload);
  require(verified,-16,6,"GameStream cryptographic pairing failed");
}
void cancel_pairing(Host &h,const Json *j) {
  std::string upstream;
  {
    std::lock_guard lock(h.mutex);
    if(j){keys(*j,{"schema_version","attempt"});validate_key(h,j->at("attempt"));require(h.attempt&&h.attempt->key==j->at("attempt"),-6,6,"Pairing attempt mismatch");}
    if(h.attempt){h.attempt->cancelled=true;upstream=h.attempt->upstream_id;}
    h.wake.notify_all();
  }
  if(!upstream.empty())nvhttp::cancel_pairing(upstream);
}
}
