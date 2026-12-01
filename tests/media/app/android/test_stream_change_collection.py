# SPDX-License-Identifier: AGPL-3.0-only
"""完全替换设备/进程IO的归档回归；无ADB、应用、媒体或CI环境伪装。"""
from contextlib import ExitStack
import io
import json
from pathlib import Path
import subprocess
import tarfile
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import cloud_pair
import stream_change_evidence as evidence
import stream_suite as suite
from test_stream_change_pair import SOURCE, options
from test_stream_configuration import transcript
from instrumentation_contract import PREFIX, source_contract


class Process:
    returncode = 0
    def poll(self): return 0
    def wait(self, timeout): return 0
    def terminate(self): pass


class CollectionTests(unittest.TestCase):
    def exercise(self, root, fail_runner=False):
        result = dict(status='passed', case=evidence.POSITIVE, binding=SOURCE)
        def fake_adb(serial, *args, **kwargs):
            if kwargs.get('stdout') is not None and hasattr(kwargs['stdout'], 'write'):
                kwargs['stdout'].write(b'mock device properties\n')
            return subprocess.CompletedProcess(args, 0, b'', b'')
        def fake_test(serial, selector, params, path):
            output = path.open('wb')
            text = transcript(source_contract(selectors=(PREFIX+selector,))).replace('OK (1 tests)', 'OK (1 test)')
            output.write(text.encode()); output.flush()
            return Process(), output
        def fake_runner(args, shared, host, client, source, *, launch, read, write, attempts):
            launch(args.host, evidence.HOST_TESTS[args.case], {}, 'host-system', root/'host-instrumentation.txt')
            launch(args.client, evidence.CLIENT_TESTS[args.case], {}, 'client-0', root/'client-0-instrumentation.txt')
            attempts.append('mock-approval')
            if fail_runner: raise RuntimeError('mock S1 failed before completion')
        def fake_run(command, **kwargs):
            if 'pull' in command:
                Path(command[-1]).write_bytes(b'mock recording, not media')
            elif 'logcat' in command:
                kwargs['stdout'].write(b'mock raw logcat\n')
            elif 'tar' in command:
                content = io.BytesIO()
                with tarfile.open(fileobj=content, mode='w') as tar:
                    info=tarfile.TarInfo('files/media-evidence/app/mock.json'); info.size=2
                    tar.addfile(info,io.BytesIO(b'{}'))
                kwargs['stdout'].write(content.getvalue())
            return subprocess.CompletedProcess(command, 0)
        arguments=['cloud_pair.py','--host','mock-host','--client','mock-client','--app-apk','mock-app.apk',
            '--test-apk','mock-tests.apk','--case',evidence.POSITIVE,'--advertise-ip','192.0.2.1',
            '--control-url','https://mock.invalid','--control-pin','mock-pin','--control-user','mock-user','--output',str(root)]
        with ExitStack() as stack:
            stack.enter_context(patch.object(cloud_pair,'cloud'))
            # 只给mock参数密码；不创建GITHUB_ACTIONS/RUNNER_ENVIRONMENT等标志。
            stack.enter_context(patch.object(cloud_pair.os,'environ',{'OREACH_MEDIA_TEST_PASSWORD':'mock-password'}))
            stack.enter_context(patch.object(cloud_pair.sys,'argv',arguments))
            stack.enter_context(patch.object(cloud_pair,'current_source_manifest',return_value=SOURCE))
            stack.enter_context(patch.object(cloud_pair,'ensure_devices_ready'))
            stack.enter_context(patch.object(cloud_pair,'adb',side_effect=fake_adb))
            stack.enter_context(patch.object(cloud_pair,'test',side_effect=fake_test))
            stack.enter_context(patch.object(cloud_pair,'read',return_value={'public_key':'mock-key','device_id':'mock-id'}))
            stack.enter_context(patch.object(cloud_pair,'run_current_pair',side_effect=fake_runner))
            stack.enter_context(patch.object(cloud_pair.subprocess,'Popen',return_value=Process()))
            commands=stack.enter_context(patch.object(cloud_pair.subprocess,'run',side_effect=fake_run))
            validator=stack.enter_context(patch.object(cloud_pair,'validate_current_archives',return_value=result))
            code=cloud_pair.main()
        self.assertTrue(validator.called, '测试失败也必须执行finally中的严格归档校验')
        self.assertEqual(sum('logcat' in call.args[0] for call in commands.call_args_list),2)
        self.assertEqual(sum('tar' in call.args[0] for call in commands.call_args_list),2)
        status=json.loads((root/'run-status.json').read_text())
        for name in ('current-stream-source.json','current-stream-validation.json','host-files.tar','client-files.tar',
                     'host-logcat.txt','client-logcat.txt','host-device.txt','client-device.txt','host-screen.mp4','client-screen.mp4'):
            self.assertTrue((root/name).is_file(), name)
            self.assertIn(name,(root/'SHA256SUMS').read_text())
        self.assertEqual(status['current_stream_validation'],result)
        self.assertEqual(status['client_attempts'],['mock-approval'])
        return code,status

    def test_mock_success_seals_s1_validation_and_original_collection(self):
        with tempfile.TemporaryDirectory(prefix='mock-collection-') as directory:
            code,status=self.exercise(Path(directory))
            self.assertEqual((code,status['status']),(0,'passed'))

    def test_runner_failure_keeps_original_logs_and_cannot_become_success(self):
        with tempfile.TemporaryDirectory(prefix='mock-collection-failure-') as directory:
            code,status=self.exercise(Path(directory),True)
            self.assertEqual((code,status['status']),(1,'failed'))
            self.assertIn('mock S1 failed',status['test_error'])
            self.assertTrue((Path(directory)/'cloud-pair-traceback.txt').is_file())

    def test_suite_failure_does_not_skip_remaining_original_or_s1_scenarios(self):
        with tempfile.TemporaryDirectory(prefix='mock-suite-') as directory:
            root=Path(directory)
            for name in ('stream-source.json','current-stream-source.json'): (root/name).write_text(json.dumps(SOURCE))
            args=SimpleNamespace(output=root,host='mock-host',client='mock-client',app_apk=Path('mock-app.apk'),
                test_apk=Path('mock-tests.apk'),stop_phase=None,revoke_stage=None,stream_fps=30)
            calls=[]
            def runner(command, **kwargs):
                case=command[command.index('--case')+1]; path=Path(command[command.index('--output')+1])
                calls.append(case)
                (path/'run-status.json').write_text(json.dumps(dict(audio_requested='--audio' in command)))
                return SimpleNamespace(returncode=1 if len(calls)==4 else 0)
            with patch.object(suite,'verify_producer'), patch.object(suite,'source_manifest',return_value=SOURCE), \
                 patch.object(suite,'current_source_manifest',return_value=SOURCE), patch.object(suite,'identity',return_value=SOURCE), \
                 patch.object(suite.subprocess,'run',side_effect=runner), \
                 patch.object(suite,'validate_run',return_value={'status':'passed'}) as original, \
                 patch.object(suite,'validate_current_run',return_value={'status':'passed'}) as current, \
                 patch('builtins.print'):
                self.assertEqual(suite.run(args),1)
            status=json.loads((root/'suite-status.json').read_text())
            self.assertEqual(len(calls),7)
            self.assertEqual(original.call_count,3)
            self.assertEqual(current.call_count,3)
            self.assertEqual(status['status'],'failed')
            self.assertEqual(len(status['errors']),1)
            self.assertEqual(status['scenarios'][3]['exit_code'],1)
            self.assertTrue(list(root.rglob('SHA256SUMS')))


if __name__ == '__main__': unittest.main(verbosity=2)
