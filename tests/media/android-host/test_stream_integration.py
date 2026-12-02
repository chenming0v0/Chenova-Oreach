# SPDX-License-Identifier: AGPL-3.0-only
"""429导出、来源与注册回归；仅校验源码和人工符号文本，不运行二进制。"""
import hashlib
import json
from pathlib import Path
import re
import sys
import unittest

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'scripts/release_media'))
sys.path.insert(0, str(ROOT / 'scripts/media'))
sys.path.insert(0, str(ROOT / 'tests/media/android-client'))
import native_contract
from source_lock import load_lock
from instrumentation_contract import CLASSES, PREFIX, source_contract, parse_instrumentation
from check_exports import V1_EXPORTS, PRIVATE_EXPORTS, validate_exports


class IntegrationTests(unittest.TestCase):
    def test_private_symbol_preserves_frozen_ten_and_rejects_omissions(self):
        header = (ROOT / 'engine/native/include/oreach_media_v1.h').read_text()
        self.assertEqual(set(re.findall(r'oreach_media_android_host_\w+_v1', header)), V1_EXPORTS)
        self.assertEqual(len(V1_EXPORTS), 10)
        self.assertNotIn(next(iter(PRIVATE_EXPORTS)), header)
        expected = V1_EXPORTS | PRIVATE_EXPORTS
        self.assertEqual(native_contract.exports_for('liboreach_android_host.so'), expected)
        mapping = (ROOT / 'engine/host/android/native/export.map').read_text()
        elf = '(NEEDED) Shared library: [libc.so]\nLOAD 0x4000\n'
        def symbols(values): return '\n'.join('0000 T ' + v + '@@OREACH_ANDROID_HOST_1' for v in sorted(values))
        validate_exports(symbols(expected), elf, mapping)
        for symbol in sorted(expected):
            with self.subTest(symbol=symbol), self.assertRaises(AssertionError):
                validate_exports(symbols(expected - {symbol}), elf, mapping)
            with self.assertRaises(ValueError):
                native_contract.require_exports('liboreach_android_host.so', expected - {symbol})
        with self.assertRaises(AssertionError):
            validate_exports(symbols(expected | {'unintended_export'}), elf, mapping)
        with self.assertRaises(AssertionError):
            validate_exports(symbols(expected), elf, mapping.replace('    oreach_android_host_stream_command_v2;\n', ''))

    def test_source_lock_and_catalog_bind_all_actual_bytes(self):
        lock = load_lock()
        catalog = json.loads((ROOT / 'licenses/media/catalog.json').read_text())
        self.assertEqual(catalog['lock_sha256'], lock['_sha256'])
        self.assertEqual({p['id'] for p in catalog['packages']}, {p['id'] for p in lock['packages']})
        records = {p['path']: p for p in lock['integration_files']}
        for name in ('engine/host/android/stage_upstream.py', 'engine/host/android/upstream-hashes.json',
                     'engine/host/android/native/export.map', 'third_party/media/patches/sunshine-android/0002-stream-rtsp-dependency.patch'):
            self.assertEqual(records[name]['sha256'], hashlib.sha256((ROOT / name).read_bytes()).hexdigest())

    def test_original_73_and_eleven_new_methods_execute_as_exact_84_contract(self):
        contract = source_contract()
        self.assertEqual((len(contract['classes']), contract['count']), (18, 84))
        self.assertEqual(source_contract(selectors=CLASSES[:-3])['count'], 68)
        expected = {
            'CurrentStreamConfigurationTest': ['absentV2StatusKeepsInitialPlayback', 'foreignStatusCannotAttachCurrentStream',
                'realInitialOptionsBindToTheSameOwner', 'stopWinsAgainstLateInitialStatus'],
            'host.StreamChangeHostTest': ['permitIsSingleUseAndRequiresExactConfigRevision', 'privateJniMethodsKeepExactTypes',
                'sameModeCannotReuseOldOutputAndStopWins'],
            'AndroidProductionInputTest': ['controllerReleasePipReleaseAndStopShareSerialization',
                'lateV2AttachKeepsSubmittedInputToken', 'oldQueuedInputIsDroppedAfterPauseAndResume',
                'oldTargetReleaseCannotReachReplacementSession', 'pauseWaitsForInFlightNativeSend',
                'pipDisableDropsQueuedInputEvenAfterReenable', 'pipReleaseWaitsForOrdinaryInFlightInput',
                'releaseAcknowledgementCannotCrossChangesOrSurviveFailure',
                'retirementAllowsOnlyInternalReleaseAndNeverRevivesOldInput'],
        }
        for name, methods in expected.items(): self.assertEqual(contract['classes'][PREFIX + name], methods)
        self.assertFalse(any('SystemTest' in name for name in contract['classes']))
        lines = []
        for name, methods in contract['classes'].items():
            for method in methods:
                for code in (1, 0):
                    lines += [f'INSTRUMENTATION_STATUS: class={name}', f'INSTRUMENTATION_STATUS: test={method}',
                              'INSTRUMENTATION_STATUS: numtests=84', f'INSTRUMENTATION_STATUS_CODE: {code}']
        text = '\n'.join(lines + ['OK (84 tests)', 'INSTRUMENTATION_CODE: -1'])
        self.assertFalse(parse_instrumentation(text, '', 0, contract)['problems'])
        self.assertTrue(parse_instrumentation(text.replace('STATUS_CODE: 0', 'STATUS_CODE: -3', 1), '', 0, contract)['problems'])
        self.assertTrue(parse_instrumentation('OK (84 tests)\n', '', 0, contract)['problems'])

    def test_system_observer_runs_while_public_change_waits(self):
        path = ROOT / 'androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/CurrentStreamConfigurationTest.kt'
        source = path.read_text(encoding='utf-8')
        self.assertIn('val changing = async { port.changeCurrent', source)
        self.assertLess(source.index('status.phase.wire =='), source.index('val result = changing.await()'))
        self.assertLess(source.index('raw.appendText(reply'), source.index('val result = changing.await()'))
        self.assertIn('finally { changing.cancelAndJoin() }', source)
        self.assertIn('observed.key.requestId != previousRequest && observed.status != null', source)
        controller = (ROOT / 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/domain/CurrentStreamController.kt').read_text()
        self.assertIn('private val enabled: Boolean = false', controller)


if __name__ == '__main__': unittest.main(verbosity=2)
