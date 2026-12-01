# SPDX-License-Identifier: AGPL-3.0-only
"""编码器合同的源码接线与内存日志回放；不执行 Rust、Sunshine 或媒体。"""
import ast
from dataclasses import dataclass, field
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[3]
SRC = ROOT / 'engine/host/windows/src'
HARDWARE = (
    'h264_nvenc [nvenc]',
    'h264_qsv [quicksync]',
    'h264_amf [amdvce]',
    'h264_mf [mediafoundation]',
)
SOFTWARE = 'libx264 [software]'
INTEGRATION = 'OREACH_HOST_INTEGRATION_V1'
FINAL_FAILURES = (
    'Unable to find display or encoder during startup.',
    'Video failed to find working encoder',
)


def source(name):
    return (SRC / name).read_text(encoding='utf-8')


def hardware_mapping():
    body = source('encoder.rs').split('let hardware = match name {', 1)[1].split('};', 1)[0]
    mapping = {}
    for names, value in re.findall(r'((?:\s*"[^"]+"\s*\|?)+)\s*=> Some\((true|false)\)', body):
        for name in re.findall(r'"([^"]+)"', names):
            mapping[name] = value == 'true'
    return mapping


def config_values():
    body = source('config.rs').split('let config = format!(concat!(', 1)[1].split('), endpoint.base_port', 1)[0]
    text = ''.join(ast.literal_eval(value) for value in re.findall(r'"(?:[^"\\]|\\.)*"', body))
    return dict(line.split(' = ', 1) for line in text.splitlines())


@dataclass
class ProbeReplay:
    """独立合同模型；真实 Rust Scanner 与 Ready 的执行仍由云端单测覆盖。"""
    integration: bool = False
    selected: str | None = None
    failure: str | None = None
    cancelled: bool = False
    alive: bool = True
    mapping: dict = field(default_factory=hardware_mapping)

    def feed(self, message, stdout=True):
        if stdout and message == INTEGRATION:
            self.integration = True
        if stdout and message.startswith('Found H.264 encoder: '):
            name = message.removeprefix('Found H.264 encoder: ')
            self.selected = name if re.fullmatch(r'[\w.-]+ \[[\w.-]+\]', name, re.ASCII) else None
        if any(value in message for value in FINAL_FAILURES):
            self.failure = 'capture_unavailable'
        if "Couldn't bind" in message or 'Address already in use' in message:
            self.failure = 'port_in_use'
        if self.selected and 'Could not encode video packet' in message:
            self.failure = 'capture_unavailable'

    def ready(self, owned=True, serverinfo=True):
        if self.cancelled:
            raise RuntimeError('cancelled')
        if not self.alive:
            raise RuntimeError('process_exited')
        if self.failure:
            raise RuntimeError(self.failure)
        if not (self.integration and self.selected and owned and serverinfo):
            return None
        return {'implementation': self.selected, 'hardware': self.mapping.get(self.selected, False)}


