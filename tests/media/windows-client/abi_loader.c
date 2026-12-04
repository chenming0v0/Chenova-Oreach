// SPDX-License-Identifier: AGPL-3.0-only
#include "oreach_media_v1.h"
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
typedef int32_t (__cdecl *caps_fn)(oreach_media_buffer_v1*,oreach_media_error_v1*);
typedef int32_t (__cdecl *destroy_fn)(uint64_t,oreach_media_error_v1*);
int wmain(int argc,wchar_t** argv) {
    if(argc!=2)return 2;
    HMODULE dll=LoadLibraryExW(argv[1],NULL,LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR|LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
    if(!dll)return 3;
    caps_fn caps=(caps_fn)GetProcAddress(dll,"oreach_media_windows_sinks_capabilities_v1");
    destroy_fn destroy=(destroy_fn)GetProcAddress(dll,"oreach_media_windows_sinks_destroy_v1");
    if(!caps || !destroy || !GetProcAddress(dll,"oreach_media_windows_sinks_create_v1"))return 4;
    oreach_media_buffer_v1 buffer={1,sizeof(buffer),NULL,0,0};
    oreach_media_error_v1 error={1,sizeof(error),0,0,0,0,{1,sizeof(oreach_media_buffer_v1),NULL,0,0}};
    if(caps(&buffer,&error)!=OREACH_MEDIA_BUFFER_TOO_SMALL || !buffer.written || buffer.written>65536)return 5;
    buffer.capacity=65536;buffer.data=(uint8_t*)malloc((size_t)buffer.capacity);
    if(!buffer.data)return 6;
    if(caps(&buffer,&error)!=0 || error.code!=0 || error.detail.written!=0)return 7;
    fwrite(buffer.data,1,(size_t)buffer.written,stdout);putchar('\n');
    buffer.abi_version=2;if(caps(&buffer,&error)!=OREACH_MEDIA_INVALID_INPUT)return 8;
    if(destroy(UINT64_MAX,&error)!=OREACH_MEDIA_STALE_HANDLE || error.code!=OREACH_MEDIA_STALE_HANDLE)return 9;
    free(buffer.data);FreeLibrary(dll);return 0;
}
