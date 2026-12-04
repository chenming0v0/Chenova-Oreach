// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import io.github.chenming0v0.oreach.domain.IdentitySource

@Composable
internal fun LoadDevicePages(
    snapshot: UiSnapshot,
    actions: UiActions?,
    scroll: ScrollState,
    active: Boolean = true,
    accepts: (String) -> Boolean = { true },
) {
    val runtime = actions as? UiRuntime ?: return
    val signedIn = snapshot.orderedIdentities().filter { it.source != IdentitySource.Tailscale }.map { it.id }.toSet()
    val initialPages = snapshot.account.servers.mapValues { it.value.loadedAt }
    val attempted = remember(runtime, signedIn, initialPages, active) { mutableSetOf<Pair<String, String>>() }
    val candidates = snapshot.account.servers.mapNotNull { (profileId, server) ->
        server.nextCursor?.takeIf { profileId in signedIn && accepts(snapshot.sourceKey(profileId)) }?.let { profileId to it }
    }
    val pages = rememberUpdatedState(if (!snapshot.account.busy) candidates else emptyList())
    LaunchedEffect(runtime, active, attempted) {
        if (!active) return@LaunchedEffect
        snapshotFlow {
            val laidOut = scroll.maxValue != Int.MAX_VALUE
            val canScrollForward = scroll.canScrollForward
            canScrollForward to if (laidOut && !canScrollForward) pages.value else emptyList()
        }.collect { (aboveBoundary, available) ->
            if (aboveBoundary) attempted.clear()
            for (candidate in available) {
                val (profileId, cursor) = candidate
                val latest = runtime.state.value.account
                if (latest.busy || scroll.canScrollForward) break
                if (latest.servers[profileId]?.nextCursor == cursor && attempted.add(candidate)) {
                    runtime.dispatch(UiAction.MoreDevices(profileId))
                }
            }
        }
    }
}
