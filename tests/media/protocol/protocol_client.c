// SPDX-License-Identifier: AGPL-3.0-only
#include "oreach_media_v1.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdatomic.h>
#ifdef _WIN32
#include <windows.h>
static void pause_ms(unsigned ms) { Sleep(ms); }
#else
#include <time.h>
static void pause_ms(unsigned ms) { struct timespec t={ms/1000,(ms%1000)*1000000L}; nanosleep(&t,NULL); }
#endif
#define INIT(type) {1,sizeof(type)}
#define ENTRY_LIMIT 8
struct entry { char* key; uint8_t* value; size_t size; };
struct harness {
    struct entry entries[ENTRY_LIMIT];
    FILE* video;
    atomic_uint frames, audio, errors, presented;
};
static oreach_media_bytes_v1 bytes(const void* p,size_t n) {
    oreach_media_bytes_v1 b={1,sizeof(b),p,n};return b;
}
static int key_equal(const char* text,const oreach_media_bytes_v1* key) {
    return text && strlen(text)==key->len && !memcmp(text,key->data,key->len);
}
static int32_t OREACH_MEDIA_CALL read_secret(void* userdata,const oreach_media_bytes_v1* key,oreach_media_buffer_v1* out,oreach_media_error_v1* error) {
    struct harness* h=userdata;(void)error;
    for(size_t i=0;i<ENTRY_LIMIT;i++) if(key_equal(h->entries[i].key,key)) {
        out->written=h->entries[i].size;
        if(out->capacity<out->written)return OREACH_MEDIA_BUFFER_TOO_SMALL;
        memcpy(out->data,h->entries[i].value,out->written);return 0;
    }
    return OREACH_MEDIA_NOT_FOUND;
}
static void clear_entry(struct entry* e) {
    volatile uint8_t* p=e->value;for(size_t i=0;i<e->size;i++)p[i]=0;
    free(e->value);free(e->key);memset(e,0,sizeof(*e));
}
static int32_t OREACH_MEDIA_CALL write_secret(void* userdata,const oreach_media_bytes_v1* key,const oreach_media_bytes_v1* value,oreach_media_error_v1* error) {
    struct harness* h=userdata;(void)error;
    for(size_t i=0;i<ENTRY_LIMIT;i++) if(!h->entries[i].key || key_equal(h->entries[i].key,key)) {
        struct entry* e=&h->entries[i];clear_entry(e);
        e->key=calloc(1,key->len+1);e->value=malloc(value->len);
        if(!e->key||!e->value){clear_entry(e);return OREACH_MEDIA_IO;}
        memcpy(e->key,key->data,key->len);memcpy(e->value,value->data,value->len);e->size=value->len;return 0;
    }
    return OREACH_MEDIA_IO;
}
static int32_t OREACH_MEDIA_CALL remove_secret(void* userdata,const oreach_media_bytes_v1* key,oreach_media_error_v1* error) {
    struct harness* h=userdata;(void)error;
    for(size_t i=0;i<ENTRY_LIMIT;i++) if(key_equal(h->entries[i].key,key))clear_entry(&h->entries[i]);return 0;
}
static void OREACH_MEDIA_CALL event(void* userdata,const oreach_media_event_v1* e) {
    struct harness* h=userdata;
    if(e->kind==OREACH_MEDIA_EVENT_ERROR)atomic_fetch_add(&h->errors,1);
    if(e->kind==OREACH_MEDIA_EVENT_FRAME_PRESENTED)atomic_fetch_add(&h->presented,1);
}
static int32_t OREACH_MEDIA_CALL video_setup(void* u,const oreach_media_video_format_v1* f,oreach_media_error_v1* e) {
    (void)u;(void)e;return f->codec==OREACH_MEDIA_CODEC_H264?0:OREACH_MEDIA_UNSUPPORTED;
}
static int32_t OREACH_MEDIA_CALL audio_setup(void* u,const oreach_media_audio_format_v1* f,oreach_media_error_v1* e) {
    (void)u;(void)e;return f->channels>=1&&f->channels<=8&&f->sample_rate>0?0:OREACH_MEDIA_INVALID_INPUT;
}
static int32_t OREACH_MEDIA_CALL sink_start(void* u,oreach_media_error_v1* e) { (void)u;(void)e;return 0; }
static void OREACH_MEDIA_CALL sink_stop(void* u) { (void)u; }
static int32_t OREACH_MEDIA_CALL sink_cleanup(void* u,oreach_media_error_v1* e) { (void)u;(void)e;return 0; }
static int32_t OREACH_MEDIA_CALL video_submit(void* u,const oreach_media_video_frame_v1* f,oreach_media_error_v1* e) {
    struct harness* h=u;(void)e;
    if(!f->bytes.len||!f->bytes.data)return OREACH_MEDIA_INVALID_INPUT;
    if(h->video && fwrite(f->bytes.data,1,f->bytes.len,h->video)!=f->bytes.len)return OREACH_MEDIA_IO;
    atomic_fetch_add(&h->frames,1);return 0;
}
static int32_t OREACH_MEDIA_CALL audio_submit(void* u,const oreach_media_audio_packet_v1* p,oreach_media_error_v1* e) {
    struct harness* h=u;(void)e;if(!p->bytes.len)return OREACH_MEDIA_INVALID_INPUT;atomic_fetch_add(&h->audio,1);return 0;
}
static char* file(const char* path,size_t* length) {
    FILE* f=fopen(path,"rb");if(!f)return NULL;
    if(fseek(f,0,SEEK_END)){fclose(f);return NULL;}long n=ftell(f);
    if(n<=0||n>65536){fclose(f);return NULL;}rewind(f);char* p=calloc(1,n+1);
    if(!p||fread(p,1,n,f)!=(size_t)n){free(p);fclose(f);return NULL;}fclose(f);*length=n;return p;
}
static int check(int status,const oreach_media_error_v1* e) {
    if(status)fprintf(stderr,"status=%d stage=%u upstream=%d\n",status,e->stage,e->has_upstream_code?e->upstream_code:0);
    return status;
}
int main(int argc,char** argv) {
    struct harness h={0};
    oreach_media_events_v1 events={1,sizeof(events),&h,event};
    oreach_media_secret_store_v1 secrets={1,sizeof(secrets),&h,read_secret,write_secret,remove_secret};
    oreach_media_video_sink_v1 video={1,sizeof(video),&h,video_setup,sink_start,video_submit,sink_stop,sink_cleanup,0,0};
    oreach_media_audio_sink_v1 audio={1,sizeof(audio),&h,audio_setup,sink_start,audio_submit,sink_stop,sink_cleanup,0,0};
    uint8_t detail[512];oreach_media_error_v1 error=INIT(oreach_media_error_v1);
    error.detail=(oreach_media_buffer_v1){1,sizeof(error.detail),detail,sizeof(detail),0};
    uint64_t handle=0;int status=oreach_media_client_create_v1(&events,&secrets,&handle,&error);
    if(check(status,&error)||!handle)return 1;
    if(argc==2 && !strcmp(argv[1],"--abi")) {
        if(oreach_media_client_start_v1(handle,&error)!=OREACH_MEDIA_INVALID_STATE)return 2;
        if(oreach_media_client_stop_v1(handle,&error))return 3;
        if(oreach_media_client_destroy_v1(handle,&error))return 4;
        if(oreach_media_client_destroy_v1(handle,&error)!=OREACH_MEDIA_STALE_HANDLE)return 5;
        printf("{\"bytes\":%zu,\"error\":%zu,\"video_frame\":%zu,\"audio_packet\":%zu,\"event\":%zu,\"frame_bytes_offset\":%zu,\"abi_calls\":true}\n",sizeof(oreach_media_bytes_v1),sizeof(error),sizeof(oreach_media_video_frame_v1),sizeof(oreach_media_audio_packet_v1),sizeof(oreach_media_event_v1),offsetof(oreach_media_video_frame_v1,bytes));
        return 0;
    }
    // config/pair/launch由受控测试驱动生成，PIN文件只保留在私有CI临时目录。
    if(argc!=6){fprintf(stderr,"usage: protocol_client --abi | config.json authorization.json launch.json received.h264 unique-id\n");return 2;}
    oreach_media_bytes_v1 k=bytes("gamestream/v1/local/client_unique_id",strlen("gamestream/v1/local/client_unique_id")),v=bytes(argv[5],strlen(argv[5]));
    if(write_secret(&h,&k,&v,&error))return 3;
    char* requests[3]={0};size_t lengths[3]={0};
    for(int i=0;i<3;i++){requests[i]=file(argv[i+1],&lengths[i]);if(!requests[i]){status=OREACH_MEDIA_IO;goto cleanup;}}
    h.video=fopen(argv[4],"wb");if(!h.video){status=OREACH_MEDIA_IO;goto cleanup;}
    v=bytes(requests[0],lengths[0]);status=oreach_media_client_configure_v1(handle,&v,&video,&audio,&error);if(status)goto cleanup;
    v=bytes(requests[1],lengths[1]);status=oreach_media_client_authenticate_v1(handle,&v,&error);if(status)goto cleanup;
    oreach_media_buffer_v1 apps=INIT(oreach_media_buffer_v1);
    status=oreach_media_client_list_apps_v1(handle,&apps,&error);
    if(status!=OREACH_MEDIA_BUFFER_TOO_SMALL)goto cleanup;
    apps.data=malloc(apps.written);apps.capacity=apps.written;
    if(!apps.data){status=OREACH_MEDIA_IO;goto cleanup;}
    status=oreach_media_client_list_apps_v1(handle,&apps,&error);free(apps.data);if(status)goto cleanup;
    v=bytes(requests[2],lengths[2]);status=oreach_media_client_launch_v1(handle,&v,&error);if(status)goto cleanup;
    status=oreach_media_client_start_v1(handle,&error);if(status)goto cleanup;
    for(int i=0;i<100 && !atomic_load(&h.errors);i++)pause_ms(100);
    if(atomic_load(&h.frames)<30||!atomic_load(&h.audio)||atomic_load(&h.presented)||atomic_load(&h.errors))status=OREACH_MEDIA_NATIVE_FAILURE;
cleanup:
    check(status,&error);
    oreach_media_client_interrupt_v1(handle,&error);
    if(oreach_media_client_stop_v1(handle,&error))return 6;
    if(oreach_media_client_destroy_v1(handle,&error))return 7;
    if(h.video)fclose(h.video);
    for(int i=0;i<3;i++){if(requests[i]){volatile char* p=requests[i];for(size_t n=0;n<lengths[i];n++)p[n]=0;free(requests[i]);}}
    for(size_t i=0;i<ENTRY_LIMIT;i++)clear_entry(&h.entries[i]);
    printf("{\"frames_received\":%u,\"audio_packets\":%u,\"presented_frames\":%u,\"status\":%d}\n",atomic_load(&h.frames),atomic_load(&h.audio),atomic_load(&h.presented),status);
    return status?1:0;
}
