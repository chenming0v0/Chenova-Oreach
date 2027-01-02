# SPDX-License-Identifier: AGPL-3.0-only
"""从同一字段表生成 Rust DTO 与 JSON Schema；--check 只读检查漂移。"""
import argparse
import subprocess
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MODELS = {}
GROUPS = {}

def model(group, name, fields):
    MODELS[name] = ('struct', fields)
    GROUPS.setdefault(group, []).append(name)

def enum(group, name, variants):
    MODELS[name] = ('enum', variants.split())
    GROUPS.setdefault(group, []).append(name)

def tagged(group, name, variants, tag='kind'):
    MODELS[name] = ('tagged', (tag, variants))
    GROUPS.setdefault(group, []).append(name)

# 字段格式：Rust 类型、可选的 schema 约束。Option 字段必须显式给 null。
def f(ty, **rules):
    return (ty, rules)

def snake(value):
    return re.sub(r'(?<!^)(?=[A-Z])', '_', value).lower()

IDS = ['MediaSessionId', 'WireMediaId', 'SurfaceId', 'CaptureId', 'PlatformToken',
       'OperationId', 'RouteId', 'Generation']
enum('types', 'MediaRole', 'Host Client')
enum('types', 'VideoCodec', 'H264 Hevc Av1')
enum('types', 'AudioMode', 'Muted Stereo Surround51 Surround71')
enum('types', 'RouteKind', 'Quic Tailnet')
enum('types', 'MediaChannel', 'Http Https Rtsp Video Control Audio')
enum('types', 'StopReason', 'User Cancelled PeerClosed TransportLost SurfaceLost CaptureRevoked Shutdown Failed')
enum('types', 'MediaStage', 'Request Authorization Permission HostPrepare Route Pairing AppList Launch Negotiation Decode Present Audio Input Stop Registry')
enum('types', 'MediaErrorCode', 'InvalidInput Unsupported Busy Unauthorized StaleGeneration StaleHandle InvalidState PermissionDenied PermissionRequired CaptureUnavailable DecoderUnavailable AudioUnavailable PortInUse MtuUnsupported PairingFailed PairingCancelled PairingAmbiguous CertificateChanged AppNotFound Timeout Cancelled TransportClosed QueueFull NativeFailure Io Internal')
model('types', 'MediaError', {'code': 'MediaErrorCode', 'stage': 'MediaStage', 'detail': f('String', maxLength=512), 'retryable': 'bool', 'upstream_code': 'Option<i32>'})
model('types', 'LeaseDescriptor', {'id': f('String', minLength=1, maxLength=128), 'peer_device_id': f('String', minLength=1, maxLength=256), 'generation': 'Generation'})
model('types', 'MediaContext', {'media_id': 'MediaSessionId', 'wire_media_id': 'WireMediaId', 'session_id': 'String', 'generation': 'Generation'})
model('types', 'ChannelPorts', {'http': 'u16', 'https': 'u16', 'rtsp': 'u16', 'video': 'u16', 'control': 'u16', 'audio': 'u16'})
model('types', 'LocalGameStreamEndpoint', {'schema_version': 'SchemaVersion', 'address': 'std::net::IpAddr', 'base_port': f('u16', minimum=6, maximum=65514), 'ports': 'ChannelPorts'})
model('types', 'StreamOptions', {'width': f('u32', minimum=1, maximum=32767), 'height': f('u32', minimum=1, maximum=32767), 'fps': f('u32', minimum=1, maximum=240), 'bitrate_kbps': f('u32', minimum=1), 'codec': 'VideoCodec', 'bit_depth': f('u8', enum=[8,10]), 'hdr': 'bool', 'audio': 'AudioMode', 'packet_size': f('u32', minimum=256, maximum=1024, multipleOf=16)})
model('types', 'HostOptions', {'display_id': f('String', minLength=1), 'capture_id': 'Option<CaptureId>', 'audio': 'AudioMode', 'allow_input': 'bool'})
model('types', 'Application', {'app_id': f('u32', minimum=1), 'app_name': f('String', minLength=1)})
model('types', 'AppSelection', {'app_id': f('Option<u32>', anyOf=[{'type':'integer','minimum':1,'maximum':4294967295},{'type':'null'}]), 'app_name': f('String', minLength=1)})
model('types', 'MediaOffer', {'schema_version': 'SchemaVersion', 'media_id': 'WireMediaId', 'session_id': 'String', 'generation': 'Generation', 'role': f('MediaRole', const='host'), 'protocol': f('String', const='gamestream'), 'base_port': f('u16', minimum=6, maximum=65514), 'server_certificate_sha256': f('String', pattern='^[0-9a-f]{64}$'), 'app': 'AppSelection', 'display': 'DisplayInfo', 'codecs': f('Vec<CodecCapability>', minItems=1), 'input': 'InputCapabilities', 'audio': 'AudioCapabilities'})
model('types', 'HostPrepared', {'schema_version': 'SchemaVersion', 'context': 'MediaContext', 'endpoint': 'LocalGameStreamEndpoint', 'offer': 'MediaOffer'})
model('types', 'RouteDescriptor', {'schema_version': 'SchemaVersion', 'route_id': 'RouteId', 'context': 'MediaContext', 'kind': 'RouteKind', 'endpoint': 'LocalGameStreamEndpoint', 'max_datagram_size': 'Option<u32>'})
model('types', 'RouteOpenRequest', {'context': 'MediaContext', 'role': 'MediaRole', 'kind': 'RouteKind', 'offer': 'MediaOffer', 'local_endpoint': 'LocalGameStreamEndpoint'})
model('types', 'TcpRouteHeader', {'schema_version': 'SchemaVersion', 'media_id': 'WireMediaId', 'generation': 'Generation', 'channel': f('MediaChannel', enum=['http','https','rtsp'])})

