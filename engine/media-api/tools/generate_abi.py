# SPDX-License-Identifier: AGPL-3.0-only
"""同一描述生成 C/Rust 原生布局、函数声明和 64 位 ABI 静态断言。"""
from pathlib import Path
import argparse
import subprocess

ROOT=Path(__file__).resolve().parents[1]
HEADER=ROOT.parent/'native/include/oreach_media_v1.h'
STRUCTS={}
CALLBACKS={}
FUNCTIONS=[]
CONSTANTS={
 'ABI_VERSION':1, 'OK':0, 'NEED_IDR':1, 'BUFFER_TOO_SMALL':-1,
 'INVALID_INPUT':-2,'UNSUPPORTED':-3,'BUSY':-4,'UNAUTHORIZED':-5,
 'STALE_GENERATION':-6,'STALE_HANDLE':-7,'INVALID_STATE':-8,
 'PERMISSION_DENIED':-9,'PERMISSION_REQUIRED':-10,'CAPTURE_UNAVAILABLE':-11,
 'DECODER_UNAVAILABLE':-12,'AUDIO_UNAVAILABLE':-13,'PORT_IN_USE':-14,
 'MTU_UNSUPPORTED':-15,'PAIRING_FAILED':-16,'PAIRING_CANCELLED':-17,
 'PAIRING_AMBIGUOUS':-18,'CERTIFICATE_CHANGED':-19,'APP_NOT_FOUND':-20,
 'TIMEOUT':-21,'CANCELLED':-22,'TRANSPORT_CLOSED':-23,'QUEUE_FULL':-24,
 'NATIVE_FAILURE':-25,'IO':-26,'INTERNAL':-27,'NOT_FOUND':-28,
 'CODEC_H264':1,'CODEC_HEVC':2,'CODEC_AV1':3,
 'FRAME_KEY':1,'FRAME_HDR':2,
 'PLATFORM_WINDOWS_HWND':1,'PLATFORM_ANDROID_SURFACE':2,'PLATFORM_ANDROID_CAPTURE':3,
 'EVENT_CONNECTION_STARTED':1,'EVENT_HOST_ACTIVE':2,'EVENT_PAIRING_SUBMITTED':3,
 'EVENT_PAIRING_VERIFIED':4,'EVENT_FRAME_DECODED':5,'EVENT_FRAME_PRESENTED':6,
 'EVENT_AUDIO_PLAYED':7,'EVENT_STATISTICS':8,'EVENT_ERROR':9,'EVENT_STOP_REQUESTED':10,'EVENT_IDR_REQUESTED':11,
 'VIDEO_CAP_REFERENCE_INVALIDATION_H264':1,'VIDEO_CAP_REFERENCE_INVALIDATION_HEVC':2,
 'VIDEO_CAP_REFERENCE_INVALIDATION_AV1':4,'AUDIO_CAP_ARBITRARY_DURATION':1,
}
STAGES='REQUEST AUTHORIZATION PERMISSION HOST_PREPARE ROUTE PAIRING APP_LIST LAUNCH NEGOTIATION DECODE PRESENT AUDIO INPUT STOP REGISTRY'.split()
CONSTANTS.update({f'STAGE_{n}':i+1 for i,n in enumerate(STAGES)})

def struct(name, fields):
    STRUCTS[name]=[('abi_version','u32'),('struct_size','u32')]+fields

def callback(name, result, fields): CALLBACKS[name]=(result,fields)
def function(name, fields): FUNCTIONS.append((name,'i32',fields))

