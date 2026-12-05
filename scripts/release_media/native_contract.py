# SPDX-License-Identifier: AGPL-3.0-only
"""正式装配需要的C/JNI导出集合。"""
REGISTRY = {'oreach_media_' + name + '_v1' for name in (
    'register_surface', 'register_capture', 'acquire_surface', 'acquire_capture',
    'unregister_surface', 'unregister_capture', 'release_platform_pin')}
TSNET = {'oreach_tsnet_' + name for name in ('abi_version', 'call', 'free', 'close', 'read', 'write', 'shutdown_write')}
CLIENT = {'oreach_media_client_' + name + '_v1' for name in (
    'create', 'configure', 'certificate', 'authenticate', 'list_apps', 'launch', 'start', 'input', 'interrupt', 'request_idr', 'stop', 'destroy')}
ANDROID_HOST_V1 = {'oreach_media_android_host_' + part + '_v1' for part in (
    'capabilities', 'create', 'prepare', 'snapshot', 'authorize_certificate',
    'cancel_pairing', 'interrupt', 'stop', 'destroy')}
ANDROID_HOST_PRIVATE = {'oreach_android_host_stream_command_v2'}
ANDROID_LIBS = {'liboreach_engine.so', 'liboreach_media_client.so', 'liboreach_android_host.so',
                'liboreach_android_media.so', 'liboreach_tsnet.so', 'liboreach_app_registry.so',
                'libc++_shared.so', 'libjnidispatch.so'}


def exports_for(name):
    if 'oreach_engine' in name:
        return REGISTRY
    if 'oreach_tsnet' in name:
        return TSNET
    if 'oreach_media_client' in name:
        return CLIENT
    if name == 'liboreach_android_host.so':
        return ANDROID_HOST_V1 | ANDROID_HOST_PRIVATE
    if 'oreach_windows_media' in name or 'oreach_android_media.so' in name:
        platform = 'windows' if 'windows' in name else 'android'
        symbols = {f'oreach_media_{platform}_sinks_{part}_v1' for part in ('capabilities', 'create', 'destroy')}
        symbols.add('oreach_windows_sinks_options_v1' if platform == 'windows' else 'oreach_media_android_sinks_options_v1')
        symbols.add(f'oreach_{platform}_sinks_observation_v2')
        if platform == 'android':
            symbols.add('JNI_OnLoad')
        return symbols
    if name == 'liboreach_app_registry.so':
        return {'Java_io_github_chenming0v0_oreach_android_media_RegistryNative_' + suffix
                for suffix in ('register', 'unregister')}
    return set()


def require_exports(name, exports):
    missing = exports_for(name) - set(exports)
    if missing:
        raise ValueError(f'{name}缺少真实C ABI：{sorted(missing)}')
