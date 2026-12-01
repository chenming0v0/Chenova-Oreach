# SPDX-License-Identifier: AGPL-3.0-only
"""客户端跨层证据校验；不签票、不发送 UDP、不合成协议响应。"""
import hashlib
import re

ONEXUS_SHA = "e17a398c04ed538367dda65026a3f7c054254f2a"
ORNOVA_SHA = "1c2c613f3a61eea277e22368598407875ee8a011"
CASE = "ticketed_punch_clients_approve_quic_cancel_revoke_and_replay"
STAGES = ("pending_cancelled", "primary_authorized", "primary_closed",
          "replay_fallback_authorized", "replay_closed", "revoke_authorized",
          "device_revoked", "engines_shutdown")


class CheckError(Exception):
    """异常正文只使用代码内固定标识，避免凭据进入报告。"""


def require(condition, code):
    if not condition:
        raise CheckError(code)


def digest(value):
    return hashlib.sha256(value.encode() if isinstance(value, str) else value).hexdigest()


def test_completed(returncode, log):
    require(returncode == 0, "engine_test_failed")
    require(re.search(r"test result: ok\. 1 passed; 0 failed; 0 ignored;", log) is not None,
            "engine_exact_test_count")
    require(f"test {CASE} ... ok" in log, "engine_exact_test_name")


def one(values, code):
    require(len(values) == 1, code)
    return values[0]


