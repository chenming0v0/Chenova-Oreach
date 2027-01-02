// SPDX-License-Identifier: AGPL-3.0-only
#include "bridge.h"
#include "client_stream_control.h"
namespace om {
static std::mutex registry_mutex;
static std::map<uint64_t,std::shared_ptr<Client>> registry;
static uint64_t next_id=1;
std::shared_ptr<Client> lookup(uint64_t id) {
    std::lock_guard<std::mutex> lock(registry_mutex); auto i=registry.find(id);
    require(i!=registry.end(),-7,1,"媒体句柄已失效"); return i->second;
}
static void state(Client& c,bool condition) { require(c.configured && active.load()==&c && condition,-8,1,"媒体调用顺序无效"); cancelled(c,1); }
static void upstream(Client& c,int rc,int stage,const char* detail) {
    if(rc) { cancelled(c,stage); throw Failure(c.transport_error?c.transport_error.load():stage==6?-16:-25,stage,detail,rc); }
}
// 缓存重启只读取原身份；缺项时禁止进入 init_identity 的生成/写入路径。
static void cached_secret(Client& c,const std::string& key,Secret& value) {
    require(read_secret(c,key,value)==0&&!value.data.empty(),-16,6,"已有配对缓存缺失或为空");
}
static void cached_identity(Client& c) {
    Secret local,peer;
    cached_secret(c,"gamestream/v1/local/client_unique_id",local);
    cached_secret(c,c.secret_namespace+"client_unique_id",peer);
    require(std::string(local.data.begin(),local.data.end())==c.unique_id&&peer.data==local.data,-19,6,"缓存配对客户端身份已改变");
    cached_secret(c,c.secret_namespace+"client_certificate_pem",c.certificate);
    cached_secret(c,c.secret_namespace+"client_private_key_pem",c.private_key);
    cached_secret(c,c.secret_namespace+"server_certificate_der",c.server_der);
    unsigned char hash[32]; unsigned length=0;
    require(EVP_Digest(c.server_der.data.data(),c.server_der.data.size(),hash,&length,EVP_sha256(),nullptr)==1&&length==32,-25,6,"缓存证书指纹计算失败");
    static const char hex[]="0123456789abcdef"; std::string fingerprint;
    for(auto byte:hash) { fingerprint+=hex[byte>>4]; fingerprint+=hex[byte&15]; }
    require(fingerprint==c.fingerprint,-19,6,"缓存证书与可信offer不一致");
}
static void ensure_server(Client& c,bool cached=false) {
    if(c.initialized) return;
    if(cached) cached_identity(c); else if(c.certificate.data.empty()) init_identity(c);
    init_http();
    int rc=gs_init(&c.server,const_cast<char*>(c.url_address.c_str()),c.config["endpoint"]["base_port"].get<uint16_t>(),nullptr,0,true);
    upstream(c,rc,6,"读取GameStream serverinfo失败");
    require(c.server.serverInfo.serverInfoAppVersion && c.server.serverMajorVersion==7,-3,9,"当前客户端只接受GameStream 7协议");
    // 仅接受由本次授权通道或同会话缓存固定的 HTTPS 证书。
    c.server.paired=c.server.paired&&(!c.candidate_der.data.empty()||!c.server_der.data.empty()); c.paired=c.server.paired;
    c.initialized=true;
}
struct OperationDeadline { Client& c; explicit OperationDeadline(Client& c):c(c) { begin(c); } ~OperationDeadline() { end(c); } };
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_create_v1(const oreach_media_events_v1* events,const oreach_media_secret_store_v1* secrets,uint64_t* out,oreach_media_error_v1* error) {
    if(out) *out=0;
    return om::boundary(error,[&]{
        om::require(out && om::valid(events)&&events->on_event && om::valid(secrets)&&secrets->read&&secrets->write&&secrets->remove,-2,1,"回调表或输出句柄无效");
        auto c=std::make_shared<om::Client>(); c->events=*events; c->secrets=*secrets;
        std::lock_guard<std::mutex> lock(om::registry_mutex); c->id=om::next_id++; om::registry.emplace(c->id,c); *out=c->id;
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_configure_v1(uint64_t id,const oreach_media_bytes_v1* json,const oreach_media_video_sink_v1* video,const oreach_media_audio_sink_v1* audio,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{
        auto c=om::lookup(id); std::lock_guard<std::mutex> lock(c->control);
        om::require(!c->configured&&!c->cancelled,-8,1,"客户端已配置或已停止，请创建新句柄");
        om::require(om::valid(video)&&video->setup&&video->start&&video->submit&&video->stop&&video->cleanup&&video->capabilities<=7&&!video->reserved,-2,1,"视频回调表无效");
        om::require(om::valid(audio)&&audio->setup&&audio->start&&audio->submit&&audio->stop&&audio->cleanup&&audio->capabilities<=1&&!audio->reserved,-2,1,"音频回调表无效");
        auto request=om::parse(json); om::validate_configuration(*c,request);
        om::Client* empty=nullptr; om::require(om::active.compare_exchange_strong(empty,c.get()),-4,9,"已有活动Moonlight会话");
        c->video=*video; c->audio=*audio; c->configured=true;
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_certificate_v1(uint64_t id,oreach_media_buffer_v1* output,oreach_media_error_v1* error) {
    int copied=0;
    int status=om::boundary(error,[&]{
        auto c=om::lookup(id); std::lock_guard lock(c->control); om::state(*c,!c->initialized&&!c->launched);
        om::require(om::valid(output)&&(!output->capacity||output->data),-2,6,"证书缓冲区无效");
        om::init_identity(*c);
        copied=om::copy_buffer(output,c->certificate.data.data(),c->certificate.data.size());
    });
    return status?status:copied;
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_authenticate_v1(uint64_t id,const oreach_media_bytes_v1* json,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{
        auto c=om::lookup(id); std::lock_guard lock(c->control); om::state(*c,!c->initialized&&!c->launched);
        auto r=om::parse(json); om::keys(r,{"schema_version","attempt","client_unique_id","server_certificate"}); om::version(r);
        const auto &a=r.at("attempt"); om::keys(a,{"media_id","generation","attempt_id"});
        om::require(a.at("media_id")==c->context.media_id && a.at("generation")==c->context.generation && r.at("client_unique_id")==c->unique_id,-6,6,"证书不属于当前会话");
        om::string(a,"attempt_id",128);
        const auto pem=om::string(r,"server_certificate",16384);
        om::require(oreach_gs_candidate(pem.c_str())==GS_OK,-19,6,"主机证书与会话指纹不符");
        om::OperationDeadline deadline(*c); om::ensure_server(*c);
        om::require(c->paired,-5,6,"主机未接受当前客户端证书");
        om::require(oreach_gs_commit_candidate()==GS_OK,-26,6,"保存已验证的主机证书失败");
        Json receipt={{"schema_version",1},{"attempt",a}}; om::emit(*c,OREACH_MEDIA_EVENT_PAIRING_VERIFIED,&receipt);
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_revalidate_pairing_v2(uint64_t id,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{
        auto c=om::lookup(id); std::lock_guard<std::mutex> lock(c->control);
        om::state(*c,!c->initialized&&!c->launched);
        om::OperationDeadline deadline(*c); om::ensure_server(*c,true);
        om::cancelled(*c,6);
        // 固定DER使既有上游只请求HTTPS serverinfo；失败不会降级到HTTP或PIN。
        om::require(!c->server_der.data.empty()&&c->server.paired&&c->paired,-16,6,"HTTPS serverinfo未确认已有配对");
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_list_apps_v1(uint64_t id,oreach_media_buffer_v1* output,oreach_media_error_v1* error) {
    int buffer_code=0;
    int rc=om::boundary(error,[&]{
        om::require(om::valid(output)&&(!output->capacity||output->data),-2,7,"应用列表输出缓冲无效");
        auto c=om::lookup(id); std::lock_guard<std::mutex> lock(c->control); om::state(*c,c->paired);
        if(c->apps.is_null()) {
            om::OperationDeadline deadline(*c); PAPP_LIST list=nullptr;
            int result=gs_applist(&c->server,&list);
            struct Free { PAPP_LIST p; ~Free(){while(p){auto n=p->next; free(p->name);free(p);p=n;}} } free_list{list};
            om::upstream(*c,result,7,"读取真实应用列表失败"); Json apps=Json::array();
            for(auto p=list;p;p=p->next) { om::require(p->id>0&&p->name&&*p->name,-20,7,"应用列表包含无效条目"); apps.push_back({{"app_id",p->id},{"app_name",p->name}}); }
            c->apps={{"schema_version",1},{"apps",apps}};
        }
        auto body=c->apps.dump(); om::require(body.size()<=65536,-25,7,"应用列表超过合同容量");
        buffer_code=om::copy_buffer(output,body.data(),body.size());
    });
    if(!rc && buffer_code) return om::status(error,buffer_code,7,"应用列表缓冲不足"); return rc;
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_launch_v1(uint64_t id,const oreach_media_bytes_v1* json,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{
        auto c=om::lookup(id); std::lock_guard<std::mutex> lock(c->control); om::state(*c,c->paired&&!c->launched&&!c->apps.is_null());
        auto r=om::parse(json); om::keys(r,{"schema_version","app","resume"}); om::version(r); om::keys(r["app"],{"app_id","app_name"});
        int app=om::number(r["app"],"app_id",1,INT_MAX); auto name=om::string(r["app"],"app_name",512); c->resume=r["resume"].get<bool>();
        auto expected=c->config["offer"]["app"]; size_t matches=0;
        for(auto& candidate:c->apps["apps"]) if(candidate["app_name"]==expected["app_name"] && (expected["app_id"].is_null() || expected["app_id"]==candidate["app_id"])) { ++matches; om::require(candidate==r["app"],-20,7,"应用选择与offer不一致"); }
        om::require(matches==1,-20,7,"offer应用不存在或不唯一");
        om::require(!c->resume || c->server.currentGame==app,-8,8,"只能恢复同一已运行应用");
        om::require(c->resume || c->server.currentGame==0,-4,8,"host已有运行中的应用，需要显式resume");
        int requested=c->stream.supportedVideoFormats;
        int scm=requested==VIDEO_FORMAT_H264?SCM_H264:requested==VIDEO_FORMAT_H265?SCM_HEVC:requested==VIDEO_FORMAT_H265_MAIN10?SCM_HEVC_MAIN10:requested==VIDEO_FORMAT_AV1_MAIN8?SCM_AV1_MAIN8:SCM_AV1_MAIN10;
        om::require(c->server.serverInfo.serverCodecModeSupport&scm,-3,9,"serverinfo未确认请求的codec");
        om::OperationDeadline deadline(*c); int rc=gs_start_app(&c->server,&c->stream,app,false,false,0); om::upstream(*c,rc,8,"GameStream launch/resume失败");
        const char* url=c->server.serverInfo.rtspSessionUrl; om::require(url&&*url,-25,8,"launch缺少sessionUrl0");
        auto colon=strrchr(url,':'); om::require(colon && strtol(colon+1,nullptr,10)==c->config["endpoint"]["ports"]["rtsp"].get<int>(),-2,5,"sessionUrl0的RTSP端口不属于当前route");
        c->server.serverInfo.address=c->address.c_str(); c->launched=true;
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_start_v1(uint64_t id,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{
        auto c=om::lookup(id); std::lock_guard<std::mutex> lock(c->control); om::state(*c,c->launched&&!c->connected&&!c->upstream_active);
        om::OperationDeadline deadline(*c); c->starting=true; c->last_video_feedback_us=0;
        struct Starting { om::Client& c; ~Starting(){c.starting=false;c.queue_wake.notify_all();if(c.watchdog.joinable())c.watchdog.join();} } starting{*c};
        c->watchdog=std::thread([c]{ std::unique_lock<std::mutex> lock(c->queue_mutex); while(c->starting) { c->queue_wake.wait_for(lock,std::chrono::milliseconds(25)); if(oreach_moonlight_cancelled()) LiInterruptConnection(); } });
        CONNECTION_LISTENER_CALLBACKS cl{}; DECODER_RENDERER_CALLBACKS dr{}; AUDIO_RENDERER_CALLBACKS ar{}; om::init_callbacks(*c,cl,dr,ar);
        int rc=LiStartConnection(&c->server.serverInfo,&c->stream,&cl,&dr,&ar,c.get(),0,c.get(),0);
        if(!rc) { c->connected=true; c->upstream_active=true; }
        if(rc) om::upstream(*c,rc,9,"Moonlight建流失败");
        if(c->callback_error) throw om::Failure(c->callback_error,c->callback_stage,"媒体sink启动失败");
        om::cancelled(*c,9); om::start_inputs(*c);
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_input_v1(uint64_t id,const oreach_media_bytes_v1* json,uint32_t* accepted,oreach_media_error_v1* error) {
    if(accepted) *accepted=0;
    return om::boundary(error,[&]{
        om::require(accepted,-2,13,"缺少输入计数输出"); auto c=om::lookup(id); auto r=om::parse(json);
        std::lock_guard<std::mutex> lock(c->queue_mutex); om::require(c->connected&&!c->cancelled&&!c->input_stop,-8,13,"输入连接已停止");
        om::validate_inputs(*c,r); auto n=r["events"].size(); om::require(c->queued_events+n<=256,-24,13,"输入队列已满，整批未入队");
        c->input_queue.push_back(std::move(r["events"])); c->queued_events+=n; *accepted=(uint32_t)n; c->queue_wake.notify_one();
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_interrupt_v1(uint64_t id,oreach_media_error_v1* error) { return om::boundary(error,[&]{om::interrupt(*om::lookup(id));}); }
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_request_idr_v1(uint64_t id,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{auto c=om::lookup(id);std::lock_guard<std::mutex> lock(c->queue_mutex);om::require(c->connected&&!c->cancelled&&!c->input_stop,-8,10,"IDR连接已停止");c->idr=true;c->queue_wake.notify_one();});
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_stop_v1(uint64_t id,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{
        auto c=om::lookup(id); om::interrupt(*c); std::lock_guard<std::mutex> lock(c->control);
        if(!c->configured) return;
        bool connected;
        { std::lock_guard<std::mutex> q(c->queue_mutex); connected=c->connected.exchange(false); c->input_stop=true; }
        om::stop_inputs(*c);
        if(c->upstream_active) { LiStopConnection(); c->upstream_active=false; }
        (void)connected;
        om::cleanup_sinks(*c); om::free_server(*c);
        OPENSSL_cleanse(c->stream.remoteInputAesKey,16); OPENSSL_cleanse(c->stream.remoteInputAesIv,16);
        for(auto secret:{&c->certificate,&c->private_key,&c->server_der,&c->candidate_der}) { if(!secret->data.empty()) OPENSSL_cleanse(secret->data.data(),secret->data.size()); secret->data.clear(); }
        om::Client* expected=c.get(); om::require(om::active.compare_exchange_strong(expected,nullptr),-27,14,"活动会话登记不一致");
        c->configured=false;
    });
}
OM_EXPORT int32_t OREACH_MEDIA_CALL oreach_media_client_destroy_v1(uint64_t id,oreach_media_error_v1* error) {
    return om::boundary(error,[&]{ auto c=om::lookup(id); std::unique_lock<std::mutex> lock(c->control,std::try_to_lock);
        om::require(lock.owns_lock()&&!c->configured&&!c->starting,-4,14,"必须完成stop后再销毁");
        std::lock_guard<std::mutex> registry_lock(om::registry_mutex); om::registry.erase(id);
    });
}
