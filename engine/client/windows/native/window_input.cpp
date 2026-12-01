// SPDX-License-Identifier: GPL-3.0-only
#include "window_input.h"
#include <algorithm>
#include <cmath>
namespace oreach::windows {
void WindowInput::configure(bool enabled, oreach_windows_input_v1 callback, void* userdata) {
    enabled_ = enabled; callback_ = callback; userdata_ = userdata;
}
void WindowInput::send(const std::string& event) {
    if (!callback_) return;
    std::string json = "{\"schema_version\":1,\"media_id\":" + std::to_string(events_.context.media_id) +
        ",\"generation\":" + std::to_string(events_.context.generation) + ",\"events\":[" + event + "]}";
    auto b = header<oreach_media_bytes_v1>(); b.data = reinterpret_cast<const uint8_t*>(json.data()); b.len = json.size();
    int rc = callback_(userdata_, &b, nullptr);
    if (rc != 0) throw Failure(rc, 13, "Input dispatch failed");
}
void WindowInput::release() {
    bool pressed = std::any_of(keys_.begin(), keys_.end(), [](bool b){ return b; }) ||
                   std::any_of(buttons_.begin(), buttons_.end(), [](bool b){ return b; });
    if (pressed) send("{\"kind\":\"release_all\"}");
    keys_.fill(false); buttons_.fill(false);
}
void WindowInput::handle(const SDL_Event& e, WindowSurface& renderer, int vw, int vh) {
    Uint32 id = SDL_GetWindowID(renderer.window());
    if (e.type == SDL_WINDOWEVENT && e.window.windowID == id) {
        if (e.window.event == SDL_WINDOWEVENT_FOCUS_GAINED) focused_ = true;
        if (e.window.event == SDL_WINDOWEVENT_FOCUS_LOST) { release(); focused_ = false; }
        if (e.window.event == SDL_WINDOWEVENT_CLOSE) events_.emit(OREACH_MEDIA_EVENT_STOP_REQUESTED, 0, 0, 0, "\"surface_lost\"");
    }
    if (!enabled_ || !focused_) return;
    if ((e.type == SDL_KEYDOWN || e.type == SDL_KEYUP) && e.key.windowID == id) {
        if (e.key.repeat) return;
        SDL_Keycode key = e.key.keysym.sym;
        unsigned vk = 0; bool extended = false;
        if (key >= SDLK_a && key <= SDLK_z) vk = 'A' + unsigned(key - SDLK_a);
        else if (key >= SDLK_0 && key <= SDLK_9) vk = unsigned(key);
        else if (key >= SDLK_F1 && key <= SDLK_F12) vk = VK_F1 + unsigned(key - SDLK_F1);
        else switch (key) {
            case SDLK_RETURN: vk=VK_RETURN; break; case SDLK_KP_ENTER: vk=VK_RETURN; extended=true; break;
            case SDLK_ESCAPE: vk=VK_ESCAPE; break; case SDLK_BACKSPACE: vk=VK_BACK; break;
            case SDLK_TAB: vk=VK_TAB; break; case SDLK_SPACE: vk=VK_SPACE; break;
            case SDLK_LSHIFT: vk=VK_LSHIFT; break; case SDLK_RSHIFT: vk=VK_RSHIFT; break;
            case SDLK_LCTRL: vk=VK_LCONTROL; break; case SDLK_RCTRL: vk=VK_RCONTROL; extended=true; break;
            case SDLK_LALT: vk=VK_LMENU; break; case SDLK_RALT: vk=VK_RMENU; extended=true; break;
            case SDLK_LGUI: vk=VK_LWIN; extended=true; break; case SDLK_RGUI: vk=VK_RWIN; extended=true; break;
            case SDLK_LEFT: vk=VK_LEFT; extended=true; break; case SDLK_RIGHT: vk=VK_RIGHT; extended=true; break;
            case SDLK_UP: vk=VK_UP; extended=true; break; case SDLK_DOWN: vk=VK_DOWN; extended=true; break;
            case SDLK_HOME: vk=VK_HOME; extended=true; break; case SDLK_END: vk=VK_END; extended=true; break;
            case SDLK_PAGEUP: vk=VK_PRIOR; extended=true; break; case SDLK_PAGEDOWN: vk=VK_NEXT; extended=true; break;
            case SDLK_INSERT: vk=VK_INSERT; extended=true; break; case SDLK_DELETE: vk=VK_DELETE; extended=true; break;
            case SDLK_CAPSLOCK: vk=VK_CAPITAL; break; case SDLK_NUMLOCKCLEAR: vk=VK_NUMLOCK; extended=true; break;
            case SDLK_PRINTSCREEN: vk=VK_SNAPSHOT; extended=true; break; case SDLK_PAUSE: vk=VK_PAUSE; break;
            case SDLK_MINUS: vk=VK_OEM_MINUS; break; case SDLK_EQUALS: vk=VK_OEM_PLUS; break;
            case SDLK_LEFTBRACKET: vk=VK_OEM_4; break; case SDLK_RIGHTBRACKET: vk=VK_OEM_6; break;
            case SDLK_BACKSLASH: vk=VK_OEM_5; break; case SDLK_SEMICOLON: vk=VK_OEM_1; break;
            case SDLK_QUOTE: vk=VK_OEM_7; break; case SDLK_BACKQUOTE: vk=VK_OEM_3; break;
            case SDLK_COMMA: vk=VK_OEM_COMMA; break; case SDLK_PERIOD: vk=VK_OEM_PERIOD; break;
            case SDLK_SLASH: vk=VK_OEM_2; break;
            case SDLK_KP_PLUS: vk=VK_ADD; break; case SDLK_KP_MINUS: vk=VK_SUBTRACT; break;
            case SDLK_KP_MULTIPLY: vk=VK_MULTIPLY; break; case SDLK_KP_DIVIDE: vk=VK_DIVIDE; extended=true; break;
            case SDLK_KP_PERIOD: vk=VK_DECIMAL; break; case SDLK_APPLICATION: vk=VK_APPS; extended=true; break;
            default: if (key >= SDLK_KP_1 && key <= SDLK_KP_9) vk=VK_NUMPAD1+unsigned(key-SDLK_KP_1);
                     else if (key == SDLK_KP_0) vk=VK_NUMPAD0; break;
        }
        if (!vk) return;
        unsigned mods = ((e.key.keysym.mod & KMOD_SHIFT)?1:0) | ((e.key.keysym.mod & KMOD_CTRL)?2:0) |
                        ((e.key.keysym.mod & KMOD_ALT)?4:0) | ((e.key.keysym.mod & KMOD_GUI)?8:0);
        send("{\"kind\":\"key\",\"virtual_key\":"+std::to_string(vk)+",\"action\":"+quote(e.type==SDL_KEYDOWN?"down":"up")+
             ",\"modifiers\":"+std::to_string(mods)+",\"extended\":"+(extended?"true":"false")+",\"non_normalized\":false}");
        keys_[vk] = e.type == SDL_KEYDOWN;
    } else if (e.type == SDL_MOUSEMOTION && e.motion.windowID == id) {
        SDL_Rect rect = renderer.rectangle(); int ww=0, wh=0; SDL_GetWindowSize(renderer.window(), &ww, &wh);
        int ow=0, oh=0; SDL_GetWindowSizeInPixels(renderer.window(), &ow, &oh);
        if (rect.w <= 1 || rect.h <= 1 || ww <= 0 || wh <= 0) return;
        double px = double(e.motion.x)*ow/ww, py=double(e.motion.y)*oh/wh;
        double x=std::clamp((px-rect.x)/(rect.w-1),0.0,1.0), y=std::clamp((py-rect.y)/(rect.h-1),0.0,1.0);
        send("{\"kind\":\"mouse_absolute\",\"x\":"+std::to_string(x)+",\"y\":"+std::to_string(y)+
             ",\"reference_width\":"+std::to_string(vw)+",\"reference_height\":"+std::to_string(vh)+"}");
    } else if ((e.type==SDL_MOUSEBUTTONDOWN || e.type==SDL_MOUSEBUTTONUP) && e.button.windowID==id) {
        static const char* names[]{"", "left", "middle", "right", "x1", "x2"};
        unsigned b=e.button.button; if(b<1 || b>5) return;
        send("{\"kind\":\"mouse_button\",\"button\":"+quote(names[b])+",\"action\":"+quote(e.type==SDL_MOUSEBUTTONDOWN?"down":"up")+"}");
        buttons_[b]=e.type==SDL_MOUSEBUTTONDOWN;
    } else if (e.type==SDL_MOUSEWHEEL && e.wheel.windowID==id) {
        int sign=e.wheel.direction==SDL_MOUSEWHEEL_FLIPPED?-1:1;
        int h=std::clamp(int(std::lround(e.wheel.preciseX*120*sign)),-32768,32767);
        int v=std::clamp(int(std::lround(e.wheel.preciseY*120*sign)),-32768,32767);
        send("{\"kind\":\"wheel\",\"horizontal\":"+std::to_string(h)+",\"vertical\":"+std::to_string(v)+"}");
    }
    // 原始键盘模式不消费 SDL_TEXTINPUT；IME 文本由 Kotlin 的专用文本模式发送。
}
}