struct('Bytes',[('data','*const u8'),('len','u64')])
struct('Buffer',[('data','*mut u8'),('capacity','u64'),('written','u64')])
struct('Context',[('media_id','u64'),('wire_media_id','u64'),('generation','u64')])
struct('Error',[('code','i32'),('stage','u32'),('upstream_code','i32'),('has_upstream_code','u32'),('detail','Buffer')])
struct('Endpoint',[('address_family','u32'),('base_port','u32'),('address','[u8;16]'),('ports','[u16;6]'),('reserved','u32')])
struct('VideoFormat',[('codec','u32'),('width','u32'),('height','u32'),('fps','u32'),('bit_depth','u32'),('hdr','u32'),('colorspace','u32'),('reserved','u32')])
struct('VideoFrame',[('context','Context'),('bytes','Bytes'),('frame_index','u64'),('pts_us','u64'),('receive_monotonic_us','u64'),('enqueue_monotonic_us','u64'),('flags','u32'),('colorspace','u32')])
struct('AudioFormat',[('sample_rate','u32'),('channels','u32'),('streams','u32'),('coupled_streams','u32'),('samples_per_frame','u32'),('channel_mask','u32'),('mapping','[u8;8]')])
struct('AudioPacket',[('context','Context'),('bytes','Bytes'),('sequence','u64'),('receive_monotonic_us','u64')])
struct('Event',[('context','Context'),('kind','u32'),('status','i32'),('frame_index','u64'),('pts_us','u64'),('monotonic_us','u64'),('value','u64'),('payload','Bytes')])
callback('OnEvent','void',[('userdata','*mut void'),('event','*const Event')])
struct('Events',[('userdata','*mut void'),('on_event','OnEvent')])
for kind,fmt,packet in [('Video','VideoFormat','VideoFrame'),('Audio','AudioFormat','AudioPacket')]:
    callback(kind+'Setup','i32',[('userdata','*mut void'),('format','*const '+fmt),('error','*mut Error')])
    callback(kind+'Start','i32',[('userdata','*mut void'),('error','*mut Error')])
    callback(kind+'Submit','i32',[('userdata','*mut void'),('packet','*const '+packet),('error','*mut Error')])
    callback(kind+'Stop','void',[('userdata','*mut void')])
    callback(kind+'Cleanup','i32',[('userdata','*mut void'),('error','*mut Error')])
    struct(kind+'Sink',[('userdata','*mut void'),('setup',kind+'Setup'),('start',kind+'Start'),('submit',kind+'Submit'),('stop',kind+'Stop'),('cleanup',kind+'Cleanup'),('capabilities','u32'),('reserved','u32')])
callback('SecretRead','i32',[('userdata','*mut void'),('key','*const Bytes'),('output','*mut Buffer'),('error','*mut Error')])
callback('SecretWrite','i32',[('userdata','*mut void'),('key','*const Bytes'),('value','*const Bytes'),('error','*mut Error')])
callback('SecretRemove','i32',[('userdata','*mut void'),('key','*const Bytes'),('error','*mut Error')])
struct('SecretStore',[('userdata','*mut void'),('read','SecretRead'),('write','SecretWrite'),('remove','SecretRemove')])
# 注册只由本机 ffi/JNI 桥调用；注册输入与取得引用后的输出有不同生命周期。
struct('PlatformRegistration',[('kind','u32'),('reserved','u32'),('native_object','*mut void'),('jni_env','*mut void'),('java_object','*mut void')])
struct('PlatformBinding',[('kind','u32'),('reserved','u32'),('native_object','*mut void'),('java_vm','*mut void'),('java_global_ref','*mut void')])

ERR=('error','*mut Error')
H=('handle','u64')
J=('request_json','*const Bytes')
function('client_create',[('events','*const Events'),('secrets','*const SecretStore'),('out_handle','*mut u64'),ERR])
function('client_configure',[H,J,('video','*const VideoSink'),('audio','*const AudioSink'),ERR])
function('client_certificate',[H,('output','*mut Buffer'),ERR])
for name in ['authenticate','launch']:
    function('client_'+name,[H,J,ERR])
function('client_list_apps',[H,('output_json','*mut Buffer'),ERR])
function('client_start',[H,ERR])
function('client_input',[H,J,('accepted_count','*mut u32'),ERR])
for name in ['interrupt','request_idr','stop','destroy']:
    function('client_'+name,[H,ERR])
for platform in ['windows','android']:
    function(platform+'_sinks_capabilities',[('output_json','*mut Buffer'),ERR])
    function(platform+'_sinks_create',[('binding','*const PlatformBinding'),('context','*const Context'),('events','*const Events'),('out_handle','*mut u64'),('out_video','*mut VideoSink'),('out_audio','*mut AudioSink'),ERR])
    function(platform+'_sinks_destroy',[H,ERR])