enum('capabilities', 'PermissionState', 'NotRequired Granted Required Denied Revoked')
model('capabilities', 'PermissionCapability', {'name': 'String', 'state': 'PermissionState'})
model('capabilities', 'CodecCapability', {'codec': 'VideoCodec', 'max_width': 'u32', 'max_height': 'u32', 'max_fps': 'u32', 'bit_depths': 'Vec<u8>', 'hdr': 'bool', 'hardware': 'bool', 'implementation': 'String'})
model('capabilities', 'InputCapabilities', {'relative_mouse': 'bool', 'absolute_mouse': 'bool', 'mouse_buttons': 'bool', 'scroll': 'bool', 'raw_keyboard': 'bool', 'text': 'bool', 'touch': 'bool', 'tap': 'bool', 'drag': 'bool', 'global_back': 'bool', 'global_home': 'bool', 'requires_accessibility': 'bool'})
model('capabilities', 'AudioCapabilities', {'playback': 'bool', 'system_capture': 'bool', 'modes': 'Vec<AudioMode>', 'sample_rates': 'Vec<u32>'})
model('capabilities', 'DisplayInfo', {'display_id': 'String', 'name': 'String', 'x': 'i32', 'y': 'i32', 'width': f('u32', minimum=1), 'height': f('u32', minimum=1), 'rotation_degrees': f('u32', enum=[0,90,180,270]), 'scale_milli': f('u32', minimum=1), 'virtual_display': 'bool', 'input_mappable': 'bool'})
model('capabilities', 'RoleCapabilities', {'compiled': 'bool', 'available': 'bool', 'reason': 'Option<MediaError>', 'permissions': 'Vec<PermissionCapability>', 'max_sessions': 'u32', 'codecs': 'Vec<CodecCapability>', 'input': 'InputCapabilities', 'audio': 'AudioCapabilities', 'displays': 'Vec<DisplayInfo>'})
model('capabilities', 'MediaCapabilities', {'schema_version': 'SchemaVersion', 'host': 'RoleCapabilities', 'client': 'RoleCapabilities', 'routes': 'Vec<RouteKind>'})

