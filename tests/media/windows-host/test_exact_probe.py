# SPDX-License-Identifier: AGPL-3.0-only
"""精确模式的文件/内存回归；不执行媒体或 Rust。"""
import copy
import json
from pathlib import Path
import unittest
from stream_probe_evidence import ProbeReplay, RATES, envelope, check_snapshot, check_stream, check_exact_report

ROOT = Path(__file__).resolve().parents[3]


def events(round=1, failed=()):
    identity = dict(round=round, output=r'\\.\DISPLAY1', adapter='0:123', encoder='libx264', backend='software')
    return [dict(event='begin', round=round, output=identity['output'], count=5)] + [
        dict(identity, event='tuple', width=1280, height=720, fps=fps, bit_depth=8, hdr=False,
             accepted=fps not in failed, stage='configure' if fps in failed else 'idr',
             bitrate_bps=0 if fps in failed else 8000000) for fps in RATES
    ] + [dict(identity, event='end', count=5, complete=True, baseline=30 not in failed)]


def replay(values, instance=None):
    p = instance or ProbeReplay()
    p.feed('OREACH_HOST_INTEGRATION_V2')
    for v in values:
        p.feed('OREACH_STREAM_PROBE_V1 ' + json.dumps(v))
    return p


class ExactProbeTests(unittest.TestCase):
    def test_atomic_round_and_product_holes(self):
        p = replay(events()[:-1])
        self.assertIsNone(p.table)
        replay(events()[-1:], p)
        self.assertEqual(envelope(p.table['tuples']), 144)
        for hole, maximum in ((60, 30), (90, 60), (120, 90), (144, 120)):
            p = replay(events(failed=(hole,)))
            self.assertEqual(envelope(p.table['tuples']), maximum)
        self.assertIsNone(replay(events(failed=(30,))).table)

    def test_missing_duplicate_mismatched_truncated_and_end_reordering(self):
        variants = []
        original = events()
        variants += [original[:3] + original[4:], original[:3] + [original[2]] + original[3:],
                     original[:3] + [original[-1]] + original[3:]]
        for key, value in [('round', 2), ('encoder', 'h264_nvenc'), ('adapter', '0:124'), ('width', 1920),
                           ('stage', 'configure'), ('pin', 'not-a-real-pin'), ('accepted', 'true')]:
            values = copy.deepcopy(original)
            values[3][key] = value
            variants.append(values)
        for values in variants:
            with self.subTest(values=values[3]):
                self.assertIsNone(replay(values).table)
        p = replay(events())
        p.feed('OREACH_STREAM_PROBE_V1 {"event":')
        self.assertIsNone(p.table)

    def test_old_round_and_process_never_restore(self):
        p = replay(events(2, failed=(90,)))
        replay(events(1), p)
        self.assertEqual(envelope(p.table['tuples']), 60)
        replay(events(3)[:1], p)
        self.assertIsNone(p.table)
        replay(events(2)[-1:], p)
        self.assertIsNone(p.table)
        p.invalidate('process_exited')
        replay(events(3)[-1:], p)
        self.assertIsNone(p.table)
        self.assertIsNone(ProbeReplay().table)

    def test_stop_and_disconnect_preserve_lifecycle_semantics(self):
        p = replay(events())
        p.retire('stopping')
        replay(events(2), p)
        self.assertIsNone(p.table)
        worker = (ROOT / 'engine/host/windows/src/worker.rs').read_text(encoding='utf-8')
        self.assertIn('if seen.disconnected > session.disconnected', worker)
        self.assertIn('StopReason::PeerClosed', worker)

    def test_full_tuple_reordering_is_supported(self):
        v = events()
        p = replay([v[0], *reversed(v[1:-1]), v[-1]])
        self.assertEqual(envelope(p.table['tuples']), 144)

    def test_old_parser_and_binary_cannot_provide_new_modes(self):
        p = ProbeReplay()
        for line in ['OREACH_HOST_INTEGRATION_V1', 'Found H.264 encoder: libx264 [software]']:
            p.feed(line)
        for v in events():
            p.feed('OREACH_STREAM_PROBE_V1 ' + json.dumps(v))
        self.assertIsNone(p.table)
        self.assertEqual(envelope(replay(events()).table['tuples']), 144)
        p = ProbeReplay()
        p.feed('OREACH_HOST_INTEGRATION_V2', stdout=False)
        self.assertFalse(p.integration)

    def test_private_config_observation_requires_actual_session_and_revision(self):
        p = replay(events())
        p.feed('OREACH_STREAM_CONFIG_V1 ' + json.dumps(dict(event='begin', round=1, revision=1)))
        v = dict(events()[1], event='configured', revision=1, stage='session_created', fps_num=30, fps_den=1, bitrate_bps=5708000)
        del v['accepted']
        p.feed('OREACH_STREAM_CONFIG_V1 ' + json.dumps(v))
        self.assertEqual(p.stream['bitrate_bps'], 5708000)
        p.feed('OREACH_STREAM_CONFIG_V1 ' + json.dumps(dict(event='begin', round=1, revision=2)))
        p.feed('OREACH_STREAM_CONFIG_V1 ' + json.dumps(v))
        self.assertIsNone(p.stream)
        p.feed('OREACH_STREAM_CONFIG_V1 ' + json.dumps(dict(event='failed', round=1, revision=2)))
        self.assertIsNone(p.table)

    def test_cloud_snapshot_checks_default_bitrate_and_configuration_mismatch(self):
        rows = events(2)
        table = dict(round=2, output=rows[0]['output'], adapter='0:123', implementation='libx264 [software]',
                     hardware=False, hardware_reason=None, level='configure_and_idr', max_fps=144, tuples=rows[1:-1])
        cap = dict(codec='h264', max_width=1280, max_height=720, max_fps=144, bit_depths=[8], hdr=False,
                   hardware=False, implementation=table['implementation'])
        actual = dict(rows[1], event='configured', revision=1, stage='session_created', fps_num=30, fps_den=1,
                      bitrate_bps=5708000)
        del actual['accepted']
        snapshot = dict(prepared=dict(offer=dict(codecs=[cap])), diagnostics=dict(pid=123,
                        stream_modes=dict(round=2, pending=False, failure=None, table=table, stream=actual)))
        self.assertEqual(check_stream(snapshot, 30, 8000, 1)['bitrate_bps'], 5708000)
        for field, value in [('bitrate_bps', 8000000), ('fps_num', 60), ('width', 1920), ('round', 1),
                             ('adapter', '0:456'), ('stage', 'launch')]:
            changed = copy.deepcopy(snapshot)
            changed['diagnostics']['stream_modes']['stream'][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_stream(changed, 30, 8000, 1)
        changed = copy.deepcopy(snapshot)
        changed['diagnostics']['stream_modes']['table']['tuples'][2].update(accepted=False, stage='configure')
        with self.assertRaisesRegex(ValueError, 'hole'):
            check_snapshot(changed)

    def test_full_cloud_report_requires_all_cases_source_and_actual_values(self):
        identity = dict(source_sha='unit-source', run_id='1', run_attempt='1')
        report = dict(identity, scope='configure_and_idr_not_throughput', status='passed', skips=0, cases=[])
        for fps, budget in [(30, b) for b in (8000, 2000, 14000, 20000)] + [(f, 8000) for f in RATES[1:]]:
            rows = events(2)
            table = dict(round=2, output=rows[0]['output'], adapter='0:123', implementation='libx264 [software]',
                         hardware=False, level='configure_and_idr', max_fps=144, tuples=rows[1:-1])
            cap = dict(codec='h264', max_width=1280, max_height=720, max_fps=144, bit_depths=[8], hdr=False,
                       hardware=False, implementation=table['implementation'])
            target = budget * 80 // 100
            target -= min(512 if budget >= 15000 else 192, target // 5)
            target -= min(500, target // 10)
            actual = dict(rows[1], event='configured', revision=1, fps=fps, fps_num=fps, fps_den=1,
                          stage='session_created', bitrate_bps=target * 1000)
            del actual['accepted']
            observed = dict(prepared=dict(offer=dict(codecs=[cap])), diagnostics=dict(pid=123,
                            stream_modes=dict(round=2, pending=False, failure=None, table=table, stream=actual)))
            report['cases'].append(dict(fps=fps, budget_kbps=budget, status='passed',
                result='session_configured_and_access_unit', pid=123, probe=dict(round=1, max_fps=144),
                actual=actual, observed=observed))
        self.assertEqual(len(check_exact_report(report, identity)), 8)
        for change in ('missing', 'source', 'skip', 'failed', 'fake_actual', 'false_rejection'):
            bad = copy.deepcopy(report)
            if change == 'missing': bad['cases'].pop()
            elif change == 'source': bad['source_sha'] = 'old'
            elif change == 'skip': bad['skips'] = 1
            elif change == 'failed': bad['cases'][0]['status'] = 'failed'
            elif change == 'fake_actual': bad['cases'][0]['actual']['bitrate_bps'] = 8000000
            elif change == 'false_rejection':
                bad['cases'][0].update(result='explicitly_rejected', error=dict(code='unsupported'))
            with self.subTest(change=change), self.assertRaises(ValueError):
                check_exact_report(bad, identity)

    def test_production_sources_wire_current_evidence_and_patch_origin(self):
        src = ROOT / 'engine/host/windows/src'
        worker = (src / 'worker.rs').read_text(encoding='utf-8')
        self.assertIn('let encoder = seen.ready_encoder().ok()??', worker)
        self.assertIn('ready.offer.codecs = vec![codec(&encoder)]', worker)
        self.assertIn('"stream_modes":seen.as_ref().map(|v| v.modes.diagnostics())', worker)
        self.assertIn('value["integration"] != 2', (src / 'config.rs').read_text())
        process = (src / 'process.rs').read_text(encoding='utf-8')
        for reason in ('stdout_closed', 'process_exited', 'stopping'):
            self.assertIn(f'retire("{reason}")', process)
        patch = (ROOT / 'engine/host/windows/upstream/0001-oreach-controlled-host.patch').read_text(encoding='utf-8')
        for needle in ('validate_config(disp, *encoder, config, &actual, &stage)', 'probe_stream_modes(round, output)',
                       'observe_encode_session(*session)', 'enc_config.rcParams.averageBitRate',
                       'OREACH STREAM MODE UNSUPPORTED', 'std::try_to_lock', 'std::make_shared<safe::mail_raw_t>()'):
            self.assertIn(needle, patch)


if __name__ == '__main__':
    unittest.main(verbosity=2)