function('android_host_capabilities',[('output_json','*mut Buffer'),ERR])
function('android_host_create',[('events','*const Events'),('out_handle','*mut u64'),ERR])
function('android_host_prepare',[H,J,('capture','*const PlatformBinding'),ERR])
function('android_host_snapshot',[H,('output_json','*mut Buffer'),ERR])
for name in ['authorize_certificate','cancel_pairing']:
    function('android_host_'+name,[H,J,ERR])
for name in ['interrupt','stop','destroy']:
    function('android_host_'+name,[H,ERR])
for kind in ['surface','capture']:
    function('register_'+kind,[('platform_token','u64'),('registration','*const PlatformRegistration'),('out_id','*mut u64'),ERR])
    function('unregister_'+kind,[('platform_token','u64'),('id','u64'),ERR])
    function('acquire_'+kind,[('platform_token','u64'),('id','u64'),('out_pin','*mut u64'),('out_binding','*mut PlatformBinding'),ERR])
function('release_platform_pin',[('platform_token','u64'),('pin','u64'),ERR])

PRIM={'u8':(1,1,'uint8_t'),'u16':(2,2,'uint16_t'),'u32':(4,4,'uint32_t'),'i32':(4,4,'int32_t'),'u64':(8,8,'uint64_t'),'void':(0,1,'void')}

def c_name(name):
    import re
    return 'oreach_media_'+re.sub(r'(?<!^)(?=[A-Z])','_',name).lower()+'_v1'

def c_type(ty):
    if ty.startswith('*const '): return 'const '+c_type(ty[7:])+' *'
    if ty.startswith('*mut '): return c_type(ty[5:])+' *'
    return PRIM[ty][2] if ty in PRIM else c_name(ty)

def c_decl(name,ty):
    if ty.startswith('['):
        elem,count=ty[1:-1].split(';')
        return f'{c_type(elem)} {name}[{count}]'
    return c_type(ty)+' '+name

def rust_type(ty):
    if ty=='void': return 'core::ffi::c_void'
    if ty.startswith('*const '): return '*const '+rust_type(ty[7:])
    if ty.startswith('*mut '): return '*mut '+rust_type(ty[5:])
    return ty

def layout_type(ty,layouts):
    if ty.startswith('*') or ty in CALLBACKS: return (8,8)
    if ty.startswith('['):
        elem,count=ty[1:-1].split(';'); size,align=layout_type(elem,layouts)
        return size*int(count),align
    return PRIM[ty][:2] if ty in PRIM else layouts[ty][:2]

