# SPDX-License-Identifier: AGPL-3.0-only
"""无安装行为的打包、版本和文件收割验证。"""
import importlib.util
from pathlib import Path, PureWindowsPath
import os
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[3]
SPEC = importlib.util.spec_from_file_location('windows_installer', ROOT / 'scripts/release_media/windows_installer.py')
installer = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(installer)
NS = {'w': installer.WIX_NS}


class PackagingTests(unittest.TestCase):
    def test_release_notes_file_precedes_inline_body_and_filters_build_records(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            release_file = base / 'release.md'
            release_file.write_text(
                '本版新增系统托盘，并改善远程连接体验。\n\n'
                '- 新增 `托盘退出` 菜单。\n'
                '- Android ARM64: 上传 android package。\n'
                '- 修复后台重连与设备状态显示。\n'
                '- source.zip 已生成。\n'
                '- Windows x64: 上传 portable package。\n\n'
                '## 构建记录\n- CI 编译完成。\n', encoding='utf-8')
            changelog = base / 'CHANGELOG.md'
            changelog.write_text('## [1.0.0]\n\n- 日志更新。\n', encoding='utf-8')
            fallback = base / 'release-notes.json'
            fallback.write_text('{"source":"默认","changes":["默认条目"]}', encoding='utf-8')
            with patch.dict(os.environ, {
                'OREACH_RELEASE_NOTES_FILE': str(release_file),
                'OREACH_RELEASE_NOTES': '环境变量正文\n\n- 应由文件覆盖。'
            }, clear=False):
                notes = installer.resolve_release_notes('1.0.0', changelog_path=changelog, fallback_path=fallback)

        self.assertEqual(notes['source'], '同步自 GitHub Release')
        self.assertEqual(notes['summary'], '本版新增系统托盘，并改善远程连接体验。')
        self.assertEqual(notes['changes'], ['新增 `托盘退出` 菜单。', '修复后台重连与设备状态显示。'])

    def test_inline_release_body_precedes_changelog(self):
        with tempfile.TemporaryDirectory() as directory:
            changelog = Path(directory) / 'CHANGELOG.md'
            changelog.write_text('## [0.5-beta.4]\n\n- 日志里的内容。\n', encoding='utf-8')
            with patch.dict(os.environ, {
                'OREACH_RELEASE_NOTES': '本次新增快速连接。\n\n* 支持 `设备别名` 搜索。'
            }, clear=True):
                notes = installer.resolve_release_notes('0.5-beta.4', changelog_path=changelog)
        self.assertEqual(notes['source'], '同步自 GitHub Release')
        self.assertEqual(notes['summary'], '本次新增快速连接。')
        self.assertEqual(notes['changes'], ['支持 `设备别名` 搜索。'])

    def test_changelog_selects_current_version_then_unreleased_then_latest(self):
        changelog = (
            '## [Unreleased]\n\n- 即将发布的改进。\n\n'
            '## [0.5-beta.4] - 2026-12-10\n\n'
            '### Added\n本版新增 Tailscale 名称后缀同步。\n'
            '- 支持同步 `-mofo` 名称后缀。\n'
            '- 验证: Windows x64 安装器构建成功。\n\n'
            '## [0.5-beta.3] - 2026-12-09\n\n- 较旧版本内容。\n')
        exact = installer.parse_changelog(changelog, '0.5-beta.4')
        self.assertEqual(exact['summary'], '本版新增 Tailscale 名称后缀同步。')
        self.assertEqual(exact['changes'], ['支持同步 `-mofo` 名称后缀。'])
        self.assertEqual(installer.parse_changelog(changelog, '0.5-beta.5')['changes'], ['即将发布的改进。'])

        no_unreleased_content = (
            '## [Unreleased]\n\n## [0.5-beta.4] - 2026-12-10\n\n- 最新发布版本。\n\n'
            '## [0.5-beta.3] - 2026-12-09\n\n- 较旧版本。\n')
        self.assertEqual(installer.parse_changelog(no_unreleased_content, '2.0.0')['changes'], ['最新发布版本。'])

    def test_release_notes_fall_back_to_default_only_when_sources_are_empty(self):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            changelog = base / 'CHANGELOG.md'
            changelog.write_text('## [Unreleased]\n\n## [1.0.0]\n', encoding='utf-8')
            fallback = base / 'release-notes.json'
            fallback.write_text('{"source":"默认版本说明","summary":null,"changes":["默认条目"]}', encoding='utf-8')
            with patch.dict(os.environ, {}, clear=True):
                notes = installer.resolve_release_notes('2.0.0', changelog_path=changelog, fallback_path=fallback)
        self.assertEqual(notes['source'], '默认版本说明')
        self.assertEqual(notes['changes'], ['默认条目'])

    def test_version_order_matches_msi(self):
        versions = ['0.5-alpha.0', '0.5-beta.4', '0.5-beta.5', '0.5-rc.0', '0.5', '0.5.1-alpha.0']
        mapped = [tuple(map(int, installer.msi_version(v).split('.'))) for v in versions]
        self.assertEqual(mapped, sorted(set(mapped)))
        self.assertEqual(installer.msi_version('0.5-beta.4'), '0.5.204')
        self.assertEqual(installer.msi_version('1.8.2'), '1.8.2999')

    def test_reject_unrepresentable_version(self):
        for version in ['1.2-beta.200', '256.0.0', '1.2.66', 'unknown']:
            with self.subTest(version=version), self.assertRaises(ValueError):
                installer.msi_version(version)

    def test_recursive_payload_preserves_component_identity(self):
        temporary = ROOT / 'build/installer-test-temp'
        temporary.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=temporary) as directory:
            base = Path(directory)
            image = base / installer.PRODUCT
            nested = image / 'app/中文 resources'
            nested.mkdir(parents=True)
            (image / (installer.PRODUCT + '.exe')).write_bytes(b'fake build input')
            (nested / 'a & b.json').write_text('{}', encoding='utf-8')
            output = base / 'Payload.wxs'
            report = installer.harvest_payload(image, output)
            xml = ET.parse(output)
            before = {item.get('Id'): item.get('Guid') for item in xml.findall('.//w:Component', NS)}
            self.assertEqual(report['files'], 2)
            self.assertEqual(report['bytes'], sum(file.stat().st_size for file in image.rglob('*') if file.is_file()))
            self.assertTrue(any(item.get('Name') == '中文 resources' for item in xml.findall('.//w:Directory', NS)))
            (image / '0-added.txt').write_text('new', encoding='utf-8')
            installer.harvest_payload(image, output)
            after = {item.get('Id'): item.get('Guid') for item in ET.parse(output).findall('.//w:Component', NS)}
            self.assertEqual(before, {key: after[key] for key in before})
            sources = [Path(item.get('Source')) for item in ET.parse(output).findall('.//w:File', NS)]
            self.assertEqual(len(sources), 3)
            self.assertTrue(all(file.is_relative_to(image) for file in sources))

    def test_bootstrapper_harvest_includes_offline_runtime(self):
        temporary = ROOT / 'build/installer-test-temp'
        temporary.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=temporary) as directory:
            base = Path(directory)
            ui = base / 'ui'
            (ui / 'runtimes/win-x64/native').mkdir(parents=True)
            for relative in ['Chenova.Installer.exe', 'Chenova.Installer.dll', 'coreclr.dll', 'runtimes/win-x64/native/mbanative.dll', 'debug.pdb']:
                (ui / relative).write_bytes(b'dummy')
            installer.harvest_bootstrapper(ui, base / 'Bootstrapper.wxs')
            names = {item.get('Name') for item in ET.parse(base / 'Bootstrapper.wxs').findall('.//w:Payload', NS)}
            self.assertEqual(names, {'Chenova.Installer.dll', 'coreclr.dll', str(PureWindowsPath('runtimes/win-x64/native/mbanative.dll'))})

    def test_msi_scope_shortcuts_upgrade_and_data_conditions(self):
        package = ET.parse(ROOT / 'installer/windows/Package/Package.wxs')
        major = package.find('.//w:MajorUpgrade', NS)
        self.assertEqual(major.get('Schedule'), 'afterInstallInitialize')
        self.assertEqual(major.get('AllowSameVersionUpgrades'), 'yes')
        cleanup = package.find('.//{http://wixtoolset.org/schemas/v4/wxs/util}RemoveFolderEx')
        self.assertIn('NOT UPGRADINGPRODUCTCODE', cleanup.get('Condition'))
        self.assertIn('KEEPUSERDATA = 0', cleanup.get('Condition'))
        bundle = ET.parse(ROOT / 'installer/windows/Bundle/Bundle.wxs')
        packages = bundle.findall('.//w:MsiPackage', NS)
        self.assertEqual([item.get('Id') for item in packages], ['ApplicationMachine', 'ApplicationUser'])
        self.assertEqual([item.get('ForcePerMachine') for item in packages], ['yes', 'no'])


if __name__ == '__main__':
    unittest.main()