def verify(events, packets, checkpoints):
    require([v["stage"] for v in checkpoints] == list(STAGES), "engine_checkpoints_incomplete")
    marks = {v["stage"]: v for v in checkpoints}
    caps = [e for e in events if e["kind"] == "capabilities"]
    require(bool(caps), "capabilities_not_observed")
    require(all(e["implementation"] == "cf_edge" and e["relay"] is False
                and e["stun_endpoints"] == [] for e in caps), "capabilities_contract")
    # false 会让真实 Engine 跳过整个分支；必须失败，不能把 host 直连作为携票成功。
    require(all(e["punch"] is True for e in caps), "production_punch_gate_disabled")
    require(not any(e["kind"] == "observer_error" for e in events), "https_observer_failed")
    sessions = [marks[k]["session_sha256"] for k in
                ("pending_cancelled", "primary_authorized", "replay_fallback_authorized", "revoke_authorized")]
    require(len(set(sessions)) == 4, "sessions_not_distinct")
    pending = sessions[0]
    require(not any(e.get("session_sha256") == pending and e["kind"] in
                    ("grant", "candidates", "accepted") for e in events), "cancelled_session_continued")
    require(any(e["kind"] == "closed" and e["session_sha256"] == pending for e in events),
            "pending_cancel_not_forwarded")
    for established, ended in (("primary_authorized", "primary_closed"),
                               ("replay_fallback_authorized", "replay_closed"),
                               ("revoke_authorized", "device_revoked")):
        require(marks[established]["session_sha256"] == marks[ended]["session_sha256"], "revoked_wrong_session")
        require(marks[ended]["time"] >= marks[established]["time"], "revocation_order")
    summary = []
    for label, end_label in (("primary_authorized", "primary_closed"), ("revoke_authorized", "device_revoked")):
        mark = marks[label]
        sid = mark["session_sha256"]
        accepted = one([e for e in events if e["kind"] == "accepted" and e["session_sha256"] == sid],
                       "accepted_session_missing_or_duplicate")
        devices = accepted["devices"]
        require(len(devices) == 2 and len(set(devices)) == 2, "approved_devices")
        grants = [e for e in events if e["kind"] == "grant" and e["session_sha256"] == sid]
        require(len(grants) == 2 and {g["device_sha256"] for g in grants} == set(devices), "both_clients_must_issue")
        require(len({g["ticket_sha256"] for g in grants}) == 2, "devices_share_ticket")
        candidates = [e for e in events if e["kind"] == "candidates" and e["session_sha256"] == sid]
        hosts = {}
        responses = {}
        for grant in grants:
            device = grant["device_sha256"]
            require(not grant["replayed"] and grant["delivered_ticket_sha256"] == grant["ticket_sha256"],
                    "positive_response_modified")
            require(accepted["time"] <= grant["time"] < mark["time"], "grant_before_approval_or_after_tls")
            c = one([v for v in candidates if v["device_sha256"] == device], "client_candidates_missing")
            host = one([v for v in c["candidates"] if v["kind"] == "host"], "host_candidate_missing")
            endpoint = [host["address"], host["port"]]
            hosts[device] = endpoint
            sent = one([p for p in packets if p["kind"] == "stun_request"
                        and p["ticket_sha256"] == grant["ticket_sha256"]], "client_ticket_not_sent_once")
            require(sent["source"] == endpoint, "stun_not_candidate_socket")
            require(sent["destination"] in grant["endpoints"], "stun_wrong_destination")
            require(grant["time"] <= sent["time"] < grant["expires_at"], "stun_outside_ticket_lifetime")
            received = one([p for p in packets if p["kind"] == "stun_response" and p["transaction"] == sent["transaction"]],
                           "stun_success_missing")
            require(received["source"] == sent["destination"] and received["destination"] == endpoint,
                    "stun_response_source")
            require(received["mapped"] == endpoint, "stun_mapping_not_observed_socket")
            require(sent["time"] <= received["time"] <= c["time"] < mark["time"], "stun_candidate_order")
            # loopback 的真实映射等于 host，生产实现不重复发布 srflx。
            require([v["kind"] for v in c["candidates"]] == ["host"], "loopback_candidate_contract")
            responses[device] = received["time"]
        quic = []
        for device in devices:
            peer = next(v for v in devices if v != device)
            flow = [p for p in packets if p["kind"] == "quic" and p["source"] == hosts[device]
                    and p["destination"] == hosts[peer] and max(responses.values()) <= p["time"] <= mark["time"]]
            require(bool(flow), "quic_did_not_reuse_stun_socket")
            quic.append({"source": hosts[device], "destination": hosts[peer], "packets": len(flow)})
        terminal = marks[end_label]["time"]
        require(not any(p["kind"] == "stun_request" and p["ticket_sha256"] in {g["ticket_sha256"] for g in grants}
                        and p["time"] > terminal for p in packets), "revoked_ticket_still_probing")
        summary.append({"session_sha256": sid, "tickets": [g["ticket_sha256"] for g in grants],
                        "same_socket_quic": quic, "mapped_address_source": "real_rust_xor_mapped_equals_loopback_socket"})
    replay_sid = sessions[2]
    replays = [e for e in events if e["kind"] == "grant" and e["session_sha256"] == replay_sid]
    require(len(replays) == 2 and all(e["replayed"] for e in replays), "real_foreign_grant_not_replayed")
    accepted = one([e for e in events if e["kind"] == "accepted" and e["session_sha256"] == replay_sid],
                   "replay_session_not_approved")
    require({e["device_sha256"] for e in replays} == set(accepted["devices"]), "replay_both_devices")
    for replay in replays:
        require(replay["delivered_session_sha256"] == sessions[1], "replay_not_from_other_real_session")
        original = one([e for e in events if e["kind"] == "grant" and e["session_sha256"] == sessions[1]
                        and e["device_sha256"] == replay["device_sha256"]], "replay_original_missing")
        require(replay["delivered_response_sha256"] == original["response_sha256"], "replay_response_not_original")
        require(replay["delivered_ticket_sha256"] == original["ticket_sha256"], "replay_ticket_not_original")
        require(replay["time"] < original["expires_at"], "replay_ticket_already_expired")
        c = one([e for e in events if e["kind"] == "candidates" and e["session_sha256"] == replay_sid
                 and e["device_sha256"] == replay["device_sha256"]], "replay_candidates_missing")
        require([v["kind"] for v in c["candidates"]] == ["host"], "foreign_ticket_added_candidate")
        require(not any(p["kind"] == "stun_request" and replay["time"] <= p["time"] <= marks["replay_closed"]["time"]
                        and p["ticket_sha256"] in (original["ticket_sha256"], replay["ticket_sha256"]) for p in packets),
                "foreign_grant_was_used")
    for sid in sessions[1:3]:
        require(any(e["kind"] == "closed" and e["session_sha256"] == sid for e in events), "close_not_forwarded")
    require(any(e["kind"] == "device_revoked" and marks["revoke_authorized"]["time"] <= e["time"]
                <= marks["device_revoked"]["time"] for e in events), "device_revoke_not_forwarded")
    return {"positive_sessions": summary, "foreign_response_rejections": 2,
            "loopback_protocol_chain": True, "public_nat_verified": False, "hardware_media_verified": False}
