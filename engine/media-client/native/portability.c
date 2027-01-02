// SPDX-License-Identifier: AGPL-3.0-only
#include "bridge.h"
#include <algorithm>
namespace om {
std::atomic<Client*> active{nullptr};
void keys(const Json& j,std::initializer_list<const char*> fields) {
    require(j.is_object() && j.size()==fields.size(),-2,1,"JSON字段不完整或含未知字段");
    for(auto key:fields) require(j.contains(key),-2,1,"JSON缺少必填字段");
}
uint64_t number(const Json& j,const char* key,uint64_t min,uint64_t max) {
    const auto& v=j.at(key);
    require(v.is_number_unsigned() || (v.is_number_integer() && v.get<int64_t>()>=0),-2,1,"整数类型无效");
    auto n=v.get<uint64_t>(); require(n>=min && n<=max,-2,1,"整数超出范围"); return n;
}
std::string string(const Json& j,const char* key,size_t max) {
    auto s=j.at(key).get<std::string>();
    require(!s.empty() && s.size()<=max && s.find('\0')==std::string::npos,-2,1,"字符串无效"); return s;
}
Json parse(const oreach_media_bytes_v1* value) {
    require(valid(value) && value->data && value->len && value->len<=65536,-2,1,"JSON缓冲无效");
    // 拒绝重复键，避免同一请求在 Rust 和 C++ 得到不同结果。
    std::vector<std::vector<std::string>> object_keys;
    auto cb=[&](int,Json::parse_event_t event,Json& parsed) {
        if(event==Json::parse_event_t::object_start) object_keys.emplace_back();
        else if(event==Json::parse_event_t::key) {
            auto name=parsed.get<std::string>(); auto& seen=object_keys.back();
            require(std::find(seen.begin(),seen.end(),name)==seen.end(),-2,1,"JSON键重复"); seen.push_back(name);
        } else if(event==Json::parse_event_t::object_end) object_keys.pop_back();
        return true;
    };
    return Json::parse(value->data,value->data+value->len,cb);
}
void version(const Json& j) { number(j,"schema_version",1,1); }
int copy_buffer(oreach_media_buffer_v1* out,const void* p,size_t n) {
    if(!valid(out) || (out->capacity && !out->data)) return OREACH_MEDIA_INVALID_INPUT;
    out->written=n;
    if(out->capacity<n) return OREACH_MEDIA_BUFFER_TOO_SMALL;
    if(n) std::memcpy(out->data,p,n);
    return 0;
}
int status(oreach_media_error_v1* out,int code,int stage,const char* detail,int upstream) {
    if(valid(out)) {
        out->code=code; out->stage=stage; out->upstream_code=upstream; out->has_upstream_code=upstream!=0;
        copy_buffer(&out->detail,detail,code?std::strlen(detail):0);
    }
    return code;
}
void emit(Client& c,uint32_t kind,const Json* payload,int result) {
    auto ev=OM_INIT(oreach_media_event_v1); ev.context=c.context; ev.kind=kind; ev.status=result;
    std::string body=payload?payload->dump():std::string(); ev.payload=bytes(body.data(),body.size());
    c.events.on_event(c.events.userdata,&ev);
}
void emit_error(Client& c,int code,int stage,const char* detail,int upstream) {
    Json e={{"schema_version",1},{"error",{{"code",code_name(code)},{"stage",stage_name(stage)},{"detail",detail},{"retryable",false},{"upstream_code",upstream?Json(upstream):Json(nullptr)}}}};
    emit(c,OREACH_MEDIA_EVENT_ERROR,&e,code);
}
void cancelled(Client& c,int stage) {
    if(c.cancelled || (c.deadline && now_us()>=c.deadline))
        throw Failure(c.cancelled?-22:-21,stage,c.cancelled?"媒体操作已取消":"媒体操作超时");
}
void begin(Client& c) { cancelled(c,1); c.deadline=now_us()+30000000; c.transport_error=0; }
void end(Client& c) { c.deadline=0; }
void interrupt(Client& c) {
    c.cancelled=true;
    c.queue_wake.notify_all();
    { std::lock_guard<std::mutex> lock(c.http_mutex); if(c.http_multi) curl_multi_wakeup(c.http_multi); }
    if(c.starting) LiInterruptConnection();
}
void free_server(Client& c) {
    free(c.server.gpuType); free(c.server.gsVersion);
    free((void*)c.server.serverInfo.serverInfoAppVersion); free((void*)c.server.serverInfo.serverInfoGfeVersion);
    free((void*)c.server.serverInfo.rtspSessionUrl);
    auto mode=c.server.modes;
    while(mode) { auto next=mode->next; free(mode); mode=next; }
    c.server={}; gs_reset_identity();
}
}
extern "C" void uuid_generate_random(uuid_t value) {
    if(RAND_bytes(value,16)!=1) { memset(value,0,16); if(auto c=om::active.load()) c->cancelled=true; }
    value[6]=(value[6]&15)|64; value[8]=(value[8]&63)|128;
}
extern "C" void uuid_unparse(const uuid_t v,char* output) {
    static const char hex[]="0123456789abcdef"; size_t p=0;
    for(int i=0;i<16;i++) { if(i==4||i==6||i==8||i==10) output[p++]='-'; output[p++]=hex[v[i]>>4]; output[p++]=hex[v[i]&15]; } output[p]=0;
}
extern "C" int oreach_moonlight_cancelled(void) {
    auto c=om::active.load(); return c && (c->cancelled || (c->deadline && om::now_us()>=c->deadline));
}
extern "C" unsigned short oreach_moonlight_map_port(unsigned short port,int udp) {
    auto c=om::active.load(); if(!c) return port;
    auto b=c->server.httpPort;
    // 冻结 v1 同 base；只允许六通道目的端口。未来异 base 仅扩展此处映射表。
    bool allowed=udp?(port==b+9||port==b+10||port==b+11||port==b+21):(port==b||port==b-5||port==b+21);
    if(!allowed) { c->transport_error=OREACH_MEDIA_UNSUPPORTED; return 0; }
    return port;
}
namespace om {
void validate_configuration(Client& c,const Json& j) {
    keys(j,{"schema_version","context","endpoint","offer","options","client_unique_id","secret_namespace"}); version(j);
    const auto& context=j.at("context"); keys(context,{"media_id","wire_media_id","session_id","generation"});
    c.context=OM_INIT(oreach_media_context_v1); c.context.media_id=number(context,"media_id",1,UINT64_MAX);
    c.context.wire_media_id=number(context,"wire_media_id",1,UINT64_MAX); c.context.generation=number(context,"generation",1,UINT64_MAX);
    auto session=string(context,"session_id",256);
    const auto& ep=j.at("endpoint"); keys(ep,{"schema_version","address","base_port","ports"}); version(ep);
    auto base=number(ep,"base_port",6,65514); c.address=string(ep,"address",64);
    unsigned a,b,d,e; char tail; bool ipv4=sscanf(c.address.c_str(),"%u.%u.%u.%u%c",&a,&b,&d,&e,&tail)==4 && a==127 && b<256 && d<256 && e<256;
    require(ipv4 || c.address=="::1",-2,5,"媒体端点必须是loopback");
    c.url_address=ipv4?c.address:"[::1]";
    keys(ep["ports"],{"http","https","rtsp","video","control","audio"});
    const char* names[]={"http","https","rtsp","video","control","audio"}; int offsets[]={0,-5,21,9,10,11};
    for(int i=0;i<6;i++) require(number(ep["ports"],names[i],1,65535)==base+offsets[i],-2,5,"六路端口必须使用同base");
    c.unique_id=string(j,"client_unique_id",16); require(c.unique_id.size()==16 && oreach_gs_valid_hex(c.unique_id.c_str(),16,16),-2,6,"客户端唯一标识必须是16位hex");
    c.secret_namespace=string(j,"secret_namespace",256);
    require(c.secret_namespace.rfind("gamestream/v1/",0)==0 && c.secret_namespace.back()=='/' && c.secret_namespace.size()>15,-2,6,"安全存储命名空间无效");
    auto peer=c.secret_namespace.substr(14,c.secret_namespace.size()-15);
    require(peer!="local" && peer.find('/')==std::string::npos && peer.find('\\')==std::string::npos && peer!="." && peer!="..",-2,6,"peer命名空间无效");
    const auto& offer=j.at("offer");
    keys(offer,{"schema_version","media_id","session_id","generation","role","protocol","base_port","server_certificate_sha256","app","display","codecs","input","audio"}); version(offer);
    require(number(offer,"media_id",1,UINT64_MAX)==c.context.wire_media_id && number(offer,"generation",1,UINT64_MAX)==c.context.generation && string(offer,"session_id",256)==session,-6,2,"offer与上下文不一致");
    require(offer["role"]=="host" && offer["protocol"]=="gamestream" && number(offer,"base_port",6,65514)==base,-2,5,"offer协议或端口无效");
    c.fingerprint=string(offer,"server_certificate_sha256",64); require(c.fingerprint.size()==64,-2,6,"证书指纹长度无效");
    for(char ch:c.fingerprint) require((ch>='0'&&ch<='9')||(ch>='a'&&ch<='f'),-2,6,"证书指纹无效");
    keys(offer["app"],{"app_id","app_name"}); string(offer["app"],"app_name",512);
    if(!offer["app"]["app_id"].is_null()) number(offer["app"],"app_id",1,INT_MAX);
    keys(offer["display"],{"display_id","name","x","y","width","height","rotation_degrees","scale_milli","virtual_display","input_mappable"});
    keys(offer["input"],{"relative_mouse","absolute_mouse","mouse_buttons","scroll","raw_keyboard","text","touch","tap","drag","global_back","global_home","requires_accessibility"});
    for(auto& v:offer["input"]) require(v.is_boolean(),-2,13,"输入能力必须是布尔值"); c.input_caps=offer["input"];
    keys(offer["audio"],{"playback","system_capture","modes","sample_rates"});
    const auto& options=j.at("options"); keys(options,{"width","height","fps","bitrate_kbps","codec","bit_depth","hdr","audio","packet_size"});
    LiInitializeStreamConfiguration(&c.stream);
    c.stream.width=number(options,"width",1,32767); c.stream.height=number(options,"height",1,32767);
    require(c.stream.height%2==0,-2,9,"上游要求视频高度为偶数");
    c.stream.fps=number(options,"fps",1,240); c.stream.bitrate=number(options,"bitrate_kbps",1,INT_MAX);
    c.stream.packetSize=number(options,"packet_size",256,1024); require(c.stream.packetSize%16==0,-2,5,"媒体包必须16字节对齐");
    int depth=number(options,"bit_depth",8,8); require(depth==8,-2,9,"当前只协商8bit SDR");
    bool hdr=options["hdr"].get<bool>(); require(!hdr,-2,9,"当前只协商8bit SDR");
    auto codec=string(options,"codec",16),audio=string(options,"audio",16);
    if(codec=="h264") c.stream.supportedVideoFormats=VIDEO_FORMAT_H264;
    else if(codec=="hevc") c.stream.supportedVideoFormats=VIDEO_FORMAT_H265;
    else if(codec=="av1") c.stream.supportedVideoFormats=VIDEO_FORMAT_AV1_MAIN8;
    else throw Failure(-3,9,"视频格式未实现");
    bool supported=false; require(offer["codecs"].is_array(),-2,9,"codec能力无效");
    for(const auto& cap:offer["codecs"]) {
        keys(cap,{"codec","max_width","max_height","max_fps","bit_depths","hdr","hardware","implementation"});
        const bool advanced=codec=="hevc"||codec=="av1";
        const bool mode_matches=advanced
            ? cap["max_width"].get<uint32_t>()==(unsigned)c.stream.width && cap["max_height"].get<uint32_t>()==(unsigned)c.stream.height && cap["max_fps"].get<uint32_t>()==(unsigned)c.stream.fps && cap["hardware"].get<bool>()
            : cap["max_width"].get<uint32_t>()>=(unsigned)c.stream.width && cap["max_height"].get<uint32_t>()>=(unsigned)c.stream.height && cap["max_fps"].get<uint32_t>()>=(unsigned)c.stream.fps;
        if(cap["codec"]==codec && mode_matches && !cap["hdr"].get<bool>())
            for(const auto& bit:cap["bit_depths"]) if(bit==8) supported=true;
    }
    require(supported,-3,9,"流配置超出host codec能力");
    require(audio=="muted"||audio=="stereo"||audio=="surround51"||audio=="surround71",-3,12,"音频模式无效");
    if(audio!="muted") require(std::find(offer["audio"]["modes"].begin(),offer["audio"]["modes"].end(),Json(audio))!=offer["audio"]["modes"].end(),-3,12,"host不支持此音频模式");
    c.stream.audioConfiguration=audio=="surround51"?AUDIO_CONFIGURATION_51_SURROUND:audio=="surround71"?AUDIO_CONFIGURATION_71_SURROUND:AUDIO_CONFIGURATION_STEREO;
    c.stream.streamingRemotely=STREAM_CFG_REMOTE; c.stream.encryptionFlags=ENCFLG_ALL;
    c.stream.colorSpace=hdr?COLORSPACE_REC_2020:COLORSPACE_REC_709;
    c.stream.clientRefreshRateX100=c.stream.fps*100; c.config=j;
}
}
