// SPDX-License-Identifier: GPL-3.0-only
#include "fixture.h"
#include <fstream>
#include <map>
#include <set>
#include <string>

namespace reorder {
using Fields = std::map<std::string, std::string>;
static std::vector<Fields> sections(const std::filesystem::path& path, const std::string& section) {
    std::ifstream input(path);
    ensure(bool(input), "Cannot read ffprobe metadata");
    std::vector<Fields> records;
    Fields fields;
    bool active = false;
    for (std::string line; std::getline(input, line);) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line == "[" + section + "]") { fields.clear(); active = true; }
        else if (line == "[/" + section + "]") { records.push_back(fields); active = false; }
        else if (active) {
            auto equal = line.find('=');
            if (equal != std::string::npos) fields.emplace(line.substr(0, equal), line.substr(equal + 1));
        }
    }
    ensure(!active && !records.empty(), "Incomplete ffprobe metadata");
    return records;
}
static uint64_t number(const Fields& fields, const char* key) {
    const auto& value = fields.at(key);
    ensure(!value.empty() && value.find_first_not_of("0123456789") == std::string::npos,
           "ffprobe omitted trustworthy packet provenance");
    return std::stoull(value);
}
oreach_media_video_frame_v1 Fixture::frame(size_t n, const oreach_media_context_v1& context) const {
    const auto& unit = units.at(n);
    auto frame = oreach::windows::header<oreach_media_video_frame_v1>();
    frame.context = context;
    frame.bytes = oreach::windows::header<oreach_media_bytes_v1>();
    frame.bytes.data = bytes.data() + unit.offset; frame.bytes.len = unit.size;
    frame.frame_index = unit.index; frame.pts_us = unit.pts;
    frame.flags = unit.key ? OREACH_MEDIA_FRAME_KEY : 0; frame.colorspace = 1;
    return frame;
}
Fixture make_fixture(const std::filesystem::path& tools, const std::filesystem::path& output, bool reordered) {
    cloud_process(tools / "ffmpeg.exe", {L"-hide_banner", L"-y", L"-f", L"lavfi", L"-i",
        L"testsrc2=size=640x360:rate=12", L"-frames:v", L"48", L"-c:v", L"libx264",
        L"-preset", L"medium", L"-bf", reordered ? L"2" : L"0", L"-g", L"48", L"-pix_fmt", L"yuv420p",
        L"-colorspace", L"bt709", L"-x264-params",
        reordered ? L"b-adapt=0:b-pyramid=none:scenecut=0:open-gop=0:repeat-headers=1:aud=1:threads=1"
                  : L"ref=1:bframes=0:rc-lookahead=0:sync-lookahead=0:mbtree=0:scenecut=0:open-gop=0:repeat-headers=1:aud=1:threads=1",
        L"-f", L"h264", L"fixture.h264"}, output, output / "encode.stdout", output / "encode.log");
    cloud_process(tools / "ffprobe.exe", {L"-v", L"error", L"-select_streams", L"v:0",
        L"-show_packets", L"-show_entries", L"packet=pos,size,flags", L"-of", L"default", L"fixture.h264"},
        output, output / "packets.txt", output / "packets.log");
    cloud_process(tools / "ffprobe.exe", {L"-v", L"error", L"-select_streams", L"v:0",
        L"-show_frames", L"-show_entries", L"frame=pkt_pos,pkt_size,pict_type,key_frame,width,height",
        L"-of", L"default", L"fixture.h264"}, output, output / "frames.txt", output / "frames.log");
    // 固定 ffprobe 仅在读取帧后输出 refs；count_frames 使其来自实际解码的 SPS。
    cloud_process(tools / "ffprobe.exe", {L"-v", L"error", L"-select_streams", L"v:0",
        L"-count_frames", L"-show_streams", L"-show_entries", L"stream=codec_name,width,height,refs,has_b_frames",
        L"-of", L"default", L"fixture.h264"}, output, output / "stream.txt", output / "stream.log");
    auto streams = sections(output / "stream.txt", "STREAM");
    ensure(streams.size() == 1 && streams[0].at("codec_name") == "h264" &&
           number(streams[0], "width") == Width && number(streams[0], "height") == Height,
           "Unexpected fixture stream format");
    ensure(reordered ? number(streams[0], "has_b_frames") > 0
                     : number(streams[0], "has_b_frames") == 0 && number(streams[0], "refs") == 1,
           "Fixture violates its H264 stream contract");
    auto packets = sections(output / "packets.txt", "PACKET");
    auto pictures = sections(output / "frames.txt", "FRAME");
    ensure(packets.size() == FrameCount && pictures.size() == FrameCount, "B-frame fixture count mismatch");
    Fixture fixture;
    fixture.reordered = reordered;
    std::ifstream stream(output / "fixture.h264", std::ios::binary);
    ensure(bool(stream), "Missing B-frame bitstream");
    fixture.bytes.assign(std::istreambuf_iterator<char>(stream), {});
    std::map<uint64_t, size_t> offsets;
    uint64_t end = 0;
    for (const auto& packet : packets) {
        AccessUnit unit;
        unit.offset = number(packet, "pos"); unit.size = number(packet, "size");
        unit.index = IndexBase + fixture.units.size();
        unit.key = packet.at("flags").find('K') != std::string::npos;
        ensure(unit.offset == end && unit.size > 0 && unit.size <= fixture.bytes.size() - end,
               "Packet boundaries do not partition the Annex-B stream");
        offsets.emplace(unit.offset, fixture.units.size());
        fixture.units.push_back(unit); end += unit.size;
    }
    ensure(end == fixture.bytes.size() && fixture.units.front().key, "Invalid Annex-B/IDR provenance");
    std::set<size_t> observed;
    size_t b_frames = 0, reordered_count = 0;
    for (const auto& picture : pictures) {
        size_t decode = offsets.at(number(picture, "pkt_pos"));
        auto& unit = fixture.units[decode];
        ensure(observed.insert(decode).second && unit.size == number(picture, "pkt_size"),
               "Output frame cannot be tied to one input AU");
        ensure(number(picture, "width") == Width && number(picture, "height") == Height &&
               number(picture, "key_frame") == unsigned(unit.key), "Unexpected ffprobe frame format");
        unit.display = unsigned(fixture.presentation.size());
        unit.pts = PtsBase + uint64_t(unit.display) * 1000000 / Fps;
        unit.picture = picture.at("pict_type").at(0);
        b_frames += unit.picture == 'B'; reordered_count += decode != unit.display;
        fixture.presentation.push_back(decode);
    }
    ensure(reordered ? b_frames > 0 && reordered_count > 0 : b_frames == 0 && reordered_count == 0,
           "Fixture output order violates its stream contract");
    std::ofstream table(output / "input.json");
    table << "{\"kind\":\"ffprobe_au_identity\",\"stream_contract\":\""
          << (reordered ? "h264-bframe-identity" : "moonlight-h264-low-delay")
          << "\",\"fps\":" << Fps << ",\"units\":[";
    for (size_t i = 0; i < fixture.units.size(); ++i) {
        const auto& unit = fixture.units[i];
        if (i) table << ',';
        table << "{\"decode_order\":" << i << ",\"presentation_order\":" << unit.display
              << ",\"offset\":" << unit.offset << ",\"size\":" << unit.size
              << ",\"frame_index\":" << unit.index << ",\"pts_us\":" << unit.pts
              << ",\"key\":" << (unit.key ? "true" : "false")
              << ",\"pict_type\":\"" << unit.picture << "\"}";
    }
    table << "]}\n";
    ensure(bool(table), "Cannot write AU identity table");
    return fixture;
}
}
