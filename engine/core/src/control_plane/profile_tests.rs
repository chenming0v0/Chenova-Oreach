// SPDX-License-Identifier: AGPL-3.0-only
use super::*;

#[test]
fn account_checks_preserve_lease_cadence_except_after_auth_recovery() {
    let mut s = State::new(false);
    let scheduled = s.heartbeat_at;
    s.account_verified();
    assert_eq!(s.heartbeat_at, scheduled);

    s.heartbeat_error = Some(Error::new("rate_limited", ""));
    s.account_verified();
    assert_eq!(s.heartbeat_at, scheduled);
    assert_eq!(s.heartbeat_error.as_ref().unwrap().code, "rate_limited");

    s.heartbeat_error = Some(Error::new("unauthorized", ""));
    s.account_verified();
    assert!(s.heartbeat_error.is_none());
    assert!(s.heartbeat_at <= Instant::now());
}

#[test]
fn repeated_mailbox_errors_do_not_defer_heartbeat_or_shorten_backoff() {
    let mut s = State::new(true);
    let heartbeat = s.heartbeat_at;
    let retry = heartbeat + Duration::from_secs(60);
    s.heartbeat_error = Some(Error::new("unauthorized", ""));
    s.mailbox_failed(Error::new("rate_limited", ""), retry);
    s.mailbox_failed(Error::timeout(), heartbeat + Duration::from_secs(11));
    assert_eq!(s.poll_at, retry);
    assert_eq!(s.heartbeat_at, heartbeat);
    assert_eq!(s.heartbeat_error.as_ref().unwrap().code, "unauthorized");
}

#[test]
fn registered_device_reports_only_live_lease_and_listening_window() {
    let mut s = State::new(true);
    let device = json!({"device_id":"local", "online":false, "lease_expires_at":100});
    assert_eq!(s.live_device(device.clone(), true, 101).0["online"], false);
    s.lease = json!({"lease_expires_at":190});
    s.listening_until = 150;
    let (listening, until) = s.live_device(device.clone(), true, 120);
    assert_eq!(listening["device_id"], "local");
    assert_eq!(listening["lease_expires_at"], 190);
    assert_eq!(listening["online"], true);
    assert_eq!(listening["accepting_sessions"], true);
    assert_eq!(until, 150);
    let (idle, until) = s.live_device(device.clone(), true, 150);
    assert_eq!(idle["online"], true);
    assert_eq!(idle["accepting_sessions"], false);
    assert_eq!(until, 0);
    s.listening_until = 220;
    for (registered, at) in [(true, 190), (false, 120)] {
        let (expired, until) = s.live_device(device.clone(), registered, at);
        assert_eq!(expired["online"], false);
        assert_eq!(expired["accepting_sessions"], false);
        assert_eq!(until, 0);
    }
}

#[test]
fn slow_device_read_does_not_lock_listing_or_signaling() {
    let queries = DeviceQueries::default();
    let _detail = queries
        .gate("GET", "/v0/devices/a")
        .unwrap()
        .lock()
        .unwrap();
    let list = queries.gate("GET", "/v0/devices?limit=50").unwrap();
    let _listing = list.try_lock().unwrap();
    assert!(queries
        .gate("GET", "/v0/devices")
        .unwrap()
        .try_lock()
        .is_err());
    assert!(queries
        .gate("GET", "/v0/devices/b")
        .unwrap()
        .try_lock()
        .is_err());
    assert!(queries.gate("GET", "/v0/mailbox").is_none());
    assert!(queries.gate("GET", "/v0/devices/a/lease").is_none());
    assert!(queries.gate("PUT", "/v0/devices/a/lease").is_none());
    assert!(queries.gate("POST", "/v0/devices/a/assist_code").is_none());
}

#[test]
fn next_lease_delay_reopens_right_after_listening_window_expiry() {
    use super::super::polling::next_lease_delay;

    assert_eq!(next_lease_delay(30, 100, 100, false), 30);
    assert_eq!(next_lease_delay(30, 100, 105, false), 30);
    assert_eq!(next_lease_delay(30, 100, 100, true), 1);
    assert_eq!(next_lease_delay(30, 105, 100, true), 1);
    assert_eq!(next_lease_delay(30, 119, 120, true), 2);
    assert_eq!(next_lease_delay(30, 90, 120, true), 30);
    assert_eq!(next_lease_delay(30, 30, 120, true), 30);
}
