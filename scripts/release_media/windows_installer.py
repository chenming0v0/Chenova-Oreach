# SPDX-License-Identifier: AGPL-3.0-only
"""从完整 Windows 应用目录构建原生 WPF、MSI 和 WiX Burn 安装包。"""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
PROJECT = ROOT / 'installer/windows'
WIX_NS = 'http://wixtoolset.org/schemas/v4/wxs'
IDENTITY_NAMESPACE = uuid.UUID('4bb84c6d-f777-4a7a-a810-7ac5bb0f45b6')
PRODUCT = 'ChenovaOreachControl'
RELEASE_HEADING = re.compile(r'(?m)^##[ \t]+\[([^\]]+)\][^\r\n]*$')
BULLET_LINE = re.compile(r'^\s*[-*]\s+(.*)$')
NON_FEATURE_PREFIX = re.compile(
    r'^(?:android\s+arm64|windows\s+x64|验证(?:结果)?|部署(?:记录)?|构建(?:记录|产物|详情)?|发布包|'
    r'build(?:\s+(?:record|artifact|log))?|verification|deployment)\s*[:：]', re.IGNORECASE)


def version_name():
    return next(line.split('=', 1)[1].strip()
                for line in (ROOT / 'gradle.properties').read_text(encoding='utf-8').splitlines()
                if line.startswith('oreach.versionName='))


def _is_metadata_note(text):
    prefix = re.sub(r'^[\s*`_]+', '', text)
    prefix = re.sub(r'[*`_]+(?=[:：])', '', prefix)
    return bool(NON_FEATURE_PREFIX.match(prefix) or re.search(r'source\.zip', text, re.IGNORECASE))


def _first_intro_paragraph(lines):
    paragraph = []
    for line in lines:
        text = line.strip()
        if not text:
            if paragraph:
                break
            continue
        if re.match(r'^#{1,6}\s+', text) or re.fullmatch(r'[-*_]{3,}', text):
            if paragraph:
                break
            continue
        if BULLET_LINE.match(text):
            break
        paragraph.append(text)
    return ' '.join(paragraph).strip()


def _first_unordered_list(lines):
    start = next((index for index, line in enumerate(lines) if BULLET_LINE.match(line)), None)
    if start is None:
        return []

    changes = []
    current = None
    index = start
    while index < len(lines):
        line = lines[index]
        bullet = BULLET_LINE.match(line)
        if bullet:
            if current is not None:
                changes.append(current.strip())
            current = bullet.group(1).strip()
            index += 1
            continue
        if current is None:
            index += 1
            continue
        if not line.strip():
            next_index = index + 1
            while next_index < len(lines) and not lines[next_index].strip():
                next_index += 1
            if next_index < len(lines) and BULLET_LINE.match(lines[next_index]):
                index = next_index
                continue
            changes.append(current.strip())
            break
        if line[0].isspace():
            current += ' ' + line.strip()
            index += 1
            continue
        changes.append(current.strip())
        break
    else:
        if current is not None:
            changes.append(current.strip())

    return [item for item in changes if item and not _is_metadata_note(item)]


def parse_release_notes(markdown, source):
    lines = markdown.lstrip('\ufeff').replace('\r\n', '\n').replace('\r', '\n').splitlines()
    summary = _first_intro_paragraph(lines)
    if not summary or _is_metadata_note(summary):
        summary = None
    return {
        'source': source,
        'summary': summary,
        'changes': _first_unordered_list(lines),
    }


def parse_changelog(markdown, version):
    headings = list(RELEASE_HEADING.finditer(markdown))
    sections = []
    for index, heading in enumerate(headings):
        end = headings[index + 1].start() if index + 1 < len(headings) else len(markdown)
        sections.append((heading.group(1).strip(), markdown[heading.end():end].strip()))

    def parsed(section):
        return parse_release_notes(section[1], '同步自 CHANGELOG.md')

    target = version.removeprefix('v').casefold()
    exact = next((section for section in sections
                  if section[0].removeprefix('v').casefold() == target), None)
    if exact and exact[1]:
        return parsed(exact)

    for section in sections:
        if section[0].casefold() == 'unreleased':
            notes = parsed(section)
            if notes['summary'] or notes['changes']:
                return notes
    for section in sections:
        if section[0].casefold() != 'unreleased':
            notes = parsed(section)
            if notes['summary'] or notes['changes']:
                return notes
    return None


