// SPDX-License-Identifier: AGPL-3.0-only
/* 仅在云端 AVD/真机运行：真实 DSO ABI 与未准备句柄生命周期，不模拟录屏。 */
#include "oreach_media_v1.h"
#include <assert.h>
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
static void event(void *opaque, const oreach_media_event_v1 *value) { (void)opaque; (void)value; }
#define LOAD(name) __typeof__(&oreach_media_android_host_##name##_v1) name = dlsym(library, "oreach_media_android_host_" #name "_v1"); assert(name)
int main(int argc, char **argv) {
    assert(argc == 2);
    void *library = dlopen(argv[1], RTLD_NOW | RTLD_LOCAL);
    if (!library) { fprintf(stderr,"%s\n",dlerror()); return 1; }
    LOAD(create); LOAD(capabilities); LOAD(prepare); LOAD(snapshot); LOAD(arm_pairing);
    LOAD(submit_pairing_pin); LOAD(cancel_pairing); LOAD(interrupt); LOAD(stop); LOAD(destroy);
    (void)prepare; (void)arm_pairing; (void)submit_pairing_pin; (void)cancel_pairing;
    char detail[512]; oreach_media_error_v1 error = { .abi_version=1, .struct_size=sizeof(error),
        .detail={1,sizeof(oreach_media_buffer_v1),(uint8_t*)detail,sizeof(detail),0} };
    oreach_media_buffer_v1 small = {1,sizeof(small),NULL,0,0};
    assert(capabilities(&small,&error)==OREACH_MEDIA_BUFFER_TOO_SMALL && small.written>0);
    char json[65536]; oreach_media_buffer_v1 out={1,sizeof(out),(uint8_t*)json,sizeof(json)-1,0};
    assert(capabilities(&out,&error)==0); json[out.written]=0;
    assert(strstr(json,"\"available\":false"));
    oreach_media_events_v1 events={1,sizeof(events),NULL,event}; uint64_t handle=99;
    assert(create(NULL,&handle,&error)==OREACH_MEDIA_INVALID_INPUT && handle==0);
    for(int cycle=0;cycle<3;++cycle) {
        assert(create(&events,&handle,&error)==0 && handle!=0);
        assert(snapshot(handle,&out,&error)==OREACH_MEDIA_INVALID_STATE);
        assert(interrupt(handle,&error)==0);
        assert(stop(handle,&error)==0);
        assert(stop(handle,&error)==0);
        assert(destroy(handle,&error)==0);
        assert(stop(handle,&error)==OREACH_MEDIA_STALE_HANDLE);
    }
    dlclose(library);
    puts("Unprepared-handle ABI checks passed; host listeners and MediaProjection were not started");
    return 0;
}
