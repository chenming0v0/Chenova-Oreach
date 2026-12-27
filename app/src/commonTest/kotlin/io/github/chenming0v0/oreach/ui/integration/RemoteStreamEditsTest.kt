// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class RemoteStreamEditsTest {
    @Test fun queuedChoiceWaitsForFirstUsableStreamAndRapidEditsApplyOnlyLatest() = runTest {
        val f = CurrentStreamControllerFixture()
        val edits = RemoteStreamEdits()
        val applied = mutableListOf<Long>()
        fun media(revision: Long, ready: Boolean) = MediaUiState(authorization = f.authorization, target = f.target,
            firstFrame = ready, phase = if (ready) MediaPhase.Streaming else MediaPhase.AwaitingPermission,
            streamConfiguration = f.state.copy(nextPreference = f.selected.copy(revision = revision)))
        edits.saved(1)
        edits.applyWhenReady(media(1, false)) { _, _ -> fail("等待权限时不能向当前流发请求") }
        val release = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            edits.applyWhenReady(media(1, true)) { _, value -> applied += value.revision; release.await() }
        }
        edits.saved(2); edits.saved(3)
        edits.applyWhenReady(media(3, true)) { _, _ -> fail("不能重叠发送") }
        release.complete(Unit); first.join()
        edits.applyWhenReady(media(3, true)) { _, value -> applied += value.revision }
        assertEquals(listOf(1L, 3L), applied)
        assertNull(edits.revision)
    }
}