enum('input', 'ButtonAction', 'Down Up')
enum('input', 'MouseButton', 'Left Middle Right X1 X2')
enum('input', 'TouchAction', 'Down Up Move Cancel CancelAll Hover HoverLeave')
mouse_position = {'x': f('f32', minimum=0,maximum=1), 'y': f('f32',minimum=0,maximum=1), 'reference_width': f('u16',minimum=1,maximum=32767), 'reference_height': f('u16',minimum=1,maximum=32767)}
tagged('input', 'InputEvent', {
 'MouseRelative': {'dx': 'i16', 'dy': 'i16'},
 'MouseAbsolute': mouse_position,
 'MouseVirtual': mouse_position,
 'MouseButton': {'button': 'MouseButton', 'action': 'ButtonAction'},
 'Wheel': {'horizontal': 'i16', 'vertical': 'i16'},
 'Key': {'virtual_key': f('u16',maximum=255), 'action':'ButtonAction', 'modifiers': f('u8',maximum=15), 'extended':'bool', 'non_normalized':'bool'},
 'Utf8Text': {'text': f('String',minLength=1,maxLength=1024, pattern='^[^\\u0000]+$')},
 'Touch': {'action':'TouchAction','pointer_id':'u32','x':f('f32',minimum=0,maximum=1),'y':f('f32',minimum=0,maximum=1),'pressure':f('f32',minimum=0,maximum=1),'contact_major':f('f32',minimum=0,maximum=1),'contact_minor':f('f32',minimum=0,maximum=1),'rotation_degrees':f('Option<u16>', anyOf=[{'type':'integer','minimum':0,'maximum':360},{'type':'null'}])},
 'ReleaseAll': {},
})
model('input', 'InputBatchRequest', {'schema_version':'SchemaVersion','media_id':'MediaSessionId','generation':'Generation','events':f('Vec<InputEvent>',minItems=1,maxItems=32)})
model('input', 'InputAccepted', {'schema_version':'SchemaVersion','accepted_count':'u32'})

model('pairing', 'AttemptKey', {'media_id':'MediaSessionId','generation':'Generation','attempt_id':f('String',minLength=1,maxLength=128)})
model('pairing', 'PairPrepare', {'client_unique_id':f('String',minLength=1,maxLength=128),'client_name':f('String',minLength=1,maxLength=128),'client_certificate':f('String',minLength=1,maxLength=16384)})
tagged('pairing', 'PairingPayload', {'Prepare':{'request':'PairPrepare'},'Armed':{'server_certificate':f('String',minLength=1,maxLength=16384)},'Completed':{'success':'bool','error':'Option<MediaError>'},'Cancel':{'reason':'StopReason'}}, tag='kind')
model('pairing', 'PairingMessage', {'schema_version':'SchemaVersion','session_id':'String','media_id':'WireMediaId','generation':'Generation','attempt_id':f('String',minLength=1,maxLength=128),'payload':'PairingPayload'})

