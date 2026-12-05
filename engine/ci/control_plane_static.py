# SPDX-License-Identifier: AGPL-3.0-only
"""不编译：核对控制面字段、调用链、签名向量、换行与脚本语法。"""
import argparse
import ast
import base64
import json
from pathlib import Path
import re
import struct
import tomllib


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--onexus", type=Path, default=Path(__file__).resolve().parents[3] / "Chenova-Onexus")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    engine = Path(__file__).resolve().parents[1]
    src = engine / "core/src"
    files = [src / (name + ".rs") for name in ("lib", "backend", "coordination", "devices", "routes", "tunnel")]
    files += sorted((src / "control_plane").glob("*.rs"))
    files += sorted((engine / "core/tests").glob("control_plane*.rs"))
    files += sorted((engine / "core/tests").glob("route*.rs"))
    files += sorted((engine / "ffi/tests").glob("control_plane*.rs"))
    files += sorted((engine / "ci").glob("control_plane*.py"))
    records = []
    for file in files:
        data = file.read_bytes()
        text = data.decode("utf-8")
        assert b"\r" not in data and not data.startswith(b"\xef\xbb\xbf") and data.endswith(b"\n"), file
        assert all(line == line.rstrip() for line in text.splitlines()), file
        if file.suffix == ".py":
            ast.parse(text)
        records.append({"path": file.relative_to(engine).as_posix(), "size_bytes": len(data)})
    dependencies = tomllib.loads((engine / "core/Cargo.toml").read_text())["dependencies"]
    assert dependencies["ed25519-dalek"]["version"] == "=2.2.0"
    import yaml
    sibling = args.onexus.parent / "openapi.yaml"
    contract_path = sibling if sibling.is_file() else args.onexus / "openapi.yaml"
    spec = yaml.safe_load(contract_path.read_text(encoding="utf-8"))
    schemas = spec["components"]["schemas"]
    expected = {
        "ChallengeRequest": {"device_id", "identity_key"},
        "RegisterDeviceRequest": {"challenge_id", "device_id", "identity_key", "proof", "display_name", "platform"},
        "SessionCreateRequest": {"wire_version", "requested_grant"},
        "SessionDecisionRequest": {"expected_revision"},
        "PublishCandidatesRequest": {"candidate_generation", "candidates", "transport_identity"},
        "Candidate": {"kind", "transport", "address", "port", "expires_at"},
    }
    for name, keys in expected.items():
        assert set(schemas[name]["required"]) == keys, name
    challenge = schemas["DeviceChallenge"]["examples"][0]
    dec = lambda value: base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))
    bstr = lambda value: struct.pack(">H", len(value.encode())) + value.encode()
    payload = (b"ornova/register/v0\0" + bytes.fromhex(challenge["server_instance_id"])
               + bstr(challenge["normalized_https_origin"]) + bstr(challenge["account_subject"])
               + bytes.fromhex(challenge["challenge_id"]) + dec(challenge["nonce"])
               + struct.pack(">Q", challenge["expires_at"]) + bytes.fromhex(challenge["device_id"])
               + dec(challenge["identity_key"]["public_key"]))
    assert payload == dec(challenge["signing_input"])
    source = {p.name: p.read_text(encoding="utf-8") for p in files if p.suffix == ".rs" and "tests" not in p.parts}
    assert "SigningKey::from_pkcs8_pem" in source["registration.rs"]
    assert source["registration.rs"].index('"signing_input"') < source["registration.rs"].index("SigningKey::from_pkcs8_pem")
    assert "Zeroizing::new(identity.to_pkcs8_pem()" in source["registration.rs"]
    assert "session::serve(transport, receiver" in source["transport.rs"]
    assert not any(re.search(r"\b(?:transport|session)\.recv\(", content) for content in source.values())
    assert "coordination::connect_with_profile(" in source["transport.rs"] and "listener_with_profile(" in source["transport.rs"]
    assert '.dial(network, peer, None, port' in source["tunnel.rs"]
    assert "permission_denied" in source["tunnel.rs"] and "trusted" in source["tunnel.rs"]
    assert "direct-quic" in source["routes.rs"] and '"path":"relay"' not in source["routes.rs"]
    assert '"route_expired"' in source["routes.rs"] and "r.target != target" in source["routes.rs"]
    for status in (401, 403, 429):
        assert f"({status}, _)" in source["backend.rs"]
    assert "request_cancellable" in source["backend.rs"] and "shutdown_timeout" in source["backend.rs"]
    # 允许记录错误码和租约修订号。凭据、线路邀请和整份快照不能进入日志。
    for content in source.values():
        for log in re.findall(r'\b(?:println|eprintln|dbg)!\s*\((.*?)\);', content, flags=re.S):
            assert not re.search(r'\b(?:admission_secret|route_offer|route_permit|device_token|account_token|verification_code|pkcs8_pem|value|snapshot)\b', log)
    report = {"result": "static_passed", "files": records, "request_schemas": sorted(expected),
              "registration_vector": "formal OpenAPI byte-for-byte", "rust_compiled": False,
              "real_network_executed": False}
    if args.output:
        args.output.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: value for key, value in report.items() if key != "files"}, ensure_ascii=False))
    print(f"Checked {len(files)} owned files")


if __name__ == "__main__":
    main()