def resolve_release_notes(version, release_file=None, release_text=None,
                          changelog_path=None, fallback_path=None):
    release_file = os.environ.get('OREACH_RELEASE_NOTES_FILE') if release_file is None else release_file
    release_text = os.environ.get('OREACH_RELEASE_NOTES') if release_text is None else release_text
    if release_file:
        try:
            text = Path(release_file).read_text(encoding='utf-8-sig')
        except OSError:
            text = ''
        if text.strip():
            notes = parse_release_notes(text, '同步自 GitHub Release')
            if notes['summary'] or notes['changes']:
                return notes
    if release_text and release_text.strip():
        notes = parse_release_notes(release_text, '同步自 GitHub Release')
        if notes['summary'] or notes['changes']:
            return notes

    changelog_path = Path(changelog_path) if changelog_path else ROOT / 'CHANGELOG.md'
    try:
        changelog = changelog_path.read_text(encoding='utf-8-sig')
    except OSError:
        changelog = ''
    notes = parse_changelog(changelog, version)
    if notes is not None:
        return notes

    fallback_path = Path(fallback_path) if fallback_path else PROJECT / 'release-notes.json'
    fallback = json.loads(fallback_path.read_text(encoding='utf-8-sig'))
    fallback.setdefault('source', '默认版本说明')
    fallback.setdefault('summary', None)
    return fallback


def msi_version(version):
    """为 alpha、beta、rc 和正式版预留有序区间，三段版本均参与 MSI 升级比较。"""
    match = re.fullmatch(r'v?(\d+)\.(\d+)(?:\.(\d+))?(?:-(alpha|beta|rc)\.(\d+))?(?:\+[0-9A-Za-z.-]+)?', version)
    if not match:
        raise ValueError(f'不支持的安装器版本：{version}')
    major, minor, patch = (int(match[i] or 0) for i in (1, 2, 3))
    stage, number = match[4], int(match[5] or 0)
    if number > 199:
        raise ValueError('预发布序号必须在 0 到 199 之间')
    build = patch * 1000 + {'alpha': 0, 'beta': 200, 'rc': 400, None: 999}[stage] + number
    if major > 255 or minor > 255 or build > 65535:
        raise ValueError('版本超出 Windows Installer 版本范围')
    return f'{major}.{minor}.{build}'


def identity(prefix, value):
    # 稳定标识只由相对路径派生；不读取或比较文件内容。
    return prefix + uuid.uuid5(IDENTITY_NAMESPACE, value).hex


def write_xml(path, root):
    ET.register_namespace('', WIX_NS)
    ET.indent(root, space='  ')
    ET.ElementTree(root).write(path, encoding='utf-8', xml_declaration=True)


def harvest_payload(image, output):
    image = image.resolve()
    if not (image / (PRODUCT + '.exe')).is_file():
        raise ValueError(f'应用载荷缺少 {PRODUCT}.exe：{image}')
    root = ET.Element('Wix', xmlns=WIX_NS)
    fragment = ET.SubElement(root, 'Fragment')
    directory = ET.SubElement(fragment, 'DirectoryRef', Id='INSTALLFOLDER')
    group = ET.SubElement(fragment, 'ComponentGroup', Id='ApplicationPayload')
    directories = {'.': directory}
    size, count = 0, 0
    for file in sorted(image.rglob('*')):
        if not file.is_file():
            continue
        if not file.resolve().is_relative_to(image):
            raise ValueError(f'载荷不能包含指向外部的符号链接：{file}')
        relative = file.relative_to(image)
        parent = Path('.')
        for part in relative.parts[:-1]:
            child = parent / part
            key = child.as_posix()
            if key not in directories:
                directories[key] = ET.SubElement(directories[parent.as_posix()], 'Directory',
                                                 Id=identity('d', key), Name=part)
            parent = child
        key = relative.as_posix()
        component_id = identity('c', key)
        component = ET.SubElement(directories[parent.as_posix()], 'Component',
                                  Id=component_id, Guid=str(uuid.uuid5(IDENTITY_NAMESPACE, 'component:' + key)), Bitness='always64')
        ET.SubElement(component, 'File', Id=identity('f', key), Source=str(file), KeyPath='yes')
        ET.SubElement(group, 'ComponentRef', Id=component_id)
        size += file.stat().st_size
        count += 1
    write_xml(output, root)
    return {'files': count, 'bytes': size}


def harvest_bootstrapper(directory, output):
    root = ET.Element('Wix', xmlns=WIX_NS)
    fragment = ET.SubElement(root, 'Fragment')
    group = ET.SubElement(fragment, 'PayloadGroup', Id='BootstrapperPayloads')
    for file in sorted(directory.rglob('*')):
        if not file.is_file() or file.suffix == '.pdb' or file.name == 'Chenova.Installer.exe':
            continue
        relative = file.relative_to(directory).as_posix()
        ET.SubElement(group, 'Payload', Id=identity('ba', relative), SourceFile=str(file), Name=relative.replace("/", "\\"))
    write_xml(output, root)