enum('events', 'MediaPhase', 'Idle AwaitingPermission PreparingHost Pairing Negotiating WaitingForFrame Streaming HostActive Stopping Closed')
enum('events', 'OperationKind', 'HostPrepare ClientStart Pair Stop Cancel')
enum('events', 'OperationState', 'Pending Succeeded Failed Cancelled')
model('events', 'OperationSnapshot', {'operation_id':'OperationId','media_id':'MediaSessionId','generation':'Generation','kind':'OperationKind','state':'OperationState','error':'Option<MediaError>'})
model('events', 'VideoReceiveStatistics', {'window_start_us':'u64','window_end_us':'u64','expected_packets':'u64','received_packets':'u64','missing_packets':'u64','received_bytes':'u64','recovered_bytes':'u64','out_of_order_packets':'u64','late_packets':'u64','recovered_blocks':'u64','completed_blocks':'u64','failed_blocks':'u64','timed_out_frames':'u64','current_gap':'u32','longest_gap':'u32'})
model('events', 'ClientReceptionStatistics', {'stream_instance':'u64','width':'u32','height':'u32','video_bytes':'u64','sample_monotonic_us':'u64','round_trip_ms':'Option<u32>','packet_loss_percent':'Option<f32>','local_cursor':'Option<bool>','video_receive':'Option<VideoReceiveStatistics>'})
model('events', 'PresentationTimingStatistics', {'window_start_us':'u64','window_end_us':'u64','interval_count':'u64','p50_interval_us':'u64','p95_interval_us':'u64','p99_interval_us':'u64','max_interval_us':'u64','stall_over_100ms':'u64','source_frame_index_gaps':'u64'})
model('events', 'MediaStatistics', {'frames_received':'u64','frames_decoded':'u64','frames_presented':'u64','last_presented_pts_us':'Option<u64>','last_presented_monotonic_us':'Option<u64>','audio_packets_received':'u64','audio_frames_decoded':'u64','audio_frames_played':'u64','audio_frames_captured':'u64','video_packets_dropped':'u64','oversize_datagrams':'u64','video_queue_age_us':'u64','decoder_name':'Option<String>','encoder_name':'Option<String>','audio_source':'Option<String>','reception':'Option<ClientReceptionStatistics>','presentation_timing':'Option<PresentationTimingStatistics>'})
model('events', 'MediaSnapshot', {'schema_version':'SchemaVersion','context':'MediaContext','role':'MediaRole','phase':'MediaPhase','last_seq':'u64','operation':'OperationSnapshot','route':'Option<RouteDescriptor>','selected_app':'Option<Application>','display':'Option<DisplayInfo>','statistics':'MediaStatistics','error':'Option<MediaError>'})
tagged('events', 'MediaEventKind', {
 'PhaseChanged':{'phase':'MediaPhase'},'PermissionRequired':{'permissions':'Vec<PermissionCapability>'},
 'HostReady':{'offer':'MediaOffer'},'HostActive':{},'PairingArmed':{'attempt_id':'String'},'PairingCompleted':{'attempt_id':'String','success':'bool','error':'Option<MediaError>'},
 'ApplicationSelected':{'app':'Application'},'ConnectionStarted':{},
 'FirstFramePresented':{'frame_index':'u64','pts_us':'u64','monotonic_us':'u64'},
 'Statistics':{'statistics':'MediaStatistics'},'OperationCompleted':{'operation':'OperationSnapshot'},'Error':{'error':'MediaError'},'Closed':{'reason':'StopReason'},
})
model('events', 'MediaEvent', {'schema_version':'SchemaVersion','seq':'u64','context':'MediaContext','operation_id':'Option<OperationId>','event':'MediaEventKind'})
model('events', 'EventsRequest', {'schema_version':'SchemaVersion','after_seq':'u64','max':f('u32',minimum=1,maximum=64)})
model('events', 'EventsResponse', {'schema_version':'SchemaVersion','events':f('Vec<MediaEvent>',maxItems=64),'oldest_seq':'u64','latest_seq':'u64','next_after_seq':'u64','gap':'bool'})

