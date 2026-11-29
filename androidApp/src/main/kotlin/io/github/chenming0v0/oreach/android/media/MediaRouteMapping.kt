// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaAuthorizationSource
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.ffi.AndroidMediaRouteBinding
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole

/** 只映射待匹配材料；Rust根据同Engine真实批准领取owner。 */
internal fun MediaAuthorization.androidBinding() = AndroidMediaRouteBinding(
    profileId, routeId, sessionId, peerDeviceId, peerPublicKey,
    if (role == MediaRole.Host) PlatformMediaRole.HOST else PlatformMediaRole.CLIENT,
    generation, "media_session",
).also {
    when (source) {
        MediaAuthorizationSource.Tailscale -> check(profileId.isEmpty() && peerPublicKey.isEmpty() && tailnet != null)
        MediaAuthorizationSource.ControlPlane -> check(profileId.isNotBlank() && peerPublicKey.isNotBlank() && tailnet == null)
    }
}
