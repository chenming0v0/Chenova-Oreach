# SPDX-License-Identifier: AGPL-3.0-only
"""只读源码、hash、构建入口和签名；不启动编译器、驱动或媒体。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tarfile


OLD = ("decoder_ffmpeg", "video_pipeline", "renderer_d3d11", "renderer_sdl", "h264_probe")
LI = ("LiGetMicroseconds", "LiCompleteVideoFrame", "LiWaitForNextVideoFrame",
      "LiPollNextVideoFrame", "LiWakeWaitForVideoFrame", "LiRequestIdrFrame",
      "LiGetHdrMetadata", "LiGetEstimatedRttInfo", "LiGetCurrentHostDisplayHdrMode")


def need(text, tokens):
    for token in tokens:
        assert token in text, f"missing wiring: {token}"


def verify(root, archive=None):
    root = Path(root)
    module = root / "engine/client/windows"
    read = lambda name: (module / name).read_text(encoding="utf-8")
    manifest = json.loads(read("sources.json"))
    expected = {}
    for section, directory in (("upstream", "moonlight-qt"), ("common_c", "moonlight-common-c")):
        for name, digest in manifest[section]["source_sha256"].items():
            relative = f"vendor/{directory}/{name}"
            content = (module / relative).read_bytes()
            assert hashlib.sha256(content).hexdigest() == digest, relative
            expected[relative] = digest
    actual = {p.relative_to(module).as_posix() for p in (module / "vendor").rglob("*") if p.is_file()}
    assert actual == set(expected), "vendor file missing from hash inventory"
    if archive:
        archive = Path(archive)
        assert hashlib.sha256(archive.read_bytes()).hexdigest() == manifest["upstream"]["archive_sha256"]
        with tarfile.open(archive) as tar:
            prefix = "moonlight-qt-" + manifest["upstream"]["revision"] + "/"
            for name in manifest["upstream"]["source_sha256"]:
                assert tar.extractfile(prefix + name).read() == (module / "vendor/moonlight-qt" / name).read_bytes(), name
    assert hashlib.sha256((root / "engine/native/include/oreach_media_v1.h").read_bytes()).hexdigest() == manifest["frozen_header_sha256"]
    need(read(".gitattributes"), ["vendor/** -text"])
    cmake = read("CMakeLists.txt")
    for name in OLD:
        assert name not in cmake
        assert not list((module / "native").glob(name + ".*")), name
    for file in re.findall(r"\b(native/[a-z0-9_]+\.cpp)\b", cmake):
        assert (module / file).is_file(), file
    need(cmake, ["native/upstream_ffmpeg.cpp", "native/upstream_sdl.cpp", "native/upstream_d3d11.cpp",
                 "native/upstream_dxva2.cpp", "${ML_RENDERERS}/pacer/pacer.cpp", "${ML_RENDERERS}/pacer/dxvsyncsource.cpp",
                 "${ML_RENDERERS}/genhwaccel.cpp", "${ML_RENDERERS}/swframemapper.cpp", "${MOONLIGHT}/app/streaming/bandwidth.cpp",
                 "${MOONLIGHT}/h264bitstream/h264_stream.c", "${MOONLIGHT}/h264bitstream/h264_nal.c",
                 "native/moonlight_video.cpp", "native/moonlight_bridge.cpp", "native/moonlight_observer.cpp",
                 "native compat ${MOONLIGHT}/app", "Q_OS_WIN32", "d3d9 dxva2 dwmapi", "${SHADER_OUTPUT})"])
    assert not re.search(r"find_package\(Qt|Qt[56]::|moonlight-common-c.*\.c", cmake)
    wrappers = {
        "upstream_ffmpeg.cpp": "app/streaming/video/ffmpeg.cpp",
        "upstream_sdl.cpp": "app/streaming/video/ffmpeg-renderers/sdlvid.cpp",
        "upstream_d3d11.cpp": "app/streaming/video/ffmpeg-renderers/d3d11va.cpp",
        "upstream_dxva2.cpp": "app/streaming/video/ffmpeg-renderers/dxva2.cpp",
    }
    for wrapper, source in wrappers.items():
        need(read("native/" + wrapper), ['#include "../vendor/moonlight-qt/' + source + '"'])
    upstream = read("vendor/moonlight-qt/app/streaming/video/ffmpeg.cpp")
    pacer = read("vendor/moonlight-qt/app/streaming/video/ffmpeg-renderers/pacer/pacer.cpp")
    bridge = read("native/moonlight_bridge.cpp")
    video = read("native/moonlight_video.cpp")
    observer = read("native/moonlight_observer.cpp")
    limelight = read("compat/Limelight.h")
    need(read("native/media_windows.cpp"), ['#include "moonlight_video.h"', 'video.setup(*f)', 'video.submit(*f)'])
    need(video, ["std::make_unique<FFmpegVideoDecoder>(false)", "decoder->initialize(&params)",
                 "decoder->renderFrameOnMainThread()", "decoder->notifyWindowChanged(&change)",
                 "SDL_RENDER_DEVICE_RESET", "bridge_->submit(f,format_.codec)", "thread_.join()",
                 "decoder.reset();bridge_->resetDecoder()", "bridge_->stop();decoder.reset()"])
    need(upstream, ["LiCompleteVideoFrame(handle, submitDecodeUnit(du))", "LiWakeWaitForVideoFrame();",
                    "SDL_WaitThread(m_DecoderThread, NULL)", "delete m_Pacer", "m_Pacer->submitFrame(frame)"])
    need(pacer, ["m_Stopping = true", "m_RenderQueueNotEmpty.wakeAll()", "SDL_WaitThread(m_RenderThread, nullptr)",
                 "m_VsyncRenderer->renderFrame(frame)"])
    for name in LI:
        assert re.search(r"#define\s+" + name + r"\s+oreach_ml_", limelight), name
        assert re.search(r"\b" + name + r"\s*\(", bridge), name
    # ABI 返回等待完成，不引入自有压缩队列丢帧或 IDR 策略。
    need(bridge, ["wake_.wait(lock,[&]{return frame->complete;})", "frame->result==DR_NEED_IDR?OREACH_MEDIA_NEED_IDR:0",
                  "frame->complete=true", "pending_.reset();wake_.notify_all()", "interrupt_=true;wake_.notify_all()",
                  "events_.emit(OREACH_MEDIA_EVENT_IDR_REQUESTED)", "find_nal_unit(",
                  "entries[i-1].next=&entries[i]", "unit.bufferList=entries.data()"])
    for pattern in (r"fps\s*<=\s*120", r"width\s*<=\s*4096", r"height\s*<=\s*2160", r"need_key_", r"epoch_", r"50000"):
        assert not re.search(pattern, bridge + video), pattern
    need(read("compat/qt_types.h"), ["std::adopt_lock", "lock.release();return signalled", "cv_.wait_for",
                                    "unsigned long timeout=ULONG_MAX", "void relock()", "bytes_.resize(size_t(size)+1,0)",
                                    "operator const char*()", "int length() const", "T dequeue()", "bool contains(", "V value(", "QString arg("])
    # 从上游声明抽取真实 Qt 调用，逐项对照兼容类和继承容器支持的方法。
    supported = {
        "QByteArray": {"constData", "isNull", "length", "data", "reserve", "size", "isEmpty"},
        "QString": {"toUtf8", "isEmpty", "arg", "toUpper", "endsWith"},
        "QSet": {"contains", "insert"}, "QMutexLocker": {"relock", "unlock"},
    }
    qt = read("compat/qt_types.h")
    for path in (module / "vendor/moonlight-qt/app").rglob("*.cpp"):
        text = path.read_text()
        for kind, variable in re.findall(r"\b(QByteArray|QString|QSet(?:<[^>]+>)?|QMutexLocker)\s+([a-zA-Z_]\w*)", text):
            kind = kind.split("<")[0]
            methods = set(re.findall(r"\b" + re.escape(variable) + r"\s*\.\s*(\w+)\s*\(", text))
            assert methods <= supported[kind], (path, kind, methods)
            for method in methods - {"insert"}:
                assert re.search(r"\b" + method + r"\s*\(", qt), (kind, method)
    # 函数签名不是空 stub；时钟、等待、帧完成、IDR 均直达实际桥。
    signatures = [r"bool LiWaitForNextVideoFrame\(VIDEO_FRAME_HANDLE\* h,PDECODE_UNIT\* du\).*b->take\(h,du,true\)",
                  r"bool LiPollNextVideoFrame\(VIDEO_FRAME_HANDLE\* h,PDECODE_UNIT\* du\).*b->take\(h,du,false\)",
                  r"void LiCompleteVideoFrame\(VIDEO_FRAME_HANDLE h,int result\).*->complete\(",
                  r"uint64_t LiGetMicroseconds\(\).*clock_us\(\)",
                  r"void LiWakeWaitForVideoFrame\(\).*b->wake\(\)",
                  r"void LiRequestIdrFrame\(\).*b->requestIdr\(\)",
                  r"bool LiGetCurrentHostDisplayHdrMode\(\).*b->hdr\(\)"]
    for signature in signatures:
        assert re.search(signature, bridge), signature
    # send 成功只是已消费输入，receive 成功才计解码；所有呈现通过 renderer 实际提交点。
    need(read("native/upstream_ffmpeg.cpp"), ["#define avcodec_open2 oreach::windows::observed_open_codec",
                                            "#define avcodec_send_packet oreach::windows::observed_send_packet",
                                            "#define avcodec_receive_frame oreach::windows::observed_receive_frame"])
    need(bridge, ["context->flags|=AV_CODEC_FLAG_COPY_OPAQUE", "mutable_packet->opaque_ref=tagged",
                  "mutable_packet->opaque_ref=previous", "frame->opaque_ref->size<sizeof(FrameTag)",
                  "if(live_)failure(\"FFmpeg frame lost packet identity\")", "live_=true", "live_=false",
                  "tag->presented.exchange(true", "tag->accepted.store(true", "int rc=avcodec_receive_frame(context,frame)",
                  "if(rc==0)", "bridge->decoded(frame)", "std::memset(const_cast<AVPacket*>(packet)->data+packet->size,0,AV_INPUT_BUFFER_PADDING_SIZE)",
                  "OREACH_MEDIA_EVENT_FRAME_DECODED", "record.index,record.pts",
                  "OREACH_MEDIA_EVENT_FRAME_PRESENTED", "OREACH_MEDIA_EVENT_STATISTICS", "counters_.audio_played"])
    assert "decoding_.front()" not in bridge and "decoding_.push_back" not in bridge
    need(observer, ["SDL_RenderReadPixels", "SDL_RenderPresent(renderer)", "bridge->presented(frame)",
                    "chain->GetBuffer(0", "context->CopyResource", "device->GetRenderTargetData",
                    "if(result!=S_OK || !visible())return", "IsIconic", "std::exchange(render_frame,nullptr)"])
    need(read("native/upstream_sdl.cpp"), ["hasFrameFormatChanged(oreach::windows::observe_render_frame(frame))", "#define SDL_RenderPresent"])
    for name in ("upstream_d3d11.cpp", "upstream_dxva2.cpp"):
        need(read("native/" + name), ["before_d3d", "after_present(frame, hr)"])
    # shader 名称、生成器分支与真实二进制一一对应。
    shaders = sorted(p.stem for p in (module / "vendor/moonlight-qt/app/shaders").glob("*.fxc"))
    generator = read("cmake/embed_shaders.cmake")
    for name in shaders:
        need(generator, [name])
        need(cmake, [name + ".fxc"])
        data = (module / "vendor/moonlight-qt/app/shaders" / (name + ".fxc")).read_bytes()
        assert data.startswith(b"DXBC")
    need(generator, ["BYTES HEX", "Path::readDataFile", "QByteArray(reinterpret_cast<const char*>"])
    need(read("native/capabilities.cpp"), ["FFmpegVideoDecoder decoder(true)", "decoder.getDecoderMaxResolution()", "std::to_string(INT_MAX)"])
    return {"vendor_files": len(expected), "shaders": len(shaders), "pull_functions": len(LI),
            "archive_verified": bool(archive), "compiled": False, "media_executed": False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[3])
    parser.add_argument("--archive", type=Path)
    args = parser.parse_args()
    print(json.dumps(verify(args.root, args.archive), indent=2))


if __name__ == "__main__":
    main()