model('requests', 'VersionRequest', {'schema_version':'SchemaVersion'})
model('requests', 'HostPrepareRequest', {'schema_version':'SchemaVersion','session_id':'String','generation':'Generation','options':'HostOptions'})
model('requests', 'ClientStartRequest', {'schema_version':'SchemaVersion','session_id':'String','generation':'Generation','offer':'MediaOffer','surface_id':'SurfaceId','options':'StreamOptions'})
model('requests', 'MediaTarget', {'schema_version':'SchemaVersion','media_id':'MediaSessionId','generation':'Generation'})
model('requests', 'CancelRequest', {'schema_version':'SchemaVersion','operation_id':'OperationId'})
model('requests', 'OperationAccepted', {'schema_version':'SchemaVersion','operation_id':'OperationId','media_id':'MediaSessionId','generation':'Generation'})
model('requests', 'OperationReceipt', {'schema_version':'SchemaVersion','operation_id':'OperationId','media_id':'MediaSessionId','generation':'Generation','state':'OperationState'})
model('requests', 'RequestFailure', {'schema_version':'SchemaVersion','error':'MediaError'})
# 原生低频配置与业务请求共享字段定义，密钥只通过安全存储回调传递。
model('requests', 'NativeClientConfiguration', {'schema_version':'SchemaVersion','context':'MediaContext','endpoint':'LocalGameStreamEndpoint','offer':'MediaOffer','options':'StreamOptions','client_unique_id':'String','secret_namespace':'String'})
model('requests', 'NativePairRequest', {'schema_version':'SchemaVersion','attempt':'AttemptKey','client_unique_id':'String','server_certificate':f('String',minLength=1,maxLength=16384)})
model('requests', 'ListAppsResponse', {'schema_version':'SchemaVersion','apps':'Vec<Application>'})
model('requests', 'NativeLaunchRequest', {'schema_version':'SchemaVersion','app':'Application','resume':'bool'})
model('requests', 'NativeHostPrepare', {'schema_version':'SchemaVersion','context':'MediaContext','endpoint':'LocalGameStreamEndpoint','options':'HostOptions','private_state_dir':f('String',minLength=1)})
model('requests', 'NativeHostArm', {'schema_version':'SchemaVersion','attempt':'AttemptKey','request':'PairPrepare'})
model('requests', 'NativeAttemptRequest', {'schema_version':'SchemaVersion','attempt':'AttemptKey'})

PRIMITIVES = {'String':{'type':'string'},'bool':{'type':'boolean'},'u8':{'type':'integer','minimum':0,'maximum':255},'u16':{'type':'integer','minimum':0,'maximum':65535},'u32':{'type':'integer','minimum':0,'maximum':4294967295},'u64':{'type':'integer','minimum':0,'maximum':18446744073709551615},'i16':{'type':'integer','minimum':-32768,'maximum':32767},'i32':{'type':'integer','minimum':-2147483648,'maximum':2147483647},'f32':{'type':'number'},'std::net::IpAddr':{'type':'string','anyOf':[{'format':'ipv4'},{'format':'ipv6'}]}}

def parts(spec):
    return (spec,{}) if isinstance(spec,str) else spec

def schema_type(ty):
    if ty.startswith('Option<'):
        return {'anyOf':[schema_type(ty[7:-1]),{'type':'null'}]}
    if ty.startswith('Vec<'):
        return {'type':'array','items':schema_type(ty[4:-1])}
    return dict(PRIMITIVES[ty]) if ty in PRIMITIVES else {'$ref':f'#/$defs/{ty}'}

def object_schema(fields):
    return {'type':'object','additionalProperties':False,'required':list(fields),
            'properties':{n:dict(schema_type(parts(v)[0]),**parts(v)[1]) for n,v in fields.items()}}

PREAMBLE = '// SPDX-License-Identifier: AGPL-3.0-only\n// 由 tools/generate_models.py 生成；修改字段表后重新生成。\nuse crate::*;\nuse serde::{Deserialize, Serialize};\n\n'
DERIVE = '#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]\n'

OPTIONAL_FIELDS = {('MediaStatistics', 'reception'), ('MediaStatistics', 'presentation_timing'), ('MediaSnapshot', 'display'), ('ClientReceptionStatistics', 'local_cursor'), ('ClientReceptionStatistics', 'video_receive')}

