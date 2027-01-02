# SPDX-License-Identifier: AGPL-3.0-only
"""保留338的自动选择、硬件映射、默认配置与生命周期静态回归。"""
import ast
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[3]
SRC = ROOT / 'engine/host/windows/src'


def source(name):
    return (SRC / name).read_text(encoding='utf-8')


def config_values():
    body = source('config.rs').split('let config = format!(concat!(', 1)[1].split('), endpoint.base_port', 1)[0]
    text = ''.join(ast.literal_eval(value) for value in re.findall(r'"(?:[^"\\]|\\.)*"', body))
    return dict(line.split(' = ', 1) for line in text.splitlines())


class EncoderSelectionTests(unittest.TestCase):
    def assert_order(self, text, *parts):
        start = 0
        for part in parts:
            index = text.find(part, start)
            self.assertGreaterEqual(index, 0, part)
            start = index + len(part)

    def test_config_uses_upstream_auto_and_preserves_default_fallback(self):
        values = config_values()
        self.assertNotIn('encoder', values)
        for key, value in {'capture': 'ddx', 'hevc_mode': '0', 'av1_mode': '0',
                           'sw_preset': 'ultrafast', 'sw_tune': 'zerolatency',
                           'min_log_level': 'info'}.items():
            self.assertEqual(values[key], value)
        self.assertNotIn('max_stream_resolution', values)
        self.assertIn('modes: Vec::new()', source('encoder.rs'))

    def test_known_backend_mapping_is_bound_to_actual_codec(self):
        body = source('encoder.rs').split('let hardware = match (codec, name) {', 1)[1].split('};', 1)[0]
        for token in ('h264_nvenc [nvenc]', 'h264_qsv [quicksync]', 'h264_amf [amdvce]',
                      'hevc_nvenc [nvenc]', 'hevc_qsv [quicksync]', 'hevc_amf [amdvce]',
                      'av1_nvenc [nvenc]', 'av1_qsv [quicksync]', 'av1_amf [amdvce]',
                      'libx264 [software]', 'libx265 [software]', 'libaom-av1 [software]'):
            self.assertIn(token, body)
        self.assertIn('_ => None', body)
        self.assertIn('encoder.codec() != VideoCodec::H264 && encoder.hardware() != Some(true)', source('lib.rs'))
        self.assertIn('hardware: encoder.hardware().unwrap_or(false)', source('lib.rs'))
        self.assertIn('硬件属性未知', source('observation.rs'))

    def test_old_found_log_cannot_publish_exact_modes(self):
        ready = source('observation.rs').split('pub fn ready_encoder', 1)[1].split('#[derive(Default)]', 1)[0]
        self.assertIn('self.modes.ready().filter(|_| self.integration)', ready)
        self.assertNotIn('self.encoder.clone()', ready)
        self.assert_order(ready, 'if self.port_failed', 'if self.capture_failed || self.runtime_capture_failed', 'if self.modes.failed()')

    def test_pid_http_cancel_and_late_exit_gates_remain(self):
        ready = source('process.rs').split('pub fn ready(', 1)[1].split('pub fn submit(', 1)[0]
        self.assert_order(ready, 'check()?;', 'self.alive()?;', 'ready_encoder()?',
                          'ports::tcp_owned(self.child.pid, port)?', 'ports::serverinfo(endpoint, &check).is_ok()',
                          'check()?;', 'self.alive()?;', 'ready_encoder()?', 'return Ok(encoder)')
        self.assertIn('Duration::from_secs(30)', ready)
        for name in ('http', 'https', 'rtsp'):
            self.assertIn('endpoint.ports.' + name, ready)

    def test_restart_and_cleanup_still_join_and_remove_private_state(self):
        process, worker = source('process.rs'), source('worker.rs')
        self.assertIn('Arc::new(Mutex::new(Observation::default()))', process)
        restart = worker.split('fn restart(', 1)[1].split('fn emit(', 1)[0]
        self.assert_order(restart, 'ready = None', 'self.close_route()', 'session.process.stop()',
                          'SunshineProcess::spawn(', 'control.observation = Some(', 'self.finish_ready(')
        cleanup = worker.split('fn cleanup(', 1)[1].split('fn restart(', 1)[0]
        self.assert_order(cleanup, 'ready = None', 'self.close_route()', 's.process.stop()',
                          'process_result?;', 'session.config.clear_temporary()', 'Control::default()')
        stop = process.split('pub fn stop(', 1)[1].split('impl Drop', 1)[0]
        self.assert_order(stop, 'self.stdin.take()', 'self.child.request_close()',
                          'self.child.terminate()?', 'self.readers.drain(..)', 'reader.join()')


if __name__ == '__main__':
    unittest.main(verbosity=2)
