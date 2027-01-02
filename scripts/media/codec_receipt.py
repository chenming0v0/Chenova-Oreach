# SPDX-License-Identifier: AGPL-3.0-only
"""Temporary Windows release-codec receipt; never claims GPU playback from a list.

Run only on a GitHub-hosted Windows runner, after a cold beta_native build:
    python scripts/media/codec_receipt.py --output build/codec-receipt

Uses the just-built ffmpeg/ffprobe executables with DLLs copied from the actual
release client directory. Extracts three existing Moonlight single-frame samples
without network access. ffprobe -show_frames performs real default-decoder work;
AV1's native decoder may require a hardware context which ffprobe does not supply.
That outcome is a failed decode, NOT a successful hardware-decoding claim.
Explicit d3d11va/dxva2 attempts require hardware output frames; software fallback
cannot satisfy the receipt. Device initialization alone is not codec playback.
Only structured JSON is retained; raw tool logs never leave process memory.
No hashes, downloads, installations, source edits, or visible windows are used.
"""
import argparse
import ctypes
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
SAMPLE_SOURCE = Path('engine/client/windows/vendor/moonlight-qt/app/streaming/video/ffmpeg_videosamples.cpp')
SAMPLES = (
    ('h264', 'k_H264TestFrame', 'h264'),
    ('hevc', 'k_HEVCMainTestFrame', 'hevc'),
    ('av1', 'k_AV1Main8TestFrame', 'obu'),
)
# Only enabled/disabled component facts are exported, never entire config files.
CONFIG_NAMES = {
    'CONFIG_H264_DECODER', 'CONFIG_HEVC_DECODER', 'CONFIG_AV1_DECODER',
    'CONFIG_H264_PARSER', 'CONFIG_HEVC_PARSER', 'CONFIG_AV1_PARSER',
    'CONFIG_H264_DEMUXER', 'CONFIG_HEVC_DEMUXER', 'CONFIG_OBU_DEMUXER',
    'CONFIG_D3D11VA', 'CONFIG_DXVA2',
    'CONFIG_NULL_MUXER', 'CONFIG_WRAPPED_AVFRAME_ENCODER',
    *('CONFIG_' + codec + '_' + backend + '_HWACCEL'
      for codec in ('H264', 'HEVC', 'AV1')
      for backend in ('D3D11VA', 'D3D11VA2', 'DXVA2')),
}


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def build_path(value):
    path = (ROOT / value).resolve()
    if not path.is_relative_to((ROOT / 'build').resolve()):
        raise ValueError('Receipt inputs and outputs must stay inside this checkout/build')
    return path


def cloud_only():
    if not (os.name == 'nt' and os.environ.get('GITHUB_ACTIONS') == 'true'
            and os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted'
            and os.environ.get('RUNNER_OS') == 'Windows'
            and os.environ.get('RUNNER_ARCH') == 'X64'
            and os.environ.get('GITHUB_REPOSITORY') == 'chenming0v0/Chenova-Oreach'):
        raise RuntimeError('Receipt execution requires the real project GitHub-hosted Windows x64 runner')


def run_tool(runtime, executable, arguments, output, name):
    command = [str(runtime / executable), *map(str, arguments)]
    record = {'command': command, 'timeout_seconds': 45}
    env = dict(os.environ)
    # Executable-directory DLL search takes precedence; no alternate ffmpeg is used.
    env['PATH'] = str(runtime) + os.pathsep + env.get('PATH', '')
    try:
        completed = subprocess.run(command, cwd=runtime, env=env, stdin=subprocess.DEVNULL,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                   timeout=45, check=False,
                                   creationflags=subprocess.CREATE_NO_WINDOW)
        stdout, stderr = completed.stdout, completed.stderr
        record.update(returncode=completed.returncode, timed_out=False)
    except subprocess.TimeoutExpired as error:
        stdout, stderr = error.stdout or b'', error.stderr or b''
        record.update(returncode=None, timed_out=True)
    # Keep raw output in memory only; uploaded receipts must not include tool logs.
    record.update(stdout_bytes=len(stdout), stderr_bytes=len(stderr), raw_logs_retained=False)
    save(output / (name + '.command.json'), record)
    return record, stdout, stderr


