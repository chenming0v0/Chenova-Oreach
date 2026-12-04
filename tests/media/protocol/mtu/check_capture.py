# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub云端解析真实pcap及同次运行的端点日志；公开报告只记录长度和hash。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
from capture_rules import FIELDS, bind_source, check_rows, load_mapping
from source_patch import digest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pcap', type=Path, required=True)
    parser.add_argument('--mapping', type=Path, required=True)
    parser.add_argument('--source-evidence', type=Path, required=True)
    parser.add_argument('--source-sha', required=True)
    parser.add_argument('--require-audio-peak', type=int, choices=[1320])
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        parser.error('仅GitHub托管云端执行抓包解析')
    identity = {'source_sha': args.source_sha, 'run_id': os.environ['GITHUB_RUN_ID'],
                'run_attempt': os.environ['GITHUB_RUN_ATTEMPT']}
    evidence = {'schema': 2, 'kind': 'real-media-udp-capture', 'passed': False,
                'media_presented': False, **identity, 'pcap_sha256': digest(args.pcap.read_bytes())}
    try:
        source = json.loads(args.source_evidence.read_bytes())
        bind_source(source, identity, digest(Path(__file__).with_name('upstream-evidence.json').read_bytes()))
        evidence['source_evidence_sha256'] = digest(args.source_evidence.read_bytes())
        evidence['mapping_sha256'] = digest(args.mapping.read_bytes())
        flows = load_mapping(args.mapping, identity, evidence['pcap_sha256'])
        command = ['tshark', '-n', '-r', str(args.pcap), '-Y', 'udp', '-T', 'fields', '-E', 'occurrence=f']
        for field in FIELDS:
            command += ['-e', field]
        result = subprocess.run(command, check=True, capture_output=True, text=True)
        evidence['channels'] = check_rows(result.stdout, flows, bool(args.require_audio_peak))
        evidence['passed'] = True
    except Exception as exc:
        evidence['error'] = str(exc)
        raise
    finally:
        args.output.write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8', newline='\n')


if __name__ == '__main__':
    main()
