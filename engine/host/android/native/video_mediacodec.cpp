// SPDX-License-Identifier: AGPL-3.0-only
#include "media_android.h"
#include "video.h"
#include "globals.h"
#include "stream.h"
namespace video {
int active_hevc_mode=1,active_av1_mode=1;
bool last_encoder_probe_supported_ref_frames_invalidation=false;
std::array<bool,3> last_encoder_probe_supported_yuv444_for_codec{},last_encoder_probe_supported_dynamic_range_for_codec{},last_encoder_probe_supported_dynamic_range_yuv444_for_codec{};
probed_codec_modes_t &probed_codec_modes(){static probed_codec_modes_t modes;return modes;}
void reset_encoder_probe_results(){probed_codec_modes()={};active_hevc_mode=active_av1_mode=1;}
int probe_encoders(){
  auto h=oreach::android_host::active_host();reset_encoder_probe_results();
  if(!h||!h->authorized()||!h->capabilities.value("available",false))return -1;
  for(const auto &codec:h->capabilities.at("codecs"))if(codec.at("codec")=="h264")probed_codec_modes().h264=true;
  return probed_codec_modes().h264?0:-1;
}
void capture(safe::mail_t mailbox,config_t config,stream::session_t *channel){
  using namespace oreach::android_host;
  auto h=active_host();auto shutdown=mailbox->event<bool>(mail::shutdown);if(!h){shutdown->raise(true);return;}
  try {
    StreamConfiguration accepted;
    {
      std::lock_guard lock(h->stream_mutex);
      require(h->stream_accepted&&!h->stream_configuring,-8,9,"Android stream configuration not accepted");
      accepted=h->accepted_stream;
    }
    require(h->authorized()&&config.videoFormat==format_h264&&config.width==accepted.width&&config.height==accepted.height&&
      config.framerate==accepted.fps&&config.bitrate==accepted.encoder_bitrate_kbps,-3,9,"Android video configuration mismatch");
    Env env(h->vm);
    // 输入坐标先保留视频像素坐标，壳按真实捕获区域去除 letterbox 并映射到默认显示。
    input::touch_port_t port{};port.width=port.logical_width=port.env_width=port.env_logical_width=accepted.width;
    port.height=port.logical_height=port.env_height=port.env_logical_height=accepted.height;port.scalar_inv=port.scalar_tpcoords=1;port.output_name="android-default";
    mailbox->event<input::touch_port_t>(mail::touch_port)->raise(port);
    auto idr=mailbox->event<bool>(mail::idr);auto packets=mail::man->queue<packet_t>(mail::video_packets);
    const auto read=h->method(env.get(),"readVideo","(Ljava/nio/ByteBuffer;[J)I");
    const auto sync=h->method(env.get(),"requestSyncFrame","()V");
    const auto set_bitrate = h->method(env.get(), "setBitrate", "(I)V");
    auto &protection = *stream::video_protection(*channel);
    std::vector<uint8_t> storage(4*1024*1024);auto buffer=env->NewDirectByteBuffer(storage.data(),storage.size());auto meta=env->NewLongArray(3);
    require(buffer&&meta,-27,10,"Video bridge allocation failed");
    auto refs=util::fail_guard([&]{env->DeleteLocalRef(buffer);env->DeleteLocalRef(meta);});
    bool need_idr=true;uint64_t index=0;int64_t last_pts=-1;
    int64_t timestamp_anchor_pts=-1;
    int64_t timestamp_previous_pts=-1;
    auto timestamp_anchor=std::chrono::steady_clock::time_point{};
    auto last_output_at=std::chrono::steady_clock::time_point{};
    auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(5);
    env->CallVoidMethod(h->bridge,sync);env.check();
    while(!shutdown->peek()&&!h->interrupted){
      bool encoder_changed = false;
      const bool target_changed = protection.tune([&](int kbps) {
          env->CallVoidMethod(h->bridge, set_bitrate, static_cast<jint>(kbps * 1000));
          if (!env->ExceptionCheck()) {
            encoder_changed = true;
            return kbps;
          }
          // 驱动不接受自动档时继续发送原配置的画面。
          env->ExceptionClear();
          return 0;
      });
      // Legacy protection-level changes may affect FEC only; they do not
      // justify an IDR. Request one only after the encoder target was applied.
      if (target_changed && encoder_changed) idr->raise(true);
      if(idr->peek()){idr->pop();need_idr=true;deadline=std::chrono::steady_clock::now()+std::chrono::seconds(5);env->CallVoidMethod(h->bridge,sync);env.check();}
      require(h->authorized(),-22,10,"Capture authorization revoked");
      int length=env->CallIntMethod(h->bridge,read,buffer,meta);env.check();
      require(length>=0,-11,10,"MediaCodec drain failed");
      if(need_idr)require(std::chrono::steady_clock::now()<deadline,-21,10,"MediaCodec did not produce requested IDR");
      if(!length)continue;
      require(static_cast<size_t>(length)<=storage.size(),-25,10,"Encoded access unit exceeds capacity");
      jlong values[3]{};env->GetLongArrayRegion(meta,0,3,values);env.check();
      require(values[2]>0&&static_cast<uint64_t>(values[2])==accepted.revision,-6,10,"Stale encoder configuration frame");
      bool key=values[1]!=0;if(need_idr&&!key)continue;
      require(values[0]>last_pts,-25,10,"MediaCodec PTS is not monotonic");last_pts=values[0];if(key)need_idr=false;
      std::vector<uint8_t> bytes(storage.begin(),storage.begin()+length);
      auto packet=std::make_unique<packet_raw_generic>(std::move(bytes),++index,key);
      packet->channel_data=channel;
      // MediaCodec PTS may be 0-based or use boottime. Preserve its frame spacing
      // relative to a steady-clock anchor, and re-anchor after pauses/jumps.
      const auto output_at=std::chrono::steady_clock::now();
      if(timestamp_anchor_pts<0 ||
         (timestamp_previous_pts>=0 && values[0]-timestamp_previous_pts>500000) ||
         (last_output_at!=std::chrono::steady_clock::time_point{} && output_at-last_output_at>std::chrono::milliseconds(500))){
        timestamp_anchor_pts=values[0];timestamp_anchor=output_at;
      }
      auto frame_timestamp=timestamp_anchor+std::chrono::microseconds(values[0]-timestamp_anchor_pts);
      if(frame_timestamp>output_at){timestamp_anchor_pts=values[0];timestamp_anchor=output_at;frame_timestamp=output_at;}
      timestamp_previous_pts=values[0];
      last_output_at=output_at;
      packet->frame_timestamp=frame_timestamp;
      packets->raise(std::move(packet));if((h->video_frames.fetch_add(1)+1)%30==0)h->statistics();
    }
  }catch(const Failure &e){h->report(e.code,e.stage,e.what());shutdown->raise(true);h->stop_request("failed");}
   catch(...){h->report(-25,10,"Video capture failed");shutdown->raise(true);h->stop_request("failed");}
}
}
