// SPDX-License-Identifier: AGPL-3.0-only
// 云端生命周期ABI夹具：替代网络/native，不产生真实配对、媒体或呈现证据。
#include "oreach_media_v1.h"
#include <nlohmann/json.hpp>
#include <atomic>
#include <condition_variable>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#ifdef _WIN32
#define TEST_EXPORT extern "C" __declspec(dllexport)
#else
#define TEST_EXPORT extern "C" __attribute__((visibility("default")))
#endif
using Json = nlohmann::json;
namespace {
struct Client {
    uint64_t id;
    oreach_media_events_v1 events;
    oreach_media_secret_store_v1 secrets;
    std::atomic<bool> cancelled{false};
    Json config;
};
std::mutex mutex;
std::condition_variable wake;
std::map<uint64_t,std::shared_ptr<Client>> clients;
uint64_t next_id=1;
Json trace=Json::array(), settings=Json::object();
std::shared_ptr<Client> lookup(uint64_t id) {
    std::lock_guard<std::mutex> lock(mutex);
    return clients.at(id);
}
Json parse(const oreach_media_bytes_v1* bytes) {
    return Json::parse(bytes->data,bytes->data+bytes->len);
}
oreach_media_bytes_v1 bytes(const std::string& value) {
    return {1,sizeof(oreach_media_bytes_v1),(const uint8_t*)value.data(),value.size()};
}
int copy(oreach_media_buffer_v1* out,const std::string& value) {
    out->written=value.size();
    if(out->capacity<value.size()) return OREACH_MEDIA_BUFFER_TOO_SMALL;
    if(!value.empty()) std::memcpy(out->data,value.data(),value.size());
    return 0;
}
int enter(const std::shared_ptr<Client>& client,const char* stage,oreach_media_error_v1* error) {
    std::unique_lock<std::mutex> lock(mutex);
    trace.push_back({{"call",stage},{"handle",client->id}});
    bool cleanup=std::strcmp(stage,"stop")==0||std::strcmp(stage,"destroy")==0;
    wake.wait(lock,[&]{return settings.value("block","")!=stage||(!cleanup&&client->cancelled);});
    int code=(!cleanup&&client->cancelled)?OREACH_MEDIA_CANCELLED:
        settings.value("fault","")==stage?settings.value("code",OREACH_MEDIA_NATIVE_FAILURE):0;
    if(code&&error) { error->code=code; error->stage=9; }
    return code;
}
int read(Client& client,const std::string& key,std::string& value) {
    auto k=bytes(key); oreach_media_buffer_v1 out{1,sizeof(out)};
    int code=client.secrets.read(client.secrets.userdata,&k,&out,nullptr);
    if(code!=0&&code!=OREACH_MEDIA_BUFFER_TOO_SMALL) return code;
    value.resize(out.written); out.data=(uint8_t*)value.data(); out.capacity=value.size();
    return client.secrets.read(client.secrets.userdata,&k,&out,nullptr);
}
int write(Client& client,const std::string& key,const std::string& value) {
    auto k=bytes(key),v=bytes(value);
    return client.secrets.write(client.secrets.userdata,&k,&v,nullptr);
}
void event(Client& client,uint32_t kind) {
    oreach_media_event_v1 value{1,sizeof(value)};
    auto context=client.config["context"];
    value.context={1,sizeof(value.context),context["media_id"],context["wire_media_id"],context["generation"]};
    value.kind=kind; value.payload={1,sizeof(value.payload),nullptr,0};
    client.events.on_event(client.events.userdata,&value);
}
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_test_restart_command(const oreach_media_bytes_v1* request) {
    auto command=parse(request);
    std::lock_guard<std::mutex> lock(mutex);
    if(command.value("reset",false)) {
        if(!clients.empty()) return OREACH_MEDIA_BUSY;
        next_id=1; trace=Json::array(); settings=Json::object();
    }
    settings.update(command); wake.notify_all(); return 0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_test_restart_snapshot(oreach_media_buffer_v1* out) {
    std::lock_guard<std::mutex> lock(mutex);
    return copy(out,Json({{"trace",trace},{"handles",clients.size()}}).dump());
}
TEST_EXPORT void OREACH_MEDIA_CALL oreach_test_restart_sink_close() {
    std::lock_guard<std::mutex> lock(mutex);
    trace.push_back({{"call","sink_close"}});
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_create_v1(const oreach_media_events_v1* events,const oreach_media_secret_store_v1* secrets,uint64_t* out,oreach_media_error_v1*) {
    std::lock_guard<std::mutex> lock(mutex);
    auto client=std::make_shared<Client>(); client->id=next_id++; client->events=*events; client->secrets=*secrets;
    clients.emplace(client->id,client); *out=client->id;
    trace.push_back({{"call","create"},{"handle",*out}}); return 0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_configure_v1(uint64_t id,const oreach_media_bytes_v1* request,const oreach_media_video_sink_v1*,const oreach_media_audio_sink_v1*,oreach_media_error_v1* error) {
    auto client=lookup(id); client->config=parse(request);
    return enter(client,"configure",error);
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_certificate_v1(uint64_t,oreach_media_buffer_v1 *out,oreach_media_error_v1*) {
    const char cert[]="test-client-certificate";
    out->written=sizeof(cert)-1;
    if(out->capacity<out->written) return OREACH_MEDIA_BUFFER_TOO_SMALL;
    std::memcpy(out->data,cert,out->written);return 0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_authenticate_v1(uint64_t id,const oreach_media_bytes_v1*,oreach_media_error_v1* error) {
    auto client=lookup(id); if(int code=enter(client,"pair",error)) return code;
    std::string prefix=client->config["secret_namespace"], identity=client->config["client_unique_id"];
    for(auto item:std::map<std::string,std::string>{{"client_unique_id",identity},{"client_certificate_pem","mock-certificate"},{"client_private_key_pem","mock-key"},{"server_certificate_der",client->config["offer"]["server_certificate_sha256"]}})
        if(int code=write(*client,prefix+item.first,item.second)) return code;
    return 0;
}
#ifndef OREACH_TEST_LEGACY_ONLY
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_revalidate_pairing_v2(uint64_t id,oreach_media_error_v1* error) {
    auto client=lookup(id); if(int code=enter(client,"revalidate",error)) return code;
    std::string prefix=client->config["secret_namespace"], value;
    for(const char* key:{"client_unique_id","client_certificate_pem","client_private_key_pem","server_certificate_der"}) {
        if(read(*client,prefix+key,value)||value.empty()) return OREACH_MEDIA_PAIRING_FAILED;
        if(std::strcmp(key,"client_unique_id")==0&&value!=client->config["client_unique_id"]) return OREACH_MEDIA_CERTIFICATE_CHANGED;
        if(std::strcmp(key,"server_certificate_der")==0&&value!=client->config["offer"]["server_certificate_sha256"]) return OREACH_MEDIA_CERTIFICATE_CHANGED;
    }
    if(read(*client,"gamestream/v1/local/client_unique_id",value)) return OREACH_MEDIA_PAIRING_FAILED;
    return value==client->config["client_unique_id"]?0:OREACH_MEDIA_CERTIFICATE_CHANGED;
}
#endif
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_list_apps_v1(uint64_t id,oreach_media_buffer_v1* out,oreach_media_error_v1* error) {
    auto client=lookup(id); if(int code=enter(client,"list",error)) return code;
    std::lock_guard<std::mutex> lock(mutex);
    return copy(out,Json({{"schema_version",1},{"apps",Json::array({{{"app_id",settings.value("app_id",1)},{"app_name","Desktop"}}})}}).dump());
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_launch_v1(uint64_t id,const oreach_media_bytes_v1* request,oreach_media_error_v1* error) {
    auto client=lookup(id); auto launch=parse(request); bool resume=launch["resume"];
    if(int code=enter(client,resume?"resume":"launch",error)) return code;
    std::lock_guard<std::mutex> lock(mutex);
    return settings.value("busy",false)&&!resume?OREACH_MEDIA_BUSY:0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_start_v1(uint64_t id,oreach_media_error_v1* error) {
    auto client=lookup(id); if(int code=enter(client,"start",error)) return code;
    bool terminal;
    { std::lock_guard<std::mutex> lock(mutex); terminal=settings.value("terminal_on_start",false); }
    event(*client,terminal?OREACH_MEDIA_EVENT_STOP_REQUESTED:OREACH_MEDIA_EVENT_CONNECTION_STARTED);
    return 0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_interrupt_v1(uint64_t id,oreach_media_error_v1*) {
    std::lock_guard<std::mutex> lock(mutex);
    auto it=clients.find(id); if(it==clients.end()) return OREACH_MEDIA_STALE_HANDLE;
    it->second->cancelled=true; trace.push_back({{"call","interrupt"},{"handle",id}}); wake.notify_all(); return 0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_stop_v1(uint64_t id,oreach_media_error_v1* error) {
    return enter(lookup(id),"stop",error);
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_destroy_v1(uint64_t id,oreach_media_error_v1* error) {
    if(int code=enter(lookup(id),"destroy",error)) return code;
    std::lock_guard<std::mutex> lock(mutex); clients.erase(id); return 0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_input_v1(uint64_t,const oreach_media_bytes_v1* request,uint32_t* accepted,oreach_media_error_v1*) {
    *accepted=parse(request)["events"].size(); return 0;
}
TEST_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_request_idr_v1(uint64_t,oreach_media_error_v1*) { return 0; }
