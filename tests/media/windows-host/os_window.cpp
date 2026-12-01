// SPDX-License-Identifier: AGPL-3.0-only
#define UNICODE
#define _UNICODE
#include <windows.h>
#include <windowsx.h>
#include <bcrypt.h>
#include <shellapi.h>
#include <algorithm>
#include <array>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <sstream>
#include <string>

namespace {
std::filesystem::path evidence_path;
std::wstring nonce;
std::wstring text;
std::uint64_t frame = 0, clicks = 0, moves = 0, downs = 0, ups = 0, chars = 0;
int vertical_wheel = 0, horizontal_wheel = 0, last_x = 0, last_y = 0;
bool focus_text = false, button_down = false, shift_pressed = false;
std::uint64_t char_units = 0;
struct KeyMessage { UINT message; WPARAM code; LPARAM flags; };
std::array<KeyMessage, 128> key_messages {};
std::size_t message_count = 0;
bool trace_truncated = false;
HWND window = nullptr;
RECT button_rect {40, 160, 300, 220};
RECT text_rect {40, 250, 900, 320};

std::string utf8(const std::wstring &value) {
  if (value.empty()) return {};
  const int count = WideCharToMultiByte(CP_UTF8, 0, value.data(), static_cast<int>(value.size()), nullptr, 0, nullptr, nullptr);
  std::string output(count, '\0');
  WideCharToMultiByte(CP_UTF8, 0, value.data(), static_cast<int>(value.size()), output.data(), count, nullptr, nullptr);
  return output;
}
std::string json_string(const std::wstring &value) {
  std::ostringstream output;
  output << '"';
  for (unsigned char c : utf8(value)) {
    if (c == '"' || c == '\\') output << '\\' << c;
    else if (c < 0x20) output << "\\u" << std::hex << std::setw(4) << std::setfill('0') << static_cast<int>(c) << std::dec;
    else output << c;
  }
  return output.str() + '"';
}
void rectangle(std::ostream &output, const RECT &rect) {
  POINT top {rect.left, rect.top}, bottom {rect.right, rect.bottom};
  ClientToScreen(window, &top);
  ClientToScreen(window, &bottom);
  output << "{\"left\":" << top.x << ",\"top\":" << top.y
         << ",\"right\":" << bottom.x << ",\"bottom\":" << bottom.y << '}';
}
void record_key_message(UINT message, WPARAM code, LPARAM flags) {
  if (message_count < key_messages.size()) key_messages[message_count++] = {message, code, flags};
  else trace_truncated = true;
}
// 证据快照由消息循环写入；没有从客户端请求填充 observed 的入口。
void snapshot() {
  const auto temporary = evidence_path.wstring() + L".next";
  std::ofstream output(std::filesystem::path(temporary), std::ios::binary | std::ios::trunc);
  output << "{\"schema_version\":1,\"pid\":" << GetCurrentProcessId()
         << ",\"hwnd\":" << reinterpret_cast<std::uintptr_t>(window)
         << ",\"nonce\":" << json_string(nonce) << ",\"frame\":" << frame
         << ",\"clicks\":" << clicks << ",\"mouse_moves\":" << moves
         << ",\"key_down\":" << downs << ",\"key_up\":" << ups
         << ",\"char_events\":" << chars << ",\"char_units\":" << char_units
         << ",\"text\":" << json_string(text)
         << std::boolalpha
         << ",\"focused\":" << (GetFocus() == window && GetForegroundWindow() == window)
         << ",\"editor_focused\":" << (focus_text && GetFocus() == window && GetForegroundWindow() == window)
         << ",\"foreground_hwnd\":" << reinterpret_cast<std::uintptr_t>(GetForegroundWindow())
         << ",\"buttons_down\":" << static_cast<int>(button_down)
         << ",\"shift_pressed\":" << shift_pressed
         << ",\"wheel_vertical\":" << vertical_wheel << ",\"wheel_horizontal\":" << horizontal_wheel
         << ",\"last_mouse_x\":" << last_x << ",\"last_mouse_y\":" << last_y
         << ",\"button_screen_rect\":";
  rectangle(output, button_rect);
  output << ",\"text_screen_rect\":";
  rectangle(output, text_rect);
  output << ",\"trace_truncated\":" << trace_truncated << ",\"keyboard_messages\":[";
  for (std::size_t i = 0; i < message_count; ++i) {
    const auto &entry = key_messages[i];
    if (i) output << ',';
    output << "{\"message\":" << entry.message << ",\"wparam\":" << entry.code
           << ",\"lparam\":" << static_cast<std::uint32_t>(entry.flags)
           << ",\"repeat\":" << LOWORD(entry.flags) << '}';
  }
  output << "]}\n";
  output.close();
  MoveFileExW(temporary.c_str(), evidence_path.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH);
}
void paint(HWND hwnd) {
  PAINTSTRUCT ps;
  HDC dc = BeginPaint(hwnd, &ps);
  RECT bounds;
  GetClientRect(hwnd, &bounds);
  auto brush = CreateSolidBrush(RGB(12, 22, 42));
  FillRect(dc, &bounds, brush);
  DeleteObject(brush);
  SetBkMode(dc, TRANSPARENT);
  SetTextColor(dc, RGB(245, 248, 255));
  auto font = CreateFontW(-28, 0, 0, 0, FW_MEDIUM, FALSE, FALSE, FALSE, DEFAULT_CHARSET,
                          OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
  auto old = SelectObject(dc, font);
  auto label = L"Oreach OS evidence · " + nonce;
  TextOutW(dc, 40, 35, label.c_str(), static_cast<int>(label.size()));
  label = L"Frame " + std::to_wstring(frame) + L" | clicks " + std::to_wstring(clicks)
          + L" | down/up " + std::to_wstring(downs) + L"/" + std::to_wstring(ups);
  TextOutW(dc, 40, 90, label.c_str(), static_cast<int>(label.size()));
  brush = CreateSolidBrush(RGB(30, 145, 130));
  FillRect(dc, &button_rect, brush); DeleteObject(brush);
  const wchar_t *button = L"Click through Moonlight";
  TextOutW(dc, 50, 175, button, lstrlenW(button));
  brush = CreateSolidBrush(focus_text ? RGB(48, 65, 95) : RGB(32, 43, 65));
  FillRect(dc, &text_rect, brush); DeleteObject(brush);
  label = text.empty() ? L"Click here, then send Unicode text" : text;
  TextOutW(dc, 50, 265, label.c_str(), static_cast<int>(label.size()));
  // 帧号色块随真实 WM_TIMER 改变，供远端截图检查画面确实在更新。
  for (int bit = 0; bit < 16; ++bit) {
    RECT cell {40 + bit * 48, 380, 80 + bit * 48, 440};
    brush = CreateSolidBrush((frame & (1ULL << bit)) ? RGB(245, 200, 70) : RGB(60, 90, 200));
    FillRect(dc, &cell, brush); DeleteObject(brush);
  }
  SelectObject(dc, old); DeleteObject(font);
  EndPaint(hwnd, &ps);
}
LRESULT CALLBACK procedure(HWND hwnd, UINT message, WPARAM wp, LPARAM lp) {
  switch (message) {
    case WM_CREATE: SetTimer(hwnd, 1, 33, nullptr); return 0;
    case WM_TIMER: ++frame; snapshot(); InvalidateRect(hwnd, nullptr, FALSE); return 0;
    case WM_PAINT: paint(hwnd); return 0;
    case WM_MOUSEMOVE: ++moves; last_x = GET_X_LPARAM(lp); last_y = GET_Y_LPARAM(lp); return 0;
    case WM_LBUTTONDOWN: {
      button_down = true;
      POINT point {GET_X_LPARAM(lp), GET_Y_LPARAM(lp)};
      focus_text = PtInRect(&text_rect, point);
      SetFocus(hwnd);
      if (PtInRect(&button_rect, point)) ++clicks;
      snapshot(); InvalidateRect(hwnd, nullptr, FALSE); return 0;
    }
    case WM_LBUTTONUP: button_down = false; snapshot(); return 0;
    case WM_MOUSEWHEEL: vertical_wheel += GET_WHEEL_DELTA_WPARAM(wp); snapshot(); return 0;
    case WM_MOUSEHWHEEL: horizontal_wheel += GET_WHEEL_DELTA_WPARAM(wp); snapshot(); return 0;
    case WM_KEYDOWN:
    case WM_KEYUP:
      record_key_message(message, wp, lp);
      if (message == WM_KEYDOWN) ++downs; else ++ups;
      if (wp == VK_SHIFT || wp == VK_LSHIFT || wp == VK_RSHIFT) shift_pressed = message == WM_KEYDOWN;
      snapshot(); return 0;
    case WM_CHAR:
      record_key_message(message, wp, lp);
      ++chars;
      char_units += LOWORD(lp);
      // Windows 可合并连续相同字符；低16位记录本条消息应处理的次数。
      if (focus_text) {
        for (unsigned repeat = 0; repeat < LOWORD(lp); ++repeat) {
          if (wp == VK_BACK && !text.empty()) text.pop_back();
          else if (wp >= 32 && text.size() < 2048) text.push_back(static_cast<wchar_t>(wp));
        }
      }
      snapshot(); InvalidateRect(hwnd, nullptr, FALSE); return 0;
    case WM_CLOSE: DestroyWindow(hwnd); return 0;
    case WM_DESTROY: KillTimer(hwnd, 1); snapshot(); PostQuitMessage(0); return 0;
    default: return DefWindowProcW(hwnd, message, wp, lp);
  }
}
}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int show) {
  int argc = 0;
  auto argv = CommandLineToArgvW(GetCommandLineW(), &argc);
  if (!argv || argc != 2) { if (argv) LocalFree(argv); return 2; }
  evidence_path = argv[1];
  LocalFree(argv);
  if (!evidence_path.is_absolute()) return 3;
  std::array<unsigned char, 16> random {};
  if (BCryptGenRandom(nullptr, random.data(), static_cast<ULONG>(random.size()), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0) return 4;
  std::wostringstream value;
  for (auto byte : random) value << std::hex << std::setw(2) << std::setfill(L'0') << static_cast<unsigned>(byte);
  nonce = value.str();
  SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
  WNDCLASSW cls {};
  cls.hInstance = instance; cls.lpfnWndProc = procedure; cls.lpszClassName = L"OreachHostEvidenceV1";
  cls.hCursor = LoadCursorW(nullptr, IDC_ARROW);
  if (!RegisterClassW(&cls)) return 5;
  const int screen_width = GetSystemMetrics(SM_CXSCREEN);
  const int screen_height = GetSystemMetrics(SM_CYSCREEN);
  if (screen_width < 940 || screen_height < 530) return 6;
  const int window_width = std::min(1000, screen_width - 24);
  const int window_height = std::min(650, screen_height - 24);
  window = CreateWindowExW(0, cls.lpszClassName, L"Oreach · Windows OS input evidence", WS_OVERLAPPEDWINDOW,
                           12, 12, window_width, window_height, nullptr, nullptr, instance, nullptr);
  if (!window) return 7;
  ShowWindow(window, show); SetForegroundWindow(window); UpdateWindow(window);
  MSG message;
  while (GetMessageW(&message, nullptr, 0, 0) > 0) { TranslateMessage(&message); DispatchMessageW(&message); }
  return 0;
}