class EncoderSelectionTests(unittest.TestCase):
    def assert_order(self, text, *parts):
        start = 0
        for part in parts:
            index = text.find(part, start)
            self.assertGreaterEqual(index, 0, part)
            start = index + len(part)

    def test_config_uses_upstream_auto_and_retains_software_fallback(self):
        config = config_values()
        self.assertNotIn('encoder', config)
        for key, value in {
            'capture': 'ddx', 'hevc_mode': '1', 'av1_mode': '1',
            'sw_preset': 'ultrafast', 'sw_tune': 'zerolatency',
            'max_stream_resolution': '1280x720', 'min_log_level': 'info',
        }.items():
            self.assertEqual(config[key], value)

    def test_only_verified_full_backend_pairs_claim_hardware(self):
        self.assertEqual(hardware_mapping(), {**dict.fromkeys(HARDWARE, True), SOFTWARE: False})
        for name in (*HARDWARE, SOFTWARE, 'h264_future [nvenc]', 'h264_nvenc [software]'):
            replay = ProbeReplay()
            replay.feed(INTEGRATION)
            replay.feed(f'Found H.264 encoder: {name}')
            self.assertEqual(replay.ready(), {'implementation': name, 'hardware': name in HARDWARE})
        codec = source('lib.rs')
        for value in ('codec: VideoCodec::H264', 'max_width: 1280', 'max_height: 720',
                      'max_fps: 30', 'bit_depths: vec![8]', 'hdr: false',
                      'hardware: encoder.hardware().unwrap_or(false)',
                      'implementation: encoder.implementation().into()'):
            self.assertIn(value, codec)
        self.assertIn('_ => None', source('encoder.rs'))

    def test_failed_candidates_do_not_block_real_software_fallback(self):
        replay = ProbeReplay()
        for message in (INTEGRATION, 'Trying encoder [nvenc]', 'Creating encoder [h264_nvenc]',
                        'Encoder [nvenc] failed', 'Trying encoder [quicksync]',
                        'Encoder [quicksync] is not supported on this GPU',
                        'Trying encoder [software]', 'Creating encoder [libx264]',
                        'Found HEVC encoder: hevc_nvenc [nvenc]'):
            replay.feed(message)
            self.assertIsNone(replay.ready())
        replay.feed(f'Found H.264 encoder: {SOFTWARE}')
        self.assertEqual(replay.ready(), {'implementation': SOFTWARE, 'hardware': False})
        scanner = source('observation.rs').split('#[cfg(test)]', 1)[0]
        self.assert_order(scanner, 'if stdout {', 'message.strip_prefix("Found H.264 encoder: ")',
                          'out.encoder = SelectedEncoder::from_probe(name)')
        self.assertNotIn('ends_with("[software]")', source('process.rs'))

    def test_integration_and_stdout_evidence_are_both_required(self):
        replay = ProbeReplay()
        replay.feed(f'Found H.264 encoder: {HARDWARE[0]}', stdout=False)
        replay.feed(INTEGRATION, stdout=False)
        self.assertIsNone(replay.ready())
        replay.feed(f'Found H.264 encoder: {HARDWARE[0]}')
        self.assertIsNone(replay.ready())
        replay.feed(INTEGRATION)
        self.assertTrue(replay.ready()['hardware'])
        scanner = source('observation.rs')
        self.assertIn('if stdout && message == "OREACH_HOST_INTEGRATION_V1"', scanner)
        self.assertIn('self.encoder.clone().filter(|_| self.integration)', scanner)

    def test_final_failure_overrides_ready_even_if_http_is_available(self):
        for failure, expected in [(v, 'capture_unavailable') for v in FINAL_FAILURES] + [
            ("Couldn't bind HTTP server", 'port_in_use'),
            ('Could not encode video packet', 'capture_unavailable'),
        ]:
            replay = ProbeReplay()
            replay.feed(INTEGRATION)
            replay.feed(f'Found H.264 encoder: {HARDWARE[1]}')
            self.assertIsNotNone(replay.ready())
            replay.feed(failure)
            replay.feed(f'Found H.264 encoder: {SOFTWARE}')
            with self.assertRaisesRegex(RuntimeError, expected):
                replay.ready()
        scanner = source('observation.rs')
        self.assert_order(scanner, 'if self.port_failed',
                          'if self.capture_failed || self.runtime_capture_failed',
                          'Ok(self.encoder.clone().filter(|_| self.integration))')
        for failure in FINAL_FAILURES:
            self.assertIn(f'line.contains("{failure}")', scanner)

    def test_pid_http_cancel_and_late_exit_gates_remain_in_ready(self):
        replay = ProbeReplay()
        replay.feed(INTEGRATION)
        replay.feed(f'Found H.264 encoder: {HARDWARE[2]}')
        self.assertIsNone(replay.ready(owned=False))
        self.assertIsNone(replay.ready(serverinfo=False))
        replay.cancelled = True
        with self.assertRaisesRegex(RuntimeError, 'cancelled'):
            replay.ready()
        replay.cancelled = False
        replay.alive = False
        with self.assertRaisesRegex(RuntimeError, 'process_exited'):
            replay.ready()
        ready = source('process.rs').split('pub fn ready(', 1)[1].split('pub fn submit(', 1)[0]
        self.assert_order(ready, 'check()?;', 'self.alive()?;', 'ready_encoder()?',
                          'ports::tcp_owned(self.child.pid, port)?',
                          'ports::serverinfo(endpoint, &check).is_ok()',
                          'check()?;', 'self.alive()?;', 'ready_encoder()?', 'return Ok(encoder)')
        for port in ('http', 'https', 'rtsp'):
            self.assertIn(f'endpoint.ports.{port}', ready)
        self.assertIn('endpoint.base_port + 1', ready)
        self.assertIn('Duration::from_secs(30)', ready)

    def test_restart_and_cleanup_discard_previous_process_evidence(self):
        old = ProbeReplay()
        old.feed(INTEGRATION)
        old.feed(f'Found H.264 encoder: {HARDWARE[0]}')
        self.assertTrue(old.ready()['hardware'])
        new = ProbeReplay()
        self.assertIsNone(new.ready())
        new.feed(INTEGRATION)
        self.assertIsNone(new.ready())
        new.feed(f'Found H.264 encoder: {SOFTWARE}')
        self.assertFalse(new.ready()['hardware'])
        process = source('process.rs')
        self.assertIn('Arc::new(Mutex::new(Observation::default()))', process)
        worker = source('worker.rs')
        restart = worker.split('fn restart(', 1)[1].split('fn emit(', 1)[0]
        self.assert_order(restart, 'ready = None', 'self.close_route()', 'session.process.stop()',
                          'SunshineProcess::spawn(', 'control.observation = Some(', 'self.finish_ready(')
        cleanup = worker.split('fn cleanup(', 1)[1].split('fn restart(', 1)[0]
        self.assert_order(cleanup, 'ready = None', 'self.close_route()', 's.process.stop()',
                          'process_result?;', 'session.config.clear_temporary()', 'Control::default()')
        stop = process.split('pub fn stop(', 1)[1].split('impl Drop', 1)[0]
        self.assert_order(stop, 'self.stdin.take()', 'self.child.request_close()',
                          'self.child.terminate()?', 'self.readers.drain(..)', 'reader.join()')

    def test_prepared_offer_and_diagnostics_consume_selected_evidence(self):
        worker = source('worker.rs')
        finish = worker.split('fn finish_ready(', 1)[1].split('fn authorize(', 1)[0]
        self.assert_order(finish, 'session.process.ready(', 'native::normal_desktop()?',
                          'session.config.fingerprint()?', 'codecs: vec![codec(&encoder)]',
                          'self.check(', 'if control.stop', 'control.ready = Some(prepared.clone())')
        self.assertIn('codecs: ready.map(|v| v.offer.codecs).unwrap_or_default()', worker)
        self.assertIn('"encoder_hardware":', worker)
        self.assertIn('硬件属性未知', source('observation.rs'))


if __name__ == '__main__':
    unittest.main(verbosity=2)