def stage_runtime(native, packaged, output):
    prefix_bin = native / 'decoder-prefix/bin'
    runtime = output / 'runtime'
    runtime.mkdir()
    libraries = sorted(packaged.glob('*.dll'))
    if not libraries:
        raise RuntimeError('Actual packaged client DLL directory is absent or empty')
    prefix_libraries = sorted(prefix_bin.glob('*.dll'))
    if not prefix_libraries:
        raise RuntimeError('Cold-build decoder-prefix DLLs are absent; cannot establish this receipt source')
    checked = []
    for source in prefix_libraries:
        release = packaged / source.name
        if not release.is_file() or release.stat().st_size != source.stat().st_size:
            raise RuntimeError('Prefix/release DLL name or size mismatch: ' + source.name)
        checked.append({'name': source.name, 'prefix_bytes': source.stat().st_size,
                        'packaged_bytes': release.stat().st_size})
    for prefix in ('avcodec-', 'avutil-', 'avformat-'):
        if len(list(packaged.glob(prefix + '*.dll'))) != 1:
            raise RuntimeError('Require one unambiguous release DLL for ' + prefix)
    records = []
    for source in libraries:
        destination = runtime / source.name
        shutil.copy2(source, destination)
        records.append({'name': source.name, 'bytes': destination.stat().st_size,
                        'copied_from': source.relative_to(ROOT).as_posix()})
    for name in ('ffmpeg.exe', 'ffprobe.exe'):
        source = prefix_bin / name
        if not source.is_file():
            raise RuntimeError('Cold-build tool is missing: ' + name)
        shutil.copy2(source, runtime / name)
        records.append({'name': name, 'bytes': source.stat().st_size,
                        'copied_from': source.relative_to(ROOT).as_posix()})
    save(output / 'runtime-files.json', {
        'method': 'direct copy from actual packaged release DLL directory; names/sizes only, no hash comparison',
        'prefix_release_sizes': checked, 'files': records,
        'limitation': 'Names and sizes are not a cryptographic identity assertion; tools and DLLs must come from this same cold build.',
    })
    return runtime


def component_receipt(native, output):
    source = native / 'decoder-deps/ffmpeg-source'
    found, files = {}, []
    for name in ('config_components.h', 'config.h'):
        path = source / name
        if path.is_file():
            files.append(path.relative_to(ROOT).as_posix())
            for key, value in re.findall(r'^#define\s+(CONFIG_[A-Z0-9_]+)\s+([01])\s*$',
                                         path.read_text(encoding='utf-8'), re.M):
                if key in CONFIG_NAMES:
                    found[key] = int(value)
    required = {
        'CONFIG_H264_DECODER', 'CONFIG_HEVC_DECODER', 'CONFIG_AV1_DECODER',
        'CONFIG_H264_PARSER', 'CONFIG_HEVC_PARSER', 'CONFIG_AV1_PARSER',
        'CONFIG_H264_DEMUXER', 'CONFIG_HEVC_DEMUXER', 'CONFIG_OBU_DEMUXER',
        'CONFIG_NULL_MUXER', 'CONFIG_WRAPPED_AVFRAME_ENCODER',
    }
    result = {'source_files': files, 'components': dict(sorted(found.items())),
              'undefined_whitelist_names': sorted(CONFIG_NAMES - found.keys()),
              'required_decoder_parser_demuxer_enabled': all(found.get(key) == 1 for key in required),
              'note': 'Compile-time flags only; not proof of an available GPU or a decoded/presented frame.'}
    save(output / 'components.json', result)
    return result


