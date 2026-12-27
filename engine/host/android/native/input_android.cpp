// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "platform/common.h"
#include "oreach_input_features.h"
#include <algorithm>
namespace oreach::android_host {
void input_event(int kind,double x,double y,int action,std::string_view text,uint32_t pointer_id,int key_code,int modifiers,int flags,double pressure){
  auto h=active_host();if(!h||!h->ready||h->interrupted)return;
  try {
    Env env(h->vm);auto method=h->method(env.get(),"input","(JJIDDIJIIID[B)Z");
    auto bytes=env->NewByteArray(text.size());require(bytes,-27,13,"Input text allocation failed");
    if(!text.empty())env->SetByteArrayRegion(bytes,0,text.size(),reinterpret_cast<const jbyte *>(text.data()));
    bool accepted=env->CallBooleanMethod(h->bridge,method,static_cast<jlong>(h->context.media_id),static_cast<jlong>(h->context.generation),kind,x,y,action,static_cast<jlong>(pointer_id),key_code,modifiers,flags,pressure,bytes);
    env->DeleteLocalRef(bytes);env.check();if(!accepted)h->report(-9,13,"Android input rejected or unavailable");
  }catch(...){h->report(-25,13,"Android input bridge failed");}
}
void release_input(){if(auto h=active_host();h&&h->bridge){try{h->bridge_void("releaseInput");}catch(...){h->report(-25,13,"Unable to release Android input");}}}
}
namespace platf {
struct input_raw_t {float x=0,y=0,max_x=0,max_y=0;uint64_t revision=0;};
static bool geometry(input_raw_t &value) {
  auto h=oreach::android_host::active_host();if(!h||h->interrupted)return false;
  std::lock_guard lock(h->stream_mutex);
  if(!h->stream_accepted||h->stream_configuring)return false;
  const auto &config=h->accepted_stream;
  if(config.width<=1||config.height<=1)return false;
  if(value.revision!=config.revision) {
    value.max_x=static_cast<float>(config.width-1);value.max_y=static_cast<float>(config.height-1);
    value.x=value.max_x/2;value.y=value.max_y/2;value.revision=config.revision;
  }
  return true;
}
struct ClientInput final:client_input_t {~ClientInput() override {oreach::android_host::release_input();}};
input_t input(){return input_t{new input_raw_t};}
void freeInput(input_raw_t *p){oreach::android_host::release_input();delete p;}
std::unique_ptr<client_input_t> allocate_client_input_context(input_t &){return std::make_unique<ClientInput>();}
void move_mouse(input_t &p,int dx,int dy){if(p&&geometry(*p)){p->x=std::clamp(p->x+dx,0.f,p->max_x);p->y=std::clamp(p->y+dy,0.f,p->max_y);oreach::android_host::input_event(1,p->x/p->max_x,p->y/p->max_y);}}
void move_mouse(input_t &p,const touch_port_t &,int dx,int dy){move_mouse(p,dx,dy);}
void abs_mouse(input_t &p,const touch_port_t &,float x,float y){if(p&&geometry(*p)){p->x=std::clamp(x,0.f,p->max_x);p->y=std::clamp(y,0.f,p->max_y);oreach::android_host::input_event(1,p->x/p->max_x,p->y/p->max_y);}}
void button_mouse(input_t &,int button,bool release){oreach::android_host::input_event(2,0,0,release?0:1,{},0,button);}
void scroll(input_t &,int distance){oreach::android_host::input_event(3,0,distance/120.);}
void hscroll(input_t &,int distance){oreach::android_host::input_event(3,distance/120.,0);}
void keyboard_update(input_t &,uint16_t key,bool release,uint8_t flags,bool extended){
  // Sunshine 已按协议修饰位生成独立的修饰键事件；同时保留扩展键与规范化标志。
  oreach::android_host::input_event(4,0,0,release?0:1,{},0,key,0,(extended?1:0)|((flags&1)?2:0));
}
void unicode(input_t &,const char *utf8,int size){if(size>0&&size<=1024)oreach::android_host::input_event(5,0,0,0,std::string_view(utf8,size));}
void touch_update(client_input_t *,const touch_port_t &,const touch_input_t &t){
  oreach::android_host::input_event(6,t.x,t.y,t.eventType,{},t.pointerId,0,0,0,t.pressureOrDistance);
}
static void unsupported(){if(auto h=oreach::android_host::active_host())h->report(-3,13,"Android pen and gamepad injection are unavailable");}
void pen_update(client_input_t *,const touch_port_t &,const pen_input_t &){unsupported();}
int alloc_gamepad(input_t &,const gamepad_id_t &,const gamepad_arrival_t &,feedback_queue_t){return -1;}
int rebind_gamepad(input_t &,const gamepad_id_t &,feedback_queue_t){return -1;}
void free_gamepad(input_t &,int){unsupported();}
void gamepad_update(input_t &,int,const gamepad_state_t &){unsupported();}
void gamepad_touch(input_t &,const gamepad_touch_t &){unsupported();}
void gamepad_motion(input_t &,const gamepad_motion_t &){unsupported();}
void gamepad_battery(input_t &,const gamepad_battery_t &){unsupported();}
platform_caps::caps_t get_capabilities(){
  auto h=oreach::android_host::active_host();
  if(!h || !h->ready || h->interrupted)return 0;
  const auto &input=h->capabilities.at("input");
  return (input.at("touch").get<bool>()?platform_caps::pen_touch:0) |
    (input.at("absolute_mouse").get<bool>()?OREACH_TOUCH_CURSOR_FEATURE:0);
}
}
