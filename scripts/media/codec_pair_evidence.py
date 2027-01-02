#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""Export a minimal, validated two-device codec acceptance evidence bundle.

Only reads the successful realThirtySecondCaptureAndInputThenRestart/audio-true
run directory. It never extracts archives wholesale or copies logs/device data.
"""
import argparse
import json
from pathlib import Path
import tarfile

CASE = 'realThirtySecondCaptureAndInputThenRestart'
AUDIO_DIR = f'{CASE}/audio-true'
PNG_MAGIC = b'\x89PNG\r\n\x1a\n'
MAX_JSON_BYTES = 4 * 1024 * 1024
MAX_PNG_BYTES = 32 * 1024 * 1024


def require(ok, message):
    if not ok:
        raise ValueError(message)


def read_json(path):
    require(path.is_file() and 0 < path.stat().st_size <= MAX_JSON_BYTES,
            f'missing or oversized JSON: {path.name}')
    return json.loads(path.read_text(encoding='utf-8'))


class EvidenceArchive:
    def __init__(self, path):
        self.archive = tarfile.open(path, 'r:*')
        self.members = {}
        for member in self.archive.getmembers():
            if member.isfile():
                name = member.name.removeprefix('./')
                require(name not in self.members, 'duplicate archive member')
                self.members[name] = member

    def read(self, name, limit):
        member = self.members.get('files/media-evidence/app/' + name)
        require(member is not None and 0 < member.size <= limit, 'missing/invalid app evidence: ' + name)
        stream = self.archive.extractfile(member)
        require(stream is not None, 'unreadable app evidence: ' + name)
        data = stream.read(limit + 1)
        require(len(data) == member.size and len(data) <= limit, 'invalid app evidence size: ' + name)
        return data

    def json(self, name):
        return json.loads(self.read(name, MAX_JSON_BYTES))

    def close(self):
        self.archive.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, required=True, help='private CI evidence root')
    parser.add_argument('--output', type=Path, required=True, help='small sanitized output directory')
    args = parser.parse_args()
    source = args.root / AUDIO_DIR
    status = read_json(source / 'run-status.json')
    require(status.get('status') == 'passed' and status.get('case') == CASE and
            status.get('audio_requested') is True and status.get('test_error') is None and
            status.get('collection_errors') == [], 'source run did not pass the required real audio case')
    require(status.get('host_instrumentation') == 'passed' and
            len(status.get('client_instrumentation_files', [])) == 1,
            'source instrumentation result is incomplete')

    host = EvidenceArchive(source / 'host-files.tar')
    client = EvidenceArchive(source / 'client-files.tar')
    try:
        observation = client.json('client-observation.json')
        host_stats = host.json('host-statistics.json')
        client_stats = observation.get('statistics')
        samples = observation.get('samples')
        require(observation.get('source') == 'client_rendered_pixels' and
                observation.get('decode_source') == 'moonlight_common_c', 'unexpected rendered frame source')
        require(isinstance(samples, list) and len(samples) >= 2, 'insufficient real frame samples')
        indices = [sample['frame_index'] for sample in samples]
        times = [sample['monotonic_ms'] for sample in samples]
        require(all(isinstance(n, int) for n in indices + times), 'invalid frame sample values')
        require(all(b > a for a, b in zip(indices, indices[1:])) and
                all(b > a for a, b in zip(times, times[1:])), 'frame sequence did not advance')
        duration_ms = times[-1] - times[0]
        require(duration_ms >= 30_000, 'real frame sample span was under 30 seconds')

        # The current verified app evidence contract requires the first actual
        # Surface PixelCopy frame at client-0.png; use only that PNG.
        png = client.read('client-0.png', MAX_PNG_BYTES)
        require(png.startswith(PNG_MAGIC), 'client-0.png is not a PNG')
        require(isinstance(client_stats, dict) and isinstance(host_stats, dict), 'missing stream statistics')
        played = int(client_stats.get('audio_frames_played', 0))
        captured = int(host_stats.get('audio_frames_captured', 0))
        require(played >= 48_000 and captured >= 48_000 and
                host_stats.get('audio_source') == 'system_playback', 'real audio capture/playback did not advance')
        require(int(observation.get('clicks', 0)) > 0, 'input did not appear in rendered stream')

        args.output.mkdir(parents=True, exist_ok=True)
        (args.output / 'frame-0.png').write_bytes(png)
        minimal = {
            'schema_version': 1,
            'status': 'passed',
            'case': CASE,
            'audio_requested': True,
            'render_source': 'client_rendered_pixels',
            'frame_sample_count': len(samples),
            'sample_span_ms': duration_ms,
            'frame_indices_advanced': True,
            'input_visible': True,
            'audio_frames_played': played,
            'audio_frames_captured': captured,
            'audio_source': 'system_playback',
            'exported_frames': ['frame-0.png'],
        }
        (args.output / 'result.json').write_text(json.dumps(minimal, indent=2) + '\n', encoding='utf-8')
    finally:
        host.close()
        client.close()


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError, tarfile.TarError) as exc:
        raise SystemExit(f'codec pair evidence export failed: {exc}')
