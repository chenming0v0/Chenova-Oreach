// SPDX-License-Identifier: AGPL-3.0-only
#include "bridge.h"
namespace om {
static int signed_value(const Json& j,const char* name,int low,int high) {
    require(j.at(name).is_number_integer(),-2,13,"输入整数类型无效"); auto v=j.at(name).get<int64_t>(); require(v>=low&&v<=high,-2,13,"输入整数超界"); return (int)v;
}
static void norm(const Json& j,const char* name) { double v=j.at(name).get<double>(); require(std::isfinite(v)&&v>=0&&v<=1,-2,13,"输入归一化坐标无效"); }
static bool down(const Json& j) { auto a=string(j,"action",16); require(a=="down"||a=="up",-2,13,"按键动作无效"); return a=="down"; }
static int button(const Json& j) { auto b=string(j,"button",16); const char* names[]={"left","middle","right","x1","x2"}; for(int i=0;i<5;i++) if(b==names[i]) return i+1; throw Failure(-2,13,"鼠标按钮无效"); }
static int touch_action(const Json& j) { auto a=string(j,"action",16); const char* names[]={"hover","down","up","move","cancel","","hover_leave","cancel_all"}; for(int i=0;i<8;i++) if(a==names[i]&&i!=5) return i; throw Failure(-2,13,"触摸动作无效"); }
void validate_inputs(Client& c,const Json& request) {
    keys(request,{"schema_version","media_id","generation","events"}); version(request);
    require(number(request,"media_id",1,UINT64_MAX)==c.context.media_id && number(request,"generation",1,UINT64_MAX)==c.context.generation,-6,13,"输入会话或世代失效");
    const auto& events=request.at("events"); require(events.is_array() && !events.empty() && events.size()<=32,-2,13,"输入批次必须包含1到32项");
    for(const auto& e:events) {
        auto k=string(e,"kind",32); const char* cap=nullptr;
        if(k=="mouse_relative") { keys(e,{"kind","dx","dy"}); signed_value(e,"dx",-32768,32767); signed_value(e,"dy",-32768,32767); cap="relative_mouse"; }
        else if(k=="mouse_absolute" || k=="mouse_virtual") { keys(e,{"kind","x","y","reference_width","reference_height"}); norm(e,"x"); norm(e,"y"); number(e,"reference_width",1,32767); number(e,"reference_height",1,32767); cap="absolute_mouse"; }
        else if(k=="mouse_button") { keys(e,{"kind","button","action"}); button(e); down(e); cap="mouse_buttons"; }
        else if(k=="wheel") { keys(e,{"kind","horizontal","vertical"}); signed_value(e,"horizontal",-32768,32767); signed_value(e,"vertical",-32768,32767); cap="scroll"; }
        else if(k=="key") {
            keys(e,{"kind","virtual_key","action","modifiers","extended","non_normalized"}); auto key=number(e,"virtual_key",0,255); number(e,"modifiers",0,15); down(e);
            require(e["extended"].is_boolean() && e["non_normalized"].is_boolean(),-2,13,"键盘标志无效");
            require(c.input_caps["raw_keyboard"].get<bool>() || (key==0x1b && c.input_caps["global_back"].get<bool>()) || (key==0x5b && c.input_caps["global_home"].get<bool>()),-3,13,"host不支持此按键");
        } else if(k=="utf8_text") { keys(e,{"kind","text"}); string(e,"text",1024); cap="text"; }
        else if(k=="touch") {
            keys(e,{"kind","action","pointer_id","x","y","pressure","contact_major","contact_minor","rotation_degrees"}); touch_action(e); number(e,"pointer_id",0,UINT32_MAX);
            for(auto n:{"x","y","pressure","contact_major","contact_minor"}) norm(e,n);
            if(!e["rotation_degrees"].is_null()) number(e,"rotation_degrees",0,360);
            require((c.input_caps["touch"].get<bool>() && (LiGetHostFeatureFlags()&LI_FF_PEN_TOUCH_EVENTS)) || (c.input_caps["absolute_mouse"].get<bool>()&&c.input_caps["mouse_buttons"].get<bool>()),-3,13,"host不支持触摸或鼠标回退");
        } else if(k=="release_all") keys(e,{"kind"});
        else throw Failure(-2,13,"输入类型无效");
        if(cap) require(c.input_caps[cap].get<bool>(),-3,13,"host未声明对应输入能力");
    }
}
static void checked(int rc) { if(rc) throw Failure(rc==LI_ERR_UNSUPPORTED?-3:-25,13,"上游输入入队失败",rc); }
static void cursor_mode(Client& c, bool local) {
    if (c.local_cursor == local) return;
    if (LiGetHostFeatureFlags() & OREACH_LOCAL_CURSOR_FEATURE) checked(oreach_send_cursor_mode(local));
    c.local_cursor = local;
}
void release_inputs(Client& c) {
    int failure=0;
    for(size_t k=0;k<c.pressed_keys.size();k++) if(c.pressed_keys[k]) {
        int rc=LiSendKeyboardEvent2(k%256,KEY_ACTION_UP,(k>=256?MODIFIER_EXTENDED:0),c.pressed_keys[k]-1);
        if(!rc) c.pressed_keys[k]=0; else failure=rc;
    }
    for(int b=1;b<=5;b++) if(c.pressed_buttons[b]) { int rc=LiSendMouseButtonEvent(BUTTON_ACTION_RELEASE,b); if(!rc) c.pressed_buttons[b]=0; else failure=rc; }
    if(c.touched) { int rc=LiSendTouchEvent(LI_TOUCH_EVENT_CANCEL_ALL,0,0,0,0,0,0,LI_ROT_UNKNOWN); if(!rc) c.touched=false; else failure=rc; }
    c.fallback_touch=false; cursor_mode(c, false); checked(failure);
}
static void send(Client& c,const Json& e) {
    const auto k=e["kind"].get<std::string>();
    if (k == "mouse_relative") {
        cursor_mode(c, false);
        checked(LiSendMouseMoveEvent(e["dx"].get<short>(), e["dy"].get<short>()));
    } else if (k == "mouse_absolute" || k == "mouse_virtual") {
        cursor_mode(c, k == "mouse_virtual");
        int w = e["reference_width"], h = e["reference_height"];
        checked(LiSendMousePositionEvent(std::lround(e["x"].get<double>() * (w - 1)),
                                         std::lround(e["y"].get<double>() * (h - 1)), w, h));
    }
    else if(k=="mouse_button") { auto b=button(e); auto d=down(e); checked(LiSendMouseButtonEvent(d?BUTTON_ACTION_PRESS:BUTTON_ACTION_RELEASE,b)); c.pressed_buttons[b]=d; }
    else if(k=="wheel") { checked(LiSendHighResHScrollEvent(e["horizontal"].get<short>())); checked(LiSendHighResScrollEvent(e["vertical"].get<short>())); }
    else if(k=="key") {
        int key=e["virtual_key"],mods=e["modifiers"]; bool extended=e["extended"],d=down(e); int flags=e["non_normalized"].get<bool>()?1:0;
        checked(LiSendKeyboardEvent2(key,d?KEY_ACTION_DOWN:KEY_ACTION_UP,mods|(extended?0x10:0),flags)); c.pressed_keys[key+(extended?256:0)]=d?flags+1:0;
    } else if(k=="utf8_text") {
        auto text=e["text"].get<std::string>(); size_t pos=0;
        // 保持 UTF-8 字符边界，并给 ENet/加密/route 封套留下空间。
        while(pos<text.size()) { size_t n=std::min<size_t>(128,text.size()-pos); while(pos+n<text.size() && ((uint8_t)text[pos+n]&0xc0)==0x80) --n; checked(LiSendUtf8TextEvent(text.data()+pos,(unsigned)n)); pos+=n; }
    } else if(k=="touch") {
        cursor_mode(c, false);
        int action=touch_action(e); uint32_t id=e["pointer_id"]; float x=e["x"],y=e["y"];
        if(c.input_caps["touch"].get<bool>() && (LiGetHostFeatureFlags()&LI_FF_PEN_TOUCH_EVENTS)) {
            checked(LiSendTouchEvent(action,id,x,y,e["pressure"],e["contact_major"],e["contact_minor"],e["rotation_degrees"].is_null()?LI_ROT_UNKNOWN:e["rotation_degrees"].get<uint16_t>())); c.touched=action!=LI_TOUCH_EVENT_CANCEL_ALL;
        } else {
            if(c.fallback_touch && id!=c.fallback_pointer && action!=7) return;
            if(action!=4 && action!=7 && action!=6) checked(LiSendMousePositionEvent(std::lround(x*(c.stream.width-1)),std::lround(y*(c.stream.height-1)),c.stream.width,c.stream.height));
            if(action==1 && !c.fallback_touch) { checked(LiSendMouseButtonEvent(BUTTON_ACTION_PRESS,1)); c.pressed_buttons[1]=1; c.fallback_pointer=id; c.fallback_touch=true; }
            if((action==2||action==4||action==7)&&c.fallback_touch) { checked(LiSendMouseButtonEvent(BUTTON_ACTION_RELEASE,1)); c.pressed_buttons[1]=0; c.fallback_touch=false; }
        }
    } else if(k=="release_all") release_inputs(c);
}
void input_loop(Client* c) {
    try {
        for(;;) {
            Json batch;
            { std::unique_lock<std::mutex> lock(c->queue_mutex); c->queue_wake.wait_for(lock,std::chrono::milliseconds(100),[&]{return c->input_stop||c->cancelled||c->idr||!c->input_queue.empty();});
              if(c->input_stop||c->cancelled) break;
              if(!c->input_queue.empty()) { batch=std::move(c->input_queue.front()); c->input_queue.pop_front(); c->queued_events-=batch.size(); }
            }
            if(c->idr.exchange(false)) LiRequestIdrFrame();
            for(auto& e:batch) send(*c,e);
            poll_video(*c);
        }
    } catch(const Failure& e) { emit_error(*c,e.code,13,e.detail.c_str(),e.upstream); interrupt(*c); }
    catch(...) { emit_error(*c,-25,13,"输入工作线程失败"); interrupt(*c); }
    try { release_inputs(*c); } catch(const Failure& e) { emit_error(*c,e.code,13,e.detail.c_str(),e.upstream); }
}
void start_inputs(Client& c) { c.input_stop=false; c.input_thread=std::thread(input_loop,&c); }
void stop_inputs(Client& c) {
    c.input_stop=true; c.queue_wake.notify_all(); if(c.input_thread.joinable()) c.input_thread.join();
    std::lock_guard<std::mutex> lock(c.queue_mutex); c.input_queue.clear(); c.queued_events=0;
}
}