def run(command, log_directory, name):
    log_directory.mkdir(parents=True, exist_ok=True)
    log = log_directory / (name + '.log')
    print(f'[installer] {name}', flush=True)
    environment = {**os.environ, 'DOTNET_CLI_TELEMETRY_OPTOUT': '1', 'DOTNET_NOLOGO': '1'}
    with log.open('w', encoding='utf-8') as output:
        result = subprocess.run(command, cwd=ROOT, env=environment, stdout=output, stderr=subprocess.STDOUT, text=True)
    if result.returncode:
        print('\n'.join(log.read_text(encoding='utf-8', errors='replace').splitlines()[-35:]), file=sys.stderr)
        raise RuntimeError(f'{name} 失败（{result.returncode}），日志：{log}')
    return log


def build(image, output, version=None, ui_only=False):
    version = version or version_name()
    numeric = msi_version(version)
    output = output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    work = ROOT / 'build/windows-installer'
    work.mkdir(parents=True, exist_ok=True)
    generated = work / 'generated'
    generated.mkdir(exist_ok=True)
    release_notes_file = generated / 'release-notes.json'
    release_notes_file.write_text(
        json.dumps(resolve_release_notes(version), ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    logs = work / 'logs'
    ui = output if ui_only else work / 'ui'
    run(['dotnet', 'publish', str(PROJECT / 'UI/Installer.UI.csproj'), '-c', 'Release', '-r', 'win-x64',
         '--self-contained', 'true', f'-p:ReleaseNotesFile={release_notes_file.resolve()}',
         '-o', str(ui), '--verbosity', 'minimal'], logs, 'publish-wpf')
    if ui_only:
        return ui
    payload = harvest_payload(image, generated / 'Payload.wxs')
    harvest_bootstrapper(ui, generated / 'BootstrapperPayloads.wxs')
    packages = {}
    for scope in ('perMachine', 'perUser'):
        destination = work / scope
        # 每次构建的 MSI 都是独立产品，重打包时由 UpgradeCode 接管旧版。
        code = str(uuid.uuid4())
        run(['dotnet', 'build', str(PROJECT / 'Package/Package.wixproj'), '-c', 'Release',
             f'-p:InstallScope={scope}', f'-p:ProductVersion={numeric}', f'-p:DisplayVersion={version}',
             f'-p:ProductCode={code}', '-t:Rebuild', f'-p:PayloadDirectory={image.resolve()}', f'-p:GeneratedDirectory={generated}',
             f'-p:OutputPath={destination}{os.sep}', '--verbosity', 'minimal'], logs, f'build-msi-{scope}')
        package = destination / f'Chenova-Oreach-{scope}.msi'
        if not package.is_file() or package.stat().st_size == 0:
            raise RuntimeError(f'未生成 MSI：{package}')
        packages[scope] = package
    name = f'Chenova-Oreach-v{version}-windows-x64-setup'
    run(['dotnet', 'build', str(PROJECT / 'Bundle/Bundle.wixproj'), '-c', 'Release',
         f'-p:ProductVersion={numeric}', f'-p:DisplayVersion={version}', f'-p:ProductNumericVersion={numeric}', f'-p:PayloadBytes={payload["bytes"]}',
         f'-p:MachineMsi={packages["perMachine"]}', f'-p:UserMsi={packages["perUser"]}',
         f'-p:UiDirectory={ui}', f'-p:GeneratedDirectory={generated}', f'-p:BundleName={name}',
         f'-p:OutputPath={work / "bundle"}{os.sep}', '--verbosity', 'minimal'], logs, 'build-burn')
    setup = work / 'bundle' / (name + '.exe')
    if not setup.is_file() or setup.stat().st_size == 0:
        raise RuntimeError('WiX 没有生成 Burn 安装包')
    result = output / setup.name
    shutil.copy2(setup, result)
    report = {'version': version, 'msi_version': numeric, 'payload': payload,
              'setup': str(result), 'setup_bytes': result.stat().st_size,
              'msi': {key: {'path': str(path), 'bytes': path.stat().st_size} for key, path in packages.items()}}
    (work / 'build-report.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(f'[installer] 已生成 {result.name}（{result.stat().st_size:,} 字节；载荷 {payload["files"]} 个文件）', flush=True)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--image', type=Path, default=ROOT / 'build/beta-image' / PRODUCT)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--version')
    parser.add_argument('--smoke', action='store_true', help='只构建小型临时载荷，不执行安装或启动 UI')
    parser.add_argument('--ui-only', action='store_true')
    args = parser.parse_args()
    if args.output is None:
        args.output = ROOT / ('build/installer-ui' if args.ui_only else 'dist')
    if args.smoke:
        args.image = ROOT / 'build/installer-smoke-payload' / PRODUCT
        args.image.mkdir(parents=True, exist_ok=True)
        shutil.copy2(Path(os.environ['WINDIR']) / 'System32/where.exe', args.image / (PRODUCT + '.exe'))
        (args.image / 'app').mkdir(exist_ok=True)
        (args.image / 'app/安装器构建样例.txt').write_text('仅用于打包构建验证，禁止执行安装。\n', encoding='utf-8')
    build(args.image, args.output, args.version, args.ui_only)


if __name__ == '__main__':
    main()