def layouts():
    result={}
    for name,fields in STRUCTS.items():
        pos=0; alignment=1; offsets={}
        for field,ty in fields:
            size,align=layout_type(ty,result)
            pos=(pos+align-1)//align*align; offsets[field]=pos; pos+=size
            alignment=max(alignment,align)
        result[name]=((pos+alignment-1)//alignment*alignment,alignment,offsets)
    return result

C_START='''// SPDX-License-Identifier: AGPL-3.0-only
/* 由 engine/media-api/tools/generate_abi.py 生成；语义见 contracts/media-v1.md。
 * v1 固定 Windows x64、Android arm64/x86_64，默认自然对齐，禁止 pack。
 * 所有指针只在本进程使用；数据在同步调用返回前借用。不可跨运行库释放内存。
 * 回调表由接收方按值复制；userdata 存活到 stop/cleanup/join 结束。
 * 所有入口返回状态码，异常/panic 不得跨 ABI。零句柄无效。 */
#ifndef OREACH_MEDIA_V1_H
#define OREACH_MEDIA_V1_H
#include <stdint.h>
#include <stddef.h>
#if UINTPTR_MAX != UINT64_MAX
#error "Oreach media ABI v1 requires 64-bit pointers"
#endif
#if defined(_WIN32)
#define OREACH_MEDIA_CALL __cdecl
/* 各 DLL 通过自己的 .def 或定义处 dllexport 导出所实现的符号。
 * 不对共享头的全部声明加 dllexport，以免要求每个 DLL 实现全部模块。 */
#define OREACH_MEDIA_API
#else
#define OREACH_MEDIA_CALL
#define OREACH_MEDIA_API __attribute__((visibility("default")))
#endif
#if defined(__cplusplus)
#define OREACH_MEDIA_ASSERT(x) static_assert((x), #x)
#define OREACH_MEDIA_ALIGNOF(t) alignof(t)
extern "C" {
#else
#define OREACH_MEDIA_ASSERT(x) _Static_assert((x), #x)
#define OREACH_MEDIA_ALIGNOF(t) _Alignof(t)
#endif
'''

def generate():
    c=C_START
    r='''// SPDX-License-Identifier: AGPL-3.0-only
// 由 tools/generate_abi.py 生成；平台无关的原生边界，不包装所有权。
#![allow(non_camel_case_types)]
#[cfg(not(target_pointer_width = "64"))]
compile_error!("媒体 ABI v1 只支持 64 位目标");
'''
    for n,v in CONSTANTS.items():
        c+=f'#define OREACH_MEDIA_{n} ({v})\n'
        rust_constant_type='u32' if n=='ABI_VERSION' or n.startswith(('CODEC_','FRAME_','PLATFORM_','EVENT_','VIDEO_CAP_','AUDIO_CAP_','STAGE_')) else 'i32'
        r+=f'pub const {n}: {rust_constant_type} = {v};\n'
    c+='\n'
    for n in STRUCTS: c+=f'typedef struct {c_name(n)} {c_name(n)};\n'
    c+='\n'
    for n,(ret,fields) in CALLBACKS.items():
        c+=f'typedef {c_type(ret)} (OREACH_MEDIA_CALL *{c_name(n)})('+', '.join(c_decl(k,t) for k,t in fields)+');\n'
        args=', '.join(f'{k}: {rust_type(t)}' for k,t in fields)
        return_type='' if ret=='void' else f' -> {rust_type(ret)}'
        r+=f'pub type {n} = Option<unsafe extern "C" fn({args}){return_type}>;\n'
    sizes=layouts()
    for n,fields in STRUCTS.items():
        c+=f'\nstruct {c_name(n)} {{\n'+''.join(f'    {c_decl(k,t)};\n' for k,t in fields)+'};\n'
        r+=f'\n#[derive(Clone, Copy)]\n#[repr(C)]\npub struct {n} {{\n'+''.join(f'    pub {k}: {rust_type(t)},\n' for k,t in fields)+'}\n'
        size,alignment,offsets=sizes[n]
        c+=f'OREACH_MEDIA_ASSERT(sizeof({c_name(n)}) == {size});\nOREACH_MEDIA_ASSERT(OREACH_MEDIA_ALIGNOF({c_name(n)}) == {alignment});\n'
        r+=f'const _: () = assert!(core::mem::size_of::<{n}>() == {size});\nconst _: () = assert!(core::mem::align_of::<{n}>() == {alignment});\n'
        for field,offset in offsets.items():
            c+=f'OREACH_MEDIA_ASSERT(offsetof({c_name(n)}, {field}) == {offset});\n'
            r+=f'const _: () = assert!(core::mem::offset_of!({n}, {field}) == {offset});\n'
    c+='\n/* 函数实现归对应协议、平台或 ffi 任务；本头不提供占位实现。 */\n'
    r+='\nextern "C" {\n'
    for n,ret,fields in FUNCTIONS:
        symbol='oreach_media_'+n+'_v1'
        c+=f'OREACH_MEDIA_API {c_type(ret)} OREACH_MEDIA_CALL {symbol}('+', '.join(c_decl(k,t) for k,t in fields)+');\n'
        r+=f'    pub fn {symbol}('+', '.join(f'{k}: {rust_type(t)}' for k,t in fields)+f') -> {rust_type(ret)};\n'
    r+='}\n'
    c+='\n#if defined(__cplusplus)\n}\n#endif\n#endif\n'
    # 通过 C11/C++17 与 Rust 实际编译检查每个字段，编译只能在云端执行。
    r = subprocess.run(['rustfmt', '--edition', '2021', '--emit', 'stdout'], input=r, text=True, capture_output=True, check=True).stdout
    return {HEADER:c,ROOT/'src/native.rs':r}

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--check',action='store_true');args=parser.parse_args()
    stale=[]
    for path,content in generate().items():
        if args.check:
            if not path.exists() or path.read_bytes()!=content.encode(): stale.append(str(path))
        else: path.write_bytes(content.encode())
    if stale: raise SystemExit('ABI 生成物漂移：\n'+'\n'.join(stale))
    print('C/Rust ABI 生成物一致' if args.check else '已生成 C/Rust ABI')
