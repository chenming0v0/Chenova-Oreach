// SPDX-License-Identifier: GPL-3.0-only
// 该窗口只消费 Win32 OS 消息；不提供通过 JSON 或测试端口直接修改结果的捷径。
#include <windows.h>
#include <filesystem>
#include <fstream>
#include <random>
#include <sstream>
#include <string>
#include <set>
static std::wstring nonce;
static std::filesystem::path evidence;
static HWND button,editor,label;
static HFONT font,button_font;
static int font_pixels=64,font_em=0,line_height=0,x_height=0;
static wchar_t font_face[LF_FACESIZE]{};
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
static void arrange(HWND window) {
    if(!label || !editor || !button)return;
    RECT client{};GetClientRect(window,&client);
    const int line=line_height+8,width=client.right-40;
    MoveWindow(label,20,8,width,line,TRUE);
    MoveWindow(editor,20,16+line,width,line,TRUE);
    MoveWindow(button,20,24+2*line,500,36,TRUE);
}
static void region(std::ostream& out,HWND control,const std::wstring& value,bool edit) {
    RECT client{};POINT origin{};GetClientRect(control,&client);ClientToScreen(control,&origin);
    HDC dc=GetDC(control);HGDIOBJ previous=SelectObject(dc,font);
    SIZE extent{};GetTextExtentPoint32W(dc,value.c_str(),int(value.size()),&extent);
    SelectObject(dc,previous);ReleaseDC(control,dc);
    int first=0,right_margin=0;
    if(edit) {
        const LRESULT position=SendMessageW(control,EM_POSFROMCHAR,0,0);
        first=short(LOWORD(position));
        right_margin=HIWORD(SendMessageW(control,EM_GETMARGINS,0,0));
    }
    out<<"{\"client\":{\"left\":"<<origin.x<<",\"top\":"<<origin.y
       <<",\"width\":"<<client.right<<",\"height\":"<<client.bottom<<"},\"text_width\":"<<extent.cx
       <<",\"line_height\":"<<line_height<<",\"first_char_x\":"<<first<<",\"right_margin\":"<<right_margin<<"}";
}
static void save() {
    POINT cursor{};GetCursorPos(&cursor);
    std::ofstream f(evidence,std::ios::binary|std::ios::trunc);
    f<<"{\"kind\":\"os_input_observation\",\"nonce\":"<<quote(utf8(nonce))<<",\"ticks\":"<<ticks<<",\"button_clicks\":"<<clicks
      <<",\"text\":"<<quote(utf8(text()))<<",\"keys_down\":"<<keys.size()<<",\"buttons_down\":"<<mouse_buttons.size()
      <<",\"editor_focused\":"<<(GetFocus()==editor ? "true" : "false")
      <<",\"cursor_x\":"<<cursor.x<<",\"cursor_y\":"<<cursor.y
      <<",\"presentation\":{\"font_em_pixels\":"<<font_em<<",\"font_face\":"<<quote(utf8(font_face))<<",\"x_height\":"<<x_height
      <<",\"nonce\":";
    region(f,label,nonce,false);f<<",\"input\":";region(f,editor,text(),true);f<<"}}\n";
}
static LRESULT CALLBACK proc(HWND window,UINT message,WPARAM w,LPARAM l) {
    switch(message) {
    case WM_CREATE: {
        label=CreateWindowW(L"STATIC",nonce.c_str(),WS_CHILD|WS_VISIBLE|SS_LEFTNOWORDWRAP,0,0,0,0,window,reinterpret_cast<HMENU>(3),nullptr,nullptr);
        button=CreateWindowW(L"BUTTON",L"Cloud input button",WS_CHILD|WS_VISIBLE|BS_PUSHBUTTON,0,0,0,0,window,reinterpret_cast<HMENU>(1),nullptr,nullptr);
        editor=CreateWindowW(L"EDIT",L"",WS_CHILD|WS_VISIBLE|WS_BORDER|ES_AUTOHSCROLL,0,0,0,0,window,reinterpret_cast<HMENU>(2),nullptr,nullptr);
        // 负高度指定真实字形 em，避免正高度把内部行距计入字号。
        font=CreateFontW(-font_pixels,0,0,0,FW_NORMAL,FALSE,FALSE,FALSE,DEFAULT_CHARSET,OUT_DEFAULT_PRECIS,CLIP_DEFAULT_PRECIS,DEFAULT_QUALITY,DEFAULT_PITCH,L"Segoe UI");
        button_font=CreateFontW(-20,0,0,0,FW_NORMAL,FALSE,FALSE,FALSE,DEFAULT_CHARSET,OUT_DEFAULT_PRECIS,CLIP_DEFAULT_PRECIS,DEFAULT_QUALITY,DEFAULT_PITCH,L"Segoe UI");
        for(HWND child : {editor,label})SendMessageW(child,WM_SETFONT,reinterpret_cast<WPARAM>(font),TRUE);
        SendMessageW(button,WM_SETFONT,reinterpret_cast<WPARAM>(button_font),TRUE);
        HDC dc=GetDC(window);HGDIOBJ previous=SelectObject(dc,font);TEXTMETRICW metrics{};
        GetTextMetricsW(dc,&metrics);line_height=metrics.tmHeight;font_em=metrics.tmHeight-metrics.tmInternalLeading;
        GetTextFaceW(dc,LF_FACESIZE,font_face);
        MAT2 matrix{};matrix.eM11.value=matrix.eM22.value=1;GLYPHMETRICS glyph{};
        if(GetGlyphOutlineW(dc,L'x',GGO_METRICS,&glyph,0,nullptr,&matrix)!=GDI_ERROR)x_height=int(glyph.gmBlackBoxY);
        SelectObject(dc,previous);ReleaseDC(window,dc);
        arrange(window);SetTimer(window,1,33,nullptr);return 0;
    }
    case WM_SIZE:arrange(window);return 0;
    case WM_TIMER: {
        // 随机 nonce 保持完整单行；动态计数只更新真实按钮，仍产生远端画面变化。
        ++ticks;std::wstring status=L"Cloud input button  frame "+std::to_wstring(ticks)+L"  clicks "+std::to_wstring(clicks);
        SetWindowTextW(button,status.c_str());if(ticks%30==0)save();return 0;
    }
    case WM_COMMAND:
        if(LOWORD(w)==1 && HIWORD(w)==BN_CLICKED)++clicks;
        if(LOWORD(w)==1 || (LOWORD(w)==2 && HIWORD(w)==EN_CHANGE))save();return 0;
    case WM_DESTROY:save();DeleteObject(font);DeleteObject(button_font);PostQuitMessage(0);return 0;
    }
    return DefWindowProcW(window,message,w,l);
}
int wmain(int argc,wchar_t** argv) {
    if(argc!=2 && argc!=3)return 2;
    if(argc==3)font_pixels=std::stoi(argv[2]);
    evidence=std::filesystem::absolute(argv[1]);
    SetProcessDPIAware();
    std::random_device random;std::wostringstream id;id<<L"oreach-"<<std::hex<<random()<<random();nonce=id.str();
    WNDCLASSW wc{};wc.lpfnWndProc=proc;wc.hInstance=GetModuleHandleW(nullptr);wc.lpszClassName=L"OreachInputRoundtrip";
    wc.hbrBackground=reinterpret_cast<HBRUSH>(COLOR_WINDOW+1);wc.hCursor=LoadCursor(nullptr,IDC_ARROW);RegisterClassW(&wc);
    // live 专用无装饰窗口：客户区就是布局要求的真实像素面积。
    HWND window=CreateWindowW(wc.lpszClassName,L"Oreach OS input roundtrip",WS_POPUP|WS_VISIBLE,12,12,1000,272,nullptr,nullptr,wc.hInstance,nullptr);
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
