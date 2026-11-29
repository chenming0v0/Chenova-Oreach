// SPDX-License-Identifier: GPL-3.0-only
// Opus 布局与编码参数源自 Sunshine 738edb646494753fed1a4e4155389ae8e6e11fba src/audio.cpp。
#include "media_android.h"
#include "audio.h"
#include "globals.h"
#include <opus/opus_multistream.h>
namespace audio {
const std::array<opus_stream_config_t,MAX_STREAM_CONFIG> stream_configs{{
 {48000,2,1,1,platf::speaker::map_stereo.data(),96000},
 {48000,2,1,1,platf::speaker::map_stereo.data(),512000},
 {48000,6,4,2,platf::speaker::map_surround51.data(),256000},
 {48000,6,6,0,platf::speaker::map_surround51.data(),1536000},
 {48000,8,5,3,platf::speaker::map_surround71.data(),450000},
 {48000,8,8,0,platf::speaker::map_surround71.data(),2048000}}};
void capture(safe::mail_t mailbox,config_t config,stream::session_t *channel){
  using namespace oreach::android_host;
  auto h=active_host();auto shutdown=mailbox->event<bool>(mail::shutdown);if(!h){shutdown->raise(true);return;}
  try {
    require(config.channels==2&&!config.flags[config_t::CUSTOM_SURROUND_PARAMS],-3,12,"Only stereo audio is available");
    auto layout=stream_configs[config.flags[config_t::HIGH_QUALITY]?HIGH_STEREO:STEREO];
    int status=0;util::safe_ptr<OpusMSEncoder,opus_multistream_encoder_destroy> encoder{opus_multistream_encoder_create(48000,2,1,1,layout.mapping,OPUS_APPLICATION_RESTRICTED_LOWDELAY,&status)};
    require(encoder&&status==OPUS_OK,-13,12,"Opus encoder initialization failed");
    require(opus_multistream_encoder_ctl(encoder.get(),OPUS_SET_BITRATE(layout.bitrate))==OPUS_OK&&opus_multistream_encoder_ctl(encoder.get(),OPUS_SET_VBR(0))==OPUS_OK,-13,12,"Opus encoder configuration failed");
    int frames=config.packetDuration*48;require(frames==240||frames==480||frames==960,-3,12,"Unsupported Opus packet duration");
    Env env(h->vm);std::vector<opus_int16> samples(frames*2);
    auto buffer=env->NewDirectByteBuffer(samples.data(),samples.size()*sizeof(opus_int16));require(buffer,-27,12,"Audio bridge allocation failed");
    auto refs=util::fail_guard([&]{env->DeleteLocalRef(buffer);});
    auto read=h->method(env.get(),"readAudio","(Ljava/nio/ByteBuffer;I)I");
    bool capture=h->request.at("options").at("audio")=="stereo";
    auto packets=mail::man->queue<packet_t>(mail::audio_packets);auto next=std::chrono::steady_clock::now();
    while(!shutdown->peek()&&!h->interrupted){
      std::fill(samples.begin(),samples.end(),0);
      if(capture){
        int got=env->CallIntMethod(h->bridge,read,buffer,frames);env.check();
        require(got==frames,-13,12,"System playback capture ended or returned incomplete PCM");h->audio_frames.fetch_add(got);
      }else{
        next+=std::chrono::milliseconds(config.packetDuration);
        std::unique_lock lock(h->mutex);h->wake.wait_until(lock,next,[&]{return h->interrupted.load()||shutdown->peek();});
        if(shutdown->peek()||h->interrupted)break;
      }
      buffer_t packet{1400};int count=opus_multistream_encode(encoder.get(),samples.data(),frames,std::begin(packet),packet.size());
      require(count>0,-13,12,"Opus encoding failed");packet.fake_resize(count);packets->raise(channel,std::move(packet));
    }
  }catch(const Failure &e){h->report(e.code,e.stage,e.what());shutdown->raise(true);h->stop_request("failed");}
   catch(...){h->report(-25,12,"System audio capture failed");shutdown->raise(true);h->stop_request("failed");}
}
}