def generate():
    defs = {name:{'type':'integer','minimum':1,'maximum':18446744073709551615} for name in IDS}
    defs['SchemaVersion']={'type':'integer','const':1}
    files={}
    for group,names in GROUPS.items():
        text = PREAMBLE
        if group=='types':
            # 手写原语与生成模型分离，避免覆盖校验逻辑。
            text += 'pub use crate::validation::SchemaVersion;\n\n'
            for name in IDS:
                text += f'#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]\n#[serde(transparent)]\n#[repr(transparent)]\npub struct {name}(pub std::num::NonZeroU64);\n\n'
        for name in names:
            kind,data=MODELS[name]
            if kind=='struct':
                text += DERIVE + '#[serde(deny_unknown_fields)]\n' + f'pub struct {name} {{\n'
                for field,spec in data.items():
                    ty,_=parts(spec)
                    # 默认的 Option 缺字段行为会与 schema 的必填 null 不一致。
                    if (name, field) in OPTIONAL_FIELDS:
                        text += '    #[serde(default, skip_serializing_if = "Option::is_none")]\n'
                    elif ty.startswith('Option<'):
                        text += '    #[serde(deserialize_with = "crate::validation::required_option")]\n'
                    text += f'    pub {field}: {ty},\n'
                text += '}\n\n'
                defs[name]=object_schema(data)
                for owner, field in OPTIONAL_FIELDS:
                    if name == owner: defs[name]['required'].remove(field)
            elif kind=='enum':
                text += '#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]\n#[serde(rename_all = "snake_case")]\n' + f'pub enum {name} {{\n'
                text += ''.join(f'    {v},\n' for v in data) + '}\n\n'
                defs[name]={'type':'string','enum':[snake(v) for v in data]}
            else:
                tag,variants=data
                text += DERIVE+f'#[serde(tag = "{tag}", rename_all = "snake_case", deny_unknown_fields)]\npub enum {name} {{\n'
                choices=[]
                for variant,fields in variants.items():
                    text += f'    {variant} {{\n'
                    for field,spec in fields.items():
                        ty,_=parts(spec)
                        if ty.startswith('Option<'):
                            text += '        #[serde(deserialize_with = "crate::validation::required_option")]\n'
                        text += f'        {field}: {ty},\n'
                    text += '    },\n'
                    obj=object_schema(fields)
                    obj['required'].insert(0,tag)
                    obj['properties']={tag:{'const':snake(variant)},**obj['properties']}
                    choices.append(obj)
                text += '}\n\n'
                defs[name]={'oneOf':choices}
        files[ROOT/'src'/f'{group}.rs']=subprocess.run(['rustfmt', '--edition', '2021', '--emit', 'stdout'], input=text, text=True, capture_output=True, check=True).stdout
    schema={'$schema':'https://json-schema.org/draft/2020-12/schema','$id':'urn:oreach:media:v1',
            'title':'Oreach media schema_version=1', '$defs':defs}
    # 每个入口显式引用定义，禁止把整份定义表当作任意对象的验证器。
    schema['oneOf']=[{'$ref':'#/$defs/ContractDocument'}]
    defs['ContractDocument']={'type':'object','additionalProperties':False,'required':['schema_version','type','value'],'properties':{'schema_version':{'$ref':'#/$defs/SchemaVersion'},'type':{'enum':list(MODELS)},'value':{}},'allOf':[{'if':{'properties':{'type':{'const':n}}},'then':{'properties':{'value':{'$ref':f'#/$defs/{n}'}}}} for n in MODELS]}
    files[ROOT/'schema/media-v1.schema.json']=json.dumps(schema,ensure_ascii=False,indent=2)+'\n'
    return files

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--check',action='store_true')
    args=parser.parse_args()
    stale=[]
    for path,content in generate().items():
        if args.check:
            if not path.exists() or path.read_bytes()!=content.encode(): stale.append(str(path))
        else:
            path.write_bytes(content.encode())
    if stale: raise SystemExit('生成物漂移：\n'+'\n'.join(stale))
    print('模型/schema 一致' if args.check else '已生成模型/schema')
