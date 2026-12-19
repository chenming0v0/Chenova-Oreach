# SPDX-License-Identifier: AGPL-3.0-only
"""校验固定 Onexus revision 与真实 relay harness 的源码合同。"""
import ast
import os
import re
from pathlib import Path
import subprocess
import sys
from types import SimpleNamespace
import unittest
from unittest import mock

HERE = Path(__file__).resolve().parent
REPOSITORY = HERE.parents[3]
sys.path.insert(0, str(HERE))
import run_cloud


class RelayBackendContractTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        default_source = REPOSITORY.parent / "Chenova-Onexus"
        cls.onexus = Path(os.environ.get("ONEXUS_SOURCE", default_source)).resolve()
        cls.workflow = (REPOSITORY / ".github/workflows/engine-control.yml").read_text(encoding="utf-8")
        cls.harness = Path(run_cloud.__file__).read_text(encoding="utf-8")

    def test_full_backend_revision_is_consistent(self):
        revision = run_cloud.EXPECTED_BACKEND_SHA
        self.assertRegex(revision, r"^[0-9a-f]{40}$")
        actual = subprocess.run(
            ["git", "-C", str(self.onexus), "rev-parse", "HEAD"],
            check=True,
            capture_output=True,
            text=True,
        ).stdout.strip()
        self.assertEqual(revision, actual)
        checkouts = re.findall(
            r"repository:\s*chenming0v0/Chenova-Onexus\s*\n\s*ref:\s*([0-9a-f]{40})",
            self.workflow,
        )
        # 中继和控制面场景共享 Linux 任务中一次检出、构建的后端。
        self.assertEqual([revision], checkouts)
        self.assertEqual([revision, revision], re.findall(r"--backend-sha (\S+)", self.workflow))
        self.assertEqual(2, self.workflow.count("../build/onexus-control-plane/target/release/onexus-server"))
        self.assertLess(self.workflow.index("Verify pinned relay backend contract"),
                        self.workflow.index("Build fixed real control-plane server"))
        self.assertNotIn("b5cf51fbbd1afaa7c61981bf89b448570411128f", self.workflow)

    def test_init_command_matches_onexus_cli_and_enables_turn(self):
        cli = (self.onexus / "server/src/cli.rs").read_text(encoding="utf-8")
        self.assertIn("relay_ip: Option<std::net::Ipv4Addr>", cli)
        self.assertIn("Some(relay::config::RelayConfig::new(ip))", cli)
        self.assertRegex(cli, r"tls_cert:\s*Option<PathBuf>")
        self.assertRegex(cli, r"tls_key:\s*Option<PathBuf>")
        command = run_cloud.build_init_command(
            "onexus-server",
            "server-state",
            "https://127.0.0.1:4444",
            "127.0.0.1:4445",
        )
        self.assertIn("--relay-ip", command)
        self.assertEqual(run_cloud.RELAY_PUBLIC_IP, command[command.index("--relay-ip") + 1])
        self.assertNotIn("--no-relay", command)
        self.assertNotIn("--tls-cert", command)
        self.assertNotIn("--tls-key", command)
        tree = ast.parse(self.harness)
        self.assertTrue(any(
            isinstance(node, ast.Call)
            and isinstance(node.func, ast.Attribute)
            and node.func.attr == "run"
            and node.args
            and isinstance(node.args[0], ast.Call)
            and isinstance(node.args[0].func, ast.Name)
            and node.args[0].func.id == "build_init_command"
            for node in ast.walk(tree)
        ))

    def test_generated_config_matches_strict_relay_schema(self):
        config_source = (self.onexus / "server/src/config.rs").read_text(encoding="utf-8")
        relay_source = (self.onexus / "server/src/relay/config.rs").read_text(encoding="utf-8")
        self.assertRegex(config_source, r"#\[serde\(deny_unknown_fields\)\]\s*pub struct Config")
        self.assertIn("pub relay: Option<crate::relay::config::RelayConfig>", config_source)
        match = re.search(r"#\[serde\(deny_unknown_fields\)\]\s*pub struct RelayConfig\s*\{([^}]*)\}", relay_source, re.S)
        self.assertIsNotNone(match)
        fields = re.findall(r"pub\s+(\w+)\s*:", match.group(1))
        self.assertEqual(
            ["enabled", "bind", "public_ip", "min_port", "max_port", "bytes_per_second", "packets_per_second"],
            fields,
        )
        constructor = relay_source.split("pub fn new", 1)[1].split("pub fn validate", 1)[0]
        for expected in ("enabled: true", '"0.0.0.0:3478"', "min_port: 49152", "max_port: 49279",
                         "bytes_per_second: 4_000_000", "packets_per_second: 8000"):
            self.assertIn(expected, constructor)
        self.assertNotIn('value["relay"]', self.harness)
        self.assertNotIn("config.write_text", self.harness)

    def test_tls_default_and_capability_gate_match_backend(self):
        tls_source = (self.onexus / "server/src/tls.rs").read_text(encoding="utf-8")
        meta_source = (self.onexus / "server/src/api/meta.rs").read_text(encoding="utf-8")
        self.assertIn("generate_simple_self_signed(vec![host.clone()])?", tls_source)
        self.assertIn('"relay":config.relay.as_ref().is_some_and(|r|r.enabled)', meta_source)
        self.assertIn('capabilities = fetch_json(upstream + "/v0/capabilities", context)', self.harness)
        self.assertIn("require_relay_capability(capabilities)", self.harness)
        self.assertIn("ssl.create_default_context(cafile=cert)", self.harness)
        self.assertLess(self.harness.index('health = fetch_json(upstream + "/v0/health", context)'),
                        self.harness.index('capabilities = fetch_json(upstream + "/v0/capabilities", context)'))
        self.assertLess(self.harness.index("require_relay_capability(capabilities)"),
                        self.harness.index("control.FaultProxy("))
        run_cloud.require_relay_capability({"features": {"relay": True}})
        for negative in ({"features": {"relay": False}}, {"features": {}}, {}, None):
            with self.subTest(negative=negative), self.assertRaises(RuntimeError):
                run_cloud.require_relay_capability(negative)

    def test_three_real_lifecycle_cases_remain_ordinary_tests(self):
        self.assertEqual(
            [
                "relay_approved_media_1400_rolls_past_candidate_window_then_revokes",
                "relay_logout_closes_retained_media_and_releases_credentials",
                "relay_one_side_renewal_cannot_extend_other_media_lease",
            ],
            run_cloud.CASES,
        )
        self.assertIn('"--", "--exact", "--nocapture", "--test-threads=1"', self.harness)
        self.assertIn("OREACH_TEST_PIN=", self.harness)
        self.assertNotIn("--ignored", self.harness)

    def test_workflow_prepares_binaries_before_fail_closed_namespace(self):
        prepare = self.workflow.index("Prepare relay tests outside isolated network")
        isolated = self.workflow.index("Real HTTPS and UDP relay lifecycle")
        harness = self.workflow.index("python -B core/tests/relay/run_cloud.py", isolated)
        self.assertLess(prepare, isolated)
        self.assertLess(isolated, harness)
        self.assertIn("cargo +1.100.1 test --locked -p oreach-core --lib control_plane::relay::tests --no-run", self.workflow)
        self.assertIn("cargo +1.100.1 test --locked -p oreach-core --test relay_control_plane --no-run", self.workflow)
        for required in (
            "sudo -n --preserve-env=",
            "unshare --net",
            "ip link set lo up",
            "ip address add 11.87.0.1/32 dev lo",
            "ip -4 route get 11.87.0.1",
            "ip -4 route show default",
            "ip -6 route show default",
            "setpriv --reuid",
            "CARGO_NET_OFFLINE=true",
            "-u HTTPS_PROXY",
            "ONEXUS_HOST_NETNS_ID=",
            "ONEXUS_EXPECTED_UID=",
        ):
            self.assertIn(required, self.workflow)
        isolated_step = self.workflow[isolated:self.workflow.index("      - name:", isolated + 1)]
        self.assertLess(isolated_step.index("unshare --net"), isolated_step.index("python -B core/tests/relay/run_cloud.py"))

    def test_harness_checks_namespace_uid_routes_and_offline_boundary(self):
        self.assertIn("validate_isolated_runner()", self.harness)
        self.assertLess(self.harness.index("validate_isolated_runner()"), self.harness.index("for name in CASES:"))
        self.assertIn('["cargo", "test", "--offline", "--locked", "-p", "oreach-core", "--lib", "control_plane::relay::tests"]', self.harness)
        environment = {
            "ONEXUS_HOST_NETNS_ID": "net:[100]",
            "ONEXUS_EXPECTED_UID": "1001",
            "CARGO_NET_OFFLINE": "true",
            "NO_PROXY": "localhost,127.0.0.1,11.87.0.1",
            "no_proxy": "localhost,127.0.0.1,11.87.0.1",
        }

        def command_result(command, **_kwargs):
            if command[:4] == ["ip", "-j", "address", "show"]:
                stdout = '[{"ifname":"lo","addr_info":[{"family":"inet","local":"11.87.0.1","prefixlen":32}]}]'
            elif command[:3] == ["ip", "-4", "route"] and command[3] == "get":
                stdout = "local 11.87.0.1 dev lo src 11.87.0.1 uid 1001\n"
            else:
                stdout = ""
            return SimpleNamespace(stdout=stdout)

        with mock.patch.dict(os.environ, environment, clear=True), \
                mock.patch.object(os, "readlink", return_value="net:[200]"), \
                mock.patch.object(os, "getuid", return_value=1001, create=True), \
                mock.patch.object(run_cloud.subprocess, "run", side_effect=command_result):
            run_cloud.validate_isolated_runner()

        failure_cases = (
            ({**environment, "CARGO_NET_OFFLINE": "false"}, "net:[200]", 1001, command_result),
            ({**environment, "HTTPS_PROXY": "https://proxy.invalid"}, "net:[200]", 1001, command_result),
            (environment, "net:[100]", 1001, command_result),
            (environment, "net:[200]", 1002, command_result),
            (environment, "net:[200]", 1001, lambda command, **kwargs: SimpleNamespace(
                stdout="default via 192.0.2.1 dev eth0\n"
                if command[-1] == "default"
                else command_result(command, **kwargs).stdout
            )),
        )
        for env, netns, uid, runner in failure_cases:
            with self.subTest(env=env, netns=netns, uid=uid), \
                    mock.patch.dict(os.environ, env, clear=True), \
                    mock.patch.object(os, "readlink", return_value=netns), \
                    mock.patch.object(os, "getuid", return_value=uid, create=True), \
                    mock.patch.object(run_cloud.subprocess, "run", side_effect=runner), \
                    self.assertRaises((RuntimeError, subprocess.CalledProcessError)):
                run_cloud.validate_isolated_runner()


if __name__ == "__main__":
    result = unittest.main(verbosity=2, exit=False).result
    raise SystemExit(0 if result.wasSuccessful() else 1)
