// SPDX-License-Identifier: GPL-3.0-only
// 该窗口只消费 Win32 OS 消息；不提供通过 JSON 或测试端口直接修改结果的捷径。
#include <windows.h>
#include <filesystem>
#include <fstream>
#include <random>
#include <sstream>
#include <string>
#include <set>
#include <chrono>
static std::wstring nonce;
static std::filesystem::path evidence;
static HWND button,editor,label;
static HFONT font;
static unsigned clicks=0,ticks=0;
static std::set<unsigned> keys;
static std::set<unsigned> mouse_buttons;
static std::wstring text() { wchar_t data[1025]{};GetWindowTextW(editor,data,1025);return data; }
static std::string utf8(const std::wstring& s) {
    int count=WideCharToMultiByte(CP_UTF8,0,s.data(),int(s.size()),nullptr,0,nullptr,nullptr);
    std::string out(size_t(count),'\0');WideCharToMultiByte(CP_UTF8,0,s.data(),int(s.size()),out.data(),count,nullptr,nullptr);return out;
}
static std::string quote(const std::string& s) {
    std::string out="\"";for(unsigned char c:s) {if(c=='"'||c=='\\')out+='\\';if(c>=32)out+=char(c);}return out+'"';
}
static void save() {
    POINT cursor{};GetCursorPos(&cursor);
    std::ofstream f(evidence,std::ios::binary|std::ios::trunc);
    f<<"{\"kind\":\"os_input_observation\",\"nonce\":"<<quote(utf8(nonce))<<",\"ticks\":"<<ticks<<",\"button_clicks\":"<<clicks
      <<",\"text\":"<<quote(utf8(text()))<<",\"keys_down\":"<<keys.size()<<",\"buttons_down\":"<<mouse_buttons.size()
      <<",\"editor_focused\":"<<(GetFocus()==editor ? "true" : "false")
      <<",\"cursor_x\":"<<cursor.x<<",\"cursor_y\":"<<cursor.y<<"}\n";
}
static LRESULT CALLBACK proc(HWND window,UINT message,WPARAM w,LPARAM l) {
    switch(message) {
    case WM_CREATE:
        label=CreateWindowW(L"STATIC",nonce.c_str(),WS_CHILD|WS_VISIBLE,30,24,650,58,window,nullptr,nullptr,nullptr);
        button=CreateWindowW(L"BUTTON",L"Cloud input button",WS_CHILD|WS_VISIBLE|BS_PUSHBUTTON,30,105,260,52,window,reinterpret_cast<HMENU>(1),nullptr,nullptr);
        editor=CreateWindowW(L"EDIT",L"",WS_CHILD|WS_VISIBLE|WS_BORDER|ES_AUTOHSCROLL,30,180,650,56,window,reinterpret_cast<HMENU>(2),nullptr,nullptr);
        font=CreateFontW(28,0,0,0,FW_NORMAL,FALSE,FALSE,FALSE,DEFAULT_CHARSET,OUT_DEFAULT_PRECIS,CLIP_DEFAULT_PRECIS,DEFAULT_QUALITY,DEFAULT_PITCH,L"Segoe UI");
        for(HWND child : {button,editor,label})SendMessageW(child,WM_SETFONT,reinterpret_cast<WPARAM>(font),TRUE);
        SetTimer(window,1,33,nullptr);return 0;
    case WM_TIMER: {
        ++ticks;std::wstring title=nonce+L"  frame "+std::to_wstring(ticks)+L"  clicks "+std::to_wstring(clicks);
        SetWindowTextW(label,title.c_str());if(ticks%30==0)save();return 0;
    }
    case WM_COMMAND:
        if(LOWORD(w)==1 && HIWORD(w)==BN_CLICKED)++clicks;
        if(LOWORD(w)==1 || (LOWORD(w)==2 && HIWORD(w)==EN_CHANGE))save();return 0;
    case WM_DESTROY:save();DeleteObject(font);PostQuitMessage(0);return 0;
    }
    return DefWindowProcW(window,message,w,l);
}
int wmain(int argc,wchar_t** argv) {
    if(argc!=2)return 2;
    evidence=std::filesystem::absolute(argv[1]);
    std::random_device random;std::wostringstream id;id<<L"oreach-"<<std::hex<<random()<<random();nonce=id.str();
    WNDCLASSW wc{};wc.lpfnWndProc=proc;wc.hInstance=GetModuleHandleW(nullptr);wc.lpszClassName=L"OreachInputRoundtrip";
    wc.hbrBackground=reinterpret_cast<HBRUSH>(COLOR_WINDOW+1);wc.hCursor=LoadCursor(nullptr,IDC_ARROW);RegisterClassW(&wc);
    HWND window=CreateWindowW(wc.lpszClassName,L"Oreach OS input roundtrip",WS_OVERLAPPEDWINDOW|WS_VISIBLE,120,120,740,300,nullptr,nullptr,wc.hInstance,nullptr);
    if(!window)return 3;
    MSG msg;
    while(GetMessageW(&msg,nullptr,0,0)>0) {
        // 记录父窗口和子控件的真实消息，覆盖按键按住后断开的释放验证。
        if(msg.message==WM_KEYDOWN || msg.message==WM_SYSKEYDOWN)keys.insert(unsigned(msg.wParam));
        if(msg.message==WM_KEYUP || msg.message==WM_SYSKEYUP)keys.erase(unsigned(msg.wParam));
        if(msg.message==WM_LBUTTONDOWN)mouse_buttons.insert(1);
        if(msg.message==WM_LBUTTONUP)mouse_buttons.erase(1);
        if(msg.message==WM_RBUTTONDOWN)mouse_buttons.insert(3);
        if(msg.message==WM_RBUTTONUP)mouse_buttons.erase(3);
        TranslateMessage(&msg);DispatchMessageW(&msg);
    }
    return 0;
}
