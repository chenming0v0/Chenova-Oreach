// SPDX-License-Identifier: AGPL-3.0-only
#include "session.h"
#include <iostream>
#include <sstream>
namespace {
UINT number(const wchar_t* s) {
    wchar_t* end = nullptr; unsigned long value = wcstoul(s, &end, 10);
    vd::require(*s && !*end && value <= 10000, "invalid_number"); return static_cast<UINT>(value);
}
void emit(const std::string& text) { std::cout << text << std::endl; }
void error(const vd::Error& e) {
    emit("{\"schema_version\":1,\"state\":\"failed\",\"stage\":" + vd::json(std::string(e.what())) +
         ",\"win32_code\":" + std::to_string(e.code) + '}');
}
}
int wmain(int argc, wchar_t** argv) {
    try {
        vd::normal_desktop();
        vd::require(argc >= 2, "usage_list_modes_lease_super_recover");
        std::wstring command = argv[1];
        if (command == L"list" && argc == 2) { emit("{\"schema_version\":1,\"displays\":" + vd::list_json() + '}'); return 0; }
        if (command == L"modes" && argc == 3) { emit(vd::modes_json(argv[2])); return 0; }
        if (command == L"recover" && argc == 3) { vd::Session::recover(argv[2]); emit("{\"state\":\"restored\"}"); return 0; }
        const bool super_screen = command == L"super";
        vd::require((command == L"lease" || super_screen) && argc == 6, "usage_lease_or_super_state_width_height_hz");
        UINT w = number(argv[3]), h = number(argv[4]), hz = number(argv[5]);
        vd::Session session(argv[2]); session.start(w, h, hz, super_screen); emit(session.status());
        std::string line;
        while (std::getline(std::cin, line)) {
            try {
                if (line == "stop") break;
                if (line == "status") { emit(session.status()); continue; }
                if (line == "modes") { emit(vd::modes_json(session.output())); continue; }
                std::istringstream in(line); std::string op, extra;
                UINT nw = 0, nh = 0, nr = 0; in >> op >> nw >> nh >> nr;
                vd::require(bool(in) && op == "resize" && !(in >> extra), "invalid_command");
                session.resize(nw, nh, nr); emit(session.status());
            } catch (const vd::Error& e) { error(e); }
        }
        session.stop(); emit("{\"schema_version\":1,\"state\":\"restored\"}"); return 0;
    } catch (const vd::Error& e) { error(e); return 1; }
    catch (const std::exception& e) { std::cerr << e.what() << '\n'; return 2; }
}
