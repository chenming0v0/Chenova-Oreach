# SPDX-License-Identifier: AGPL-3.0-only
"""复用已验收的原始候选资产，禁止重新编译产生另一组待验字节。"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
from common import dump, identity, match_identity, read, require_cloud, seal, sha256, unzip, verify_tree
from producer import api, records, validate_run
from acceptance import verify_acceptance


def download(run_id, attempt, name, output):
    found = [a for a in records(f'actions/runs/{run_id}/artifacts', 'artifacts')
             if a['name'] == f'{name}-{run_id}-{attempt}' and not a['expired']]
    if len(found) != 1 or found[0].get('workflow_run', {}).get('head_sha') != os.environ['GITHUB_SHA']:
        raise ValueError('验收或候选artifact缺失/过期/SHA不符：' + name)
    artifact = found[0]
    archive = output.with_suffix('.zip')
    archive.parent.mkdir(parents=True, exist_ok=True)
    with archive.open('xb') as stream:
        subprocess.run(['gh', 'api', f'repos/{os.environ["GITHUB_REPOSITORY"]}/actions/artifacts/{artifact["id"]}/zip'],
                       stdout=stream, check=True)
    if artifact.get('digest') != 'sha256:' + sha256(archive):
        raise ValueError('候选/验收artifact摘要错误')
    unzip(archive, output)


def run(candidate_run, candidate_attempt, evidence_run, evidence_attempt, output):
    require_cloud()
    candidate_identity = validate_run(api(f'actions/runs/{candidate_run}/attempts/{candidate_attempt}'),
        candidate_run, candidate_attempt, 'release-media-control2.yml')
    evidence_identity = validate_run(api(f'actions/runs/{evidence_run}/attempts/{evidence_attempt}'),
        evidence_run, evidence_attempt, 'media-control2.yml')
    jobs = records(f'actions/runs/{evidence_run}/attempts/{evidence_attempt}/jobs', 'jobs')
    if not any(j['name'] == 'release-acceptance' and j['conclusion'] == 'success' for j in jobs):
        raise ValueError('需要media workflow的真实release-acceptance成功job；接缝待主集成方实现')
    candidate_jobs = records(f'actions/runs/{candidate_run}/attempts/{candidate_attempt}/jobs', 'jobs')
    for name in ('windows / windows', 'android / build (release, arm64-v8a)', 'android / build (debug, x86_64)',
                 'android / emulator-smoke (24, google_apis, 4096)',
                 'android / emulator-smoke (37.0, google_apis_ps16k, 16384)'):
        if not any(j['name'] == name and j['conclusion'] == 'success' for j in candidate_jobs):
            raise ValueError('候选包构建/平台smoke未通过：' + name)
    work = output.parent / 'promotion-input'
    assets = {}
    bundles = []
    for platform in ('windows', 'android'):
        dest = work / platform
        download(candidate_run, candidate_attempt, 'media-' + platform + '-candidate-assets', dest)
        bundle = dest / f'oreach-{platform}-dist.zip'
        unpacked = work / (platform + '-dist')
        unzip(bundle, unpacked)
        verify_tree(unpacked, legacy=platform == 'android')
        candidate = read(unpacked / 'release-candidate.json')
        match_identity(candidate, candidate_identity)
        if candidate.get('status') != 'candidate' or candidate.get('platform') != platform:
            raise ValueError('不是对应平台的完整候选包')
        prefix = 'Chenova-Oreach-v0.2.0-control2.1'
        mandatory = ({prefix + '-android-arm64.apk'} if platform == 'android' else
                     {prefix + '-windows-x64-setup.exe', prefix + '-windows-x64-portable.zip'})
        if set(candidate['assets']) != mandatory:
            raise ValueError('候选正式资产集合不完整')
        for name, digest in candidate['assets'].items():
            if sha256(unpacked / name) != digest or sha256(dest / name) != digest:
                raise ValueError('候选资产hash不符：' + name)
            assets[name] = digest
        # 验收绑定整个分发归档，源码/许可/构建记录不能在晋级时换包。
        assets[bundle.name] = sha256(bundle)
        bundles.append(dest)
    candidate = dict(candidate_identity, assets=assets)
    evidence = work / 'evidence'
    download(evidence_run, evidence_attempt, 'release-media-acceptance', evidence)
    verify_acceptance(evidence, candidate, evidence_identity)
    output.mkdir(parents=True, exist_ok=False)
    for folder in bundles:
        for path in folder.iterdir():
            if path.is_file():
                shutil.copy2(path, output / path.name)
    shutil.copytree(evidence, output / 'acceptance')
    dump(output / 'release.json', dict(identity(), status='accepted', candidate=candidate,
                                      acceptance=evidence_identity, driver_distribution='separate-explicit-admin-entry'))
    seal(output)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('candidate-run', 'candidate-attempt', 'evidence-run', 'evidence-attempt'):
        p.add_argument('--' + name, type=int, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    run(a.candidate_run, a.candidate_attempt, a.evidence_run, a.evidence_attempt, a.output)
