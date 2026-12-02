# SPDX-License-Identifier: AGPL-3.0-only
"""核同 SHA 原生 producer，封存可直接启动两个 JVM 的完整桌面运行布局。"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tomllib

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/release_media'))
from common import (dump, file_map, identity, match_identity, nonempty, read,
                    require_cloud, seal, sha256, verify_tree)

CONTRACT = 'dc900a0e5c7e79733f580f946cfe52a2ec3be6d4'
RUNTIME = '41b9ceee53c260c91729977fc1768ec90ad8fa28'
MAIN = 'io.github.chenming0v0.oreach.desktop.media.shared.WindowsCurrentStreamCloud'


def source_contract(runtime_sha=RUNTIME):
    expected = identity()
    if subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip() != expected['source_sha']:
        raise ValueError('checkout 与当前 sourceSHA 不同')
    for sha in (CONTRACT, runtime_sha):
        subprocess.run(['git', 'merge-base', '--is-ancestor', sha, expected['source_sha']], cwd=ROOT, check=True)
    deps = tomllib.loads((ROOT / 'engine/Cargo.toml').read_text(encoding='utf-8'))['workspace']['dependencies']
    pins = [v['rev'] for v in deps.values() if isinstance(v, dict) and 'Chenova-Ornova' in v.get('git', '')]
    if len(pins) != 1 or len(pins[0]) != 40:
        raise ValueError('缺少唯一固定 Ornova profile')
    return dict(**expected, contract_sha=CONTRACT, runtime_sha=runtime_sha, ornova_profile_sha=pins[0])


def bind_producer(incoming, run_id, attempt):
    """下载由父 workflow 明确指定 run/attempt；从封存包核身份，不搜索旧构建。"""
    import zipfile
    expected = identity(run_id, attempt)
    records = []
    for prefix, name, stage in (
        ('media-native-clients', 'media-release-clients-complete.zip', 'windows-native-clients'),
        ('media-windows-sunshine', 'media-release-windows-complete.zip', 'windows-sunshine'),
    ):
        path = nonempty(incoming / prefix / name)
        with zipfile.ZipFile(path) as archive:
            import json
            info = json.loads(archive.read('BUILD-INFO.json'))
        match_identity(info, expected)
        if info.get('status') != 'built' or info.get('stage') != stage:
            raise ValueError('原生 producer 没有完成真实构建：' + stage)
        records.append(dict(path=f'{prefix}/{name}', sha256=sha256(path), size=path.stat().st_size))
    # windows-stage 继续逐项核完整包、源码、expanded lock 和 SHA256SUMS。
    dump(incoming / 'producer.json', dict(**expected, artifacts=records, binding='explicit-workflow-artifacts'))


def stage_runtime(output, incoming, classpath_file, os_window):
    from windows import verify_packaged
    contract = source_contract()
    producer = read(incoming / 'producer.json')
    match_identity(producer, identity(producer['run_id'], producer['run_attempt']))
    output.mkdir(parents=True, exist_ok=False)
    generated = ROOT / 'desktopApp/build/generated'
    resources = output / 'install/resources'
    for folder in ('common', 'windows-x64'):
        shutil.copytree(generated / 'appResources' / folder, resources, dirs_exist_ok=True)
    release = verify_packaged(resources)
    match_identity(release, identity())
    built_engine = nonempty(ROOT / 'engine/target/x86_64-pc-windows-msvc/release/oreach_engine.dll')
    if sha256(built_engine) != sha256(resources / 'native/oreach_engine.dll'):
        raise ValueError('暂存 Engine 不是本次真实构建 DLL')
    shutil.copytree(generated / 'uniffi/kotlin', output / 'bindings')
    if not list((output / 'bindings').rglob('*.kt')):
        raise ValueError('缺少由本次 DLL 生成的 Kotlin 绑定')
    shutil.copy2(incoming / 'producer.json', output / 'producer.json')
    (output / 'tools').mkdir()
    shutil.copy2(nonempty(os_window), output / 'tools/oreach-host-os-window.exe')
    classpath = []
    for index, entry in enumerate(read(classpath_file)):
        source = Path(entry)
        target = output / 'classpath' / str(index)
        if source.is_dir():
            # artifact 不保留空目录，空输出目录对 classpath 也无贡献，直接略过。
            if not any(item.is_file() for item in source.rglob('*')):
                continue
            shutil.copytree(source, target)
        elif source.is_file():
            target = target.with_suffix(source.suffix)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, target)
        else:
            # Gradle runtimeClasspath 也包含没有资源时不存在的空输出目录。
            if source.is_relative_to(ROOT) and 'build' in source.parts:
                continue
            raise ValueError('classpath 实体缺失：' + str(source))
        classpath.append(target.relative_to(output).as_posix())
    entrypoint = Path(*MAIN.split('.')).with_suffix('.class')
    if not any((output / path / entrypoint).is_file() for path in classpath):
        raise ValueError('没有真实编译 WindowsCurrentStreamCloud')
    dump(output / 'runtime.json', dict(**contract, status='built', kind='windows-s1-jvm-runtime',
         main_class=MAIN, classpath=classpath, producer=producer, producer_sha256=sha256(output / 'producer.json'),
         files=file_map(output, ('runtime.json', 'SHA256SUMS'))))
    seal(output)


def verify_runtime(root, expected=None):
    root = Path(root).resolve()
    verify_tree(root)
    manifest = read(root / 'runtime.json')
    match_identity(manifest, expected or identity())
    if manifest.get('kind') != 'windows-s1-jvm-runtime' or manifest.get('status') != 'built' or manifest.get('main_class') != MAIN:
        raise ValueError('未完成真实桌面运行包构建')
    if file_map(root, ('runtime.json', 'SHA256SUMS')) != manifest['files']:
        raise ValueError('完整运行包与构建清单不符')
    producer = read(root / 'producer.json')
    expected_producer = dict(expected or identity(), run_id=producer['run_id'], run_attempt=producer['run_attempt'])
    match_identity(producer, expected_producer)
    if producer != manifest['producer'] or sha256(root / 'producer.json') != manifest['producer_sha256']:
        raise ValueError('producer 清单被替换')
    for name in ('oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_tsnet.dll'):
        nonempty(root / 'install/resources/native' / name)
    nonempty(root / 'install/resources/media/sunshine/sunshine.exe')
    if not manifest['classpath']:
        raise ValueError('缺少 JVM classpath')
    for name in manifest['classpath']:
        path = (root / name).resolve()
        if not path.is_relative_to(root / 'classpath'):
            raise ValueError('classpath 不属于本次运行包：' + name)
        if not path.exists():
            raise ValueError('classpath 实体缺失：' + name)
    return manifest


def java_command(root, output):
    root = Path(root).resolve()
    manifest = read(root / 'runtime.json')
    java = nonempty(Path(os.environ['JAVA_HOME']) / 'bin/java.exe')
    def quote(value):
        return '"' + str(value).replace('\\', '/').replace('"', '\\"') + '"'
    cp = os.pathsep.join(str(root / name) for name in manifest['classpath'])
    argfile = Path(output) / 'java.args'
    argfile.write_text('\n'.join(['--enable-native-access=ALL-UNNAMED', '-Dfile.encoding=UTF-8',
                                 '-cp', quote(cp), MAIN]) + '\n', encoding='utf-8', newline='\n')
    return [str(java), '@' + str(argfile)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='action', required=True)
    producer = sub.add_parser('producer')
    producer.add_argument('--incoming', type=Path, required=True)
    producer.add_argument('--run', required=True)
    producer.add_argument('--attempt', required=True)
    stage = sub.add_parser('stage')
    for name in ('output', 'incoming', 'classpath-file', 'os-window'):
        stage.add_argument('--' + name, type=Path, required=True)
    args = parser.parse_args()
    require_cloud()
    source_contract()
    if args.action == 'producer':
        bind_producer(args.incoming.resolve(), args.run, args.attempt)
    else:
        stage_runtime(args.output.resolve(), args.incoming.resolve(), args.classpath_file.resolve(), args.os_window.resolve())


if __name__ == '__main__':
    main()