def extract_samples(output):
    text = (ROOT / SAMPLE_SOURCE).read_text(encoding='utf-8')
    fixtures = output / 'samples'
    fixtures.mkdir()
    result = []
    for codec, symbol, demuxer in SAMPLES:
        matches = re.findall(r'const uint8_t FFmpegVideoDecoder::' + re.escape(symbol)
                             + r'\[\]\s*=\s*\{([^}]+)\};', text, re.S)
        if len(matches) != 1:
            raise RuntimeError('Missing or ambiguous checked-in Moonlight sample: ' + symbol)
        tokens = re.findall(r'0x([0-9a-fA-F]{2})', matches[0])
        leftover = re.sub(r'0x[0-9a-fA-F]{2}|[\s,]', '', matches[0])
        if not tokens or leftover:
            raise RuntimeError('Unexpected fixture initializer: ' + symbol)
        data = bytes(int(token, 16) for token in tokens)
        path = fixtures / (codec + '.' + demuxer)
        path.write_bytes(data)
        result.append({'codec': codec, 'demuxer': demuxer, 'path': path,
                       'source': SAMPLE_SOURCE.as_posix(), 'symbol': symbol,
                       'bytes': len(data), 'expected_width': 1280, 'expected_height': 720,
                       'kind': 'existing upstream Moonlight SDR8 single-frame decoder sample; not session footage'})
    save(output / 'samples.json', [{**row, 'path': row['path'].relative_to(output).as_posix()} for row in result])
    return result


def hardware_devices(runtime, output):
    results = []
    with os.add_dll_directory(str(runtime)):
        dll = next(runtime.glob('avutil-*.dll'))
        util = ctypes.WinDLL(str(dll))
        util.av_hwdevice_find_type_by_name.argtypes = [ctypes.c_char_p]
        util.av_hwdevice_find_type_by_name.restype = ctypes.c_int
        util.av_hwdevice_ctx_create.argtypes = [ctypes.POINTER(ctypes.c_void_p), ctypes.c_int,
                                               ctypes.c_char_p, ctypes.c_void_p, ctypes.c_int]
        util.av_hwdevice_ctx_create.restype = ctypes.c_int
        util.av_buffer_unref.argtypes = [ctypes.POINTER(ctypes.c_void_p)]
        util.av_buffer_unref.restype = None
        util.av_strerror.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_size_t]
        util.av_strerror.restype = ctypes.c_int
        for name in ('d3d11va', 'dxva2'):
            kind = util.av_hwdevice_find_type_by_name(name.encode('ascii'))
            reference = ctypes.c_void_p()
            row = {'backend': name, 'type_id': kind, 'available': False,
                   'evidence_scope': 'device initialization only; not a codec-specific decode, adapter identity or throughput test'}
            try:
                if kind:
                    status = util.av_hwdevice_ctx_create(ctypes.byref(reference), kind, None, None, 0)
                    row.update(returncode=status, available=status >= 0 and bool(reference.value))
                    if status < 0:
                        message = ctypes.create_string_buffer(512)
                        util.av_strerror(status, message, len(message))
                        row['error'] = message.value.decode('utf-8', errors='replace')
                else:
                    row['error'] = 'backend is not compiled into this avutil'
            finally:
                if reference.value:
                    util.av_buffer_unref(ctypes.byref(reference))
            results.append(row)
    save(output / 'hardware-devices.json', results)
    return results


def decode_sample(runtime, sample, output):
    codec = sample['codec']
    command, stdout, _ = run_tool(runtime, 'ffprobe.exe', [
        '-hide_banner', '-v', 'warning', '-err_detect', 'explode',
        '-f', sample['demuxer'], '-codec_whitelist', codec,
        '-select_streams', 'v:0', '-show_frames', '-show_streams', '-show_error',
        '-show_entries', 'frame=media_type,width,height,pix_fmt,pict_type:stream=codec_name,codec_type,width,height',
        '-of', 'json', sample['path'],
    ], output, codec + '-decode')
    result = {'codec': codec, 'decode_command': codec + '-decode.command.json',
              'default_decoder_attempted': True, 'decoded': False, 'decoded_frames': 0,
              'hardware_decode_verified': False, 'render_present_verified': False,
              'limitation': 'ffprobe default decoding does not provide an AV1 hardware context; native AV1 may fail even when compiled. Device initialization is a separate observation.'}
    try:
        parsed = json.loads(stdout)
        frames = [frame for frame in parsed.get('frames', []) if frame.get('media_type') == 'video']
        streams = parsed.get('streams', [])
        valid = [frame for frame in frames if frame.get('width') == sample['expected_width']
                 and frame.get('height') == sample['expected_height'] and frame.get('pix_fmt')]
        matching_stream = any(stream.get('codec_name') == codec for stream in streams)
        result.update(decoded_frames=len(frames), matching_size_frames=len(valid), frames=frames,
                      streams=streams, decoded=command['returncode'] == 0 and bool(valid) and matching_stream)
        if parsed.get('error'):
            result['decoder_error'] = parsed['error']
    except (ValueError, TypeError) as error:
        result['error'] = 'No valid decoded-frame JSON: ' + str(error)
    save(output / (codec + '-result.json'), result)
    return result


