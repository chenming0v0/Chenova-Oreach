// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "platform/common.h"
#include <algorithm>
namespace oreach::android_host {
void input_event(int kind,double x,double y,int action,std::string_view text){
  auto h=active_host();if(!h||!h->ready||h->interrupted)return;
  try {
    Env env(h->vm);auto method=h->method(env.get(),"input","(JJIDDI[B)Z");
    auto bytes=env->NewByteArray(text.size());require(bytes,-27,13,"Input text allocation failed");
    if(!text.empty())env->SetByteArrayRegion(bytes,0,text.size(),reinterpret_cast<const jbyte *>(text.data()));
    bool accepted=env->CallBooleanMethod(h->bridge,method,static_cast<jlong>(h->context.media_id),static_cast<jlong>(h->context.generation),kind,x,y,action,bytes);
    env->DeleteLocalRef(bytes);env.check();if(!accepted)h->report(-9,13,"Accessibility input rejected, unavailable, or outside captured content");
  }catch(...){h->report(-25,13,"Accessibility bridge failed");}
}
void release_input(){if(auto h=active_host();h&&h->bridge){try{h->bridge_void("releaseInput");}catch(...){h->report(-25,13,"Unable to release Android input");}}}
}
namespace platf {
struct input_raw_t {float x=640,y=360;};
struct ClientInput final:client_input_t {~ClientInput() override {oreach::android_host::release_input();}};
input_t input(){return input_t{new input_raw_t};}
void freeInput(input_raw_t *p){oreach::android_host::release_input();delete p;}
std::unique_ptr<client_input_t> allocate_client_input_context(input_t &){return std::make_unique<ClientInput>();}
void move_mouse(input_t &p,int dx,int dy){if(p){p->x=std::clamp(p->x+dx,0.f,1279.f);p->y=std::clamp(p->y+dy,0.f,719.f);oreach::android_host::input_event(1,p->x/1279.,p->y/719.);}}
void move_mouse(input_t &p,const touch_port_t &,int dx,int dy){move_mouse(p,dx,dy);}
void abs_mouse(input_t &p,const touch_port_t &,float x,float y){if(p){p->x=x;p->y=y;oreach::android_host::input_event(1,x/1279.,y/719.);}}
void button_mouse(input_t &,int button,bool release){if(button==1)oreach::android_host::input_event(2,0,0,release?0:1);else if(auto h=oreach::android_host::active_host())h->report(-3,13,"Only left-button touch emulation is supported");}
void scroll(input_t &,int distance){oreach::android_host::input_event(3,0,distance/120.);}
void hscroll(input_t &,int distance){oreach::android_host::input_event(3,distance/120.,0);}
void keyboard_update(input_t &,uint16_t key,bool release,uint8_t,bool){
  if(key==0x1b||key==0x5b){if(release)oreach::android_host::input_event(4,0,0,key);}
  else if(auto h=oreach::android_host::active_host())h->report(-3,13,"Arbitrary raw keyboard injection is unavailable");
}
void unicode(input_t &,const char *utf8,int size){if(size>0&&size<=1024)oreach::android_host::input_event(5,0,0,0,std::string_view(utf8,size));}
void touch_update(client_input_t *,const touch_port_t &,const touch_input_t &t){
  if(t.pointerId!=0){if(auto h=oreach::android_host::active_host())h->report(-3,13,"Only a single touch contact is supported");return;}
  oreach::android_host::input_event(6,t.x,t.y,t.eventType);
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
  // 上游把 pen/touch 共用一位；本移植不支持 pen/multitouch，默认客户端使用绝对鼠标手势。
  return 0;
}
}