def hardware_decode(runtime, sample, backend, device, decoders, components, output):
    codec = sample['codec']
    name = codec + '-' + backend + '-decode'
    flags = components['components']
    suffixes = ('D3D11VA', 'D3D11VA2') if backend == 'd3d11va' else ('DXVA2',)
    backend_flags = {key: flags.get('CONFIG_' + codec.upper() + '_' + key + '_HWACCEL')
                     for key in suffixes}
    compiled = any(value == 1 for value in backend_flags.values())
    result = {'codec': codec, 'backend': backend, 'attempted': False, 'decoded': False,
              'decoder_listed': codec in decoders, 'codec_backend_compiled': compiled,
              'codec_backend_flags': backend_flags, 'device_available': device.get('available'),
              'actual_output_frame_count': 0, 'hardware_decode_verified': False,
              'render_present_verified': False,
              'evidence_scope': 'one existing sample frame; not app playback, adapter identity or throughput'}
    if codec not in decoders:
        result['classification'] = 'decoder_not_compiled_or_decoder_list_unavailable'
    elif not compiled:
        result['classification'] = ('codec_backend_not_compiled' if all(
            value is not None for value in backend_flags.values()) else 'codec_backend_not_established')
    elif not device:
        result['classification'] = 'hardware_device_status_unknown'
    elif not device.get('available'):
        result['classification'] = 'hardware_device_unavailable'
        result['device_error'] = device.get('error', 'device initialization was not established')
    else:
        pixel_format = 'd3d11' if backend == 'd3d11va' else 'dxva2_vld'
        command, stdout, stderr = run_tool(runtime, 'ffmpeg.exe', [
            '-hide_banner', '-nostdin', '-v', 'verbose', '-xerror',
            '-hwaccel', backend, '-hwaccel_output_format', pixel_format,
            '-err_detect', 'explode', '-f', sample['demuxer'], '-codec_whitelist', codec,
            '-c:v', codec, '-i', sample['path'], '-map', '0:v:0', '-an', '-sn', '-dn',
            '-frames:v', '1', '-c:v', 'wrapped_avframe', '-pix_fmt', pixel_format,
            '-progress', 'pipe:1', '-nostats', '-f', 'null', 'NUL',
        ], output, name)
        counts = [int(value) for value in re.findall(r'^frame=\s*(\d+)\s*$',
                                                    stdout.decode('utf-8', errors='replace'), re.M)]
        # The output encoder must actually receive hardware surfaces, not software
        # frames. No hwupload filter is present, so software fallback cannot qualify.
        size = str(sample['expected_width']) + 'x' + str(sample['expected_height'])
        output_format_verified = any(
            re.search(r'^\s*Stream #0:0(?:\([^)]*\))?: Video: wrapped_avframe\b', line)
            and re.search(r'\b' + re.escape(pixel_format) + r'\b', line)
            and re.search(r'\b' + re.escape(size) + r'\b', line)
            for line in stderr.decode('utf-8', errors='replace').splitlines())
        frame_count = max(counts, default=0)
        verified = command['returncode'] == 0 and frame_count > 0 and output_format_verified
        result.update(attempted=True, decoded=verified, hardware_decode_verified=verified,
                      classification='hardware_sample_decoded' if verified else 'hardware_decode_failed',
                      actual_output_frame_count=frame_count, output_hardware_format=pixel_format,
                      output_hardware_format_verified=output_format_verified,
                      expected_width=sample['expected_width'], expected_height=sample['expected_height'],
                      command=name + '.command.json')
    save(output / (name + '-result.json'), result)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--native-root', default='build/beta-native')
    parser.add_argument('--packaged-root', default='build/beta-image/ChenovaOreachControl/app/resources/native')
    parser.add_argument('--output', default='build/codec-receipt')
    args = parser.parse_args()
    cloud_only()
    native, packaged, output = map(build_path, (args.native_root, args.packaged_root, args.output))
    if (output == native or output == packaged or output in native.parents or output in packaged.parents
            or native in output.parents or packaged in output.parents):
        raise ValueError('Receipt output must not overlap the release build inputs')
    output.mkdir(parents=True, exist_ok=False)
    receipt = {'schema': 'oreach-windows-codec-receipt-v1', 'status': 'blocked',
               'created_utc': datetime.now(timezone.utc).isoformat(),
               'source_sha': os.environ.get('GITHUB_SHA'), 'run_id': os.environ.get('GITHUB_RUN_ID'),
               'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
               'scope': 'actual release DLL default and explicit hardware decoding of three existing single-frame samples; not app/session playback',
               'raw_logs_retained': False,
               'all_codecs_decoded': False, 'hardware_codec_decode_verified': {},
               'gpu_performance_verified': False, 'screen_present_verified': False}
    try:
        runtime = stage_runtime(native, packaged, output)
        components = component_receipt(native, output)
        decoders = set()
        for label, arguments in (
                ('ffmpeg-version', ['-version']), ('ffprobe-version', ['-version']),
                ('decoders', ['-hide_banner', '-decoders']),
                ('hwaccels', ['-hide_banner', '-hwaccels'])):
            command, stdout, _ = run_tool(runtime, 'ffprobe.exe' if label == 'ffprobe-version' else 'ffmpeg.exe',
                                       arguments, output, label)
            if label == 'decoders' and command['returncode'] == 0:
                decoders = set(re.findall(r'^\s*V\S*\s+(h264|hevc|av1)\s',
                                          stdout.decode('utf-8', errors='replace'), re.M))
        try:
            receipt['hardware_devices'] = hardware_devices(runtime, output)
        except (OSError, AttributeError, StopIteration) as error:
            receipt['hardware_device_error'] = str(error)
        devices = {row['backend']: row for row in receipt.get('hardware_devices', [])}
        results = []
        for sample in extract_samples(output):
            row = decode_sample(runtime, sample, output)
            attempts = [hardware_decode(runtime, sample, backend, devices.get(backend, {}),
                                        decoders, components, output) for backend in ('d3d11va', 'dxva2')]
            row['hardware_attempts'] = attempts
            row['any_decode_verified'] = row['decoded'] or any(attempt['decoded'] for attempt in attempts)
            receipt['hardware_codec_decode_verified'][sample['codec']] = any(
                attempt['hardware_decode_verified'] for attempt in attempts)
            results.append(row)
        receipt.update(results=results, all_codecs_decoded=all(row['any_decode_verified'] for row in results),
                       components_enabled=components['required_decoder_parser_demuxer_enabled'])
        receipt['status'] = ('decoded' if receipt['all_codecs_decoded'] and receipt['components_enabled']
                             else 'partial-or-failed')
    except (OSError, RuntimeError, ValueError, StopIteration) as error:
        receipt['error'] = str(error)
    finally:
        save(output / 'receipt.json', receipt)
        # Evidence is intentionally small; do not upload another complete DLL bundle.
        shutil.rmtree(output / 'runtime', ignore_errors=True)
        shutil.rmtree(output / 'samples', ignore_errors=True)
    print(json.dumps({'status': receipt['status'], 'receipt': str(output / 'receipt.json'),
                      'all_codecs_decoded': receipt['all_codecs_decoded']}, ensure_ascii=False))
    return 0 if receipt['status'] == 'decoded' else 1


if __name__ == '__main__':
    sys.exit(main())
