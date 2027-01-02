// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.revocation

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.PhoneModal
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import io.github.chenming0v0.oreach.ui.phone.requestDeviceRevocation
import io.github.chenming0v0.oreach.ui.phone.confirmDeviceRevocation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class DeviceRevocationModelsTest {
    private data class Row(val local: Boolean, val via: List<String>, val members: Set<String>)

    // 两份本机登记共享一张卡。两台服务器的同名短编号远端仍须分别保留。
    private fun assertRegistrationsIntact(snapshot: UiSnapshot, rows: List<Row>) {
        fun key(id: String, source: String) = SavedDevice(id, "", source).trustKey
        val expected = setOf(
            Row(true, listOf("server:a", "server:b"), setOf(key("local", "a"), key("local", "b"))),
            Row(false, listOf("server:a"), setOf(revocationKey)),
            Row(false, listOf("server:b"), setOf(key("same", "b"))),
        )
        val registrations = snapshot.projectDevices()
        assertEquals(4, registrations.size)
        assertEquals(expected.flatMap { it.members }.toSet(), registrations.map { it.key }.toSet())
        assertEquals(3, rows.size)
        assertEquals(expected, rows.toSet())
    }

    @Test fun phoneCancelDoesNotDispatchAndFailureCanRetryWithoutHidingDevices() = runTest {
        val actions = RevocationActions()
        val state = PhoneUiState(this, actions).apply { applySnapshot(actions.state.value) }
        state.push(PhoneModal.DeviceInfo(revocationKey))
        state.requestDeviceRevocation(revocationKey)
        val cancelled = assertIs<PhoneModal.RevokeDevice>(state.top())
        state.pop(); state.finishDismiss(cancelled); runCurrent()
        assertTrue(actions.calls.isEmpty())
        state.requestDeviceRevocation(revocationKey)
        val modal = assertIs<PhoneModal.RevokeDevice>(state.top())
        repeat(2) { state.confirmDeviceRevocation(modal) }
        runCurrent()
        assertEquals(1, actions.calls.size)
        assertTrue(assertIs<UiAction.RevokeDevice>(actions.calls.single()).userConfirmed)
        assertNotNull(modal.error); assertFalse(modal.closing); assertFalse(modal.pending)
        assertRegistrationsIntact(state.snapshot, state.devices.map { Row(it.local, it.via, it.memberKeys) })
        actions.reply = { action ->
            val request = assertIs<UiAction.RevokeDevice>(action)
            actions.state.value = actions.state.value.afterRevocation(request.target)
            UiResult.Completed("服务器已确认撤销此设备。")
        }
        state.confirmDeviceRevocation(modal); runCurrent()
        assertEquals(2, actions.calls.size); assertTrue(modal.closing)
        assertFalse(state.devices.any { it.id == revocationKey })
        assertTrue(state.devices.any { it.profileId == "b" && it.did == "same" })
        assertTrue(state.modals.none { it is PhoneModal.DeviceInfo })
        assertEquals("服务器已确认撤销此设备。", state.toastMessage?.text)
    }

    @Test fun desktopCancelDoesNotDispatchAndFailureCanRetryWithoutHidingDevices() = runTest {
        val actions = RevocationActions()
        val model = DesktopModel(this, actions).apply { applySnapshot(actions.state.value) }
        model.openModal(DeviceInfoModal(revocationKey))
        model.removeDevice(revocationKey)
        val cancelled = assertIs<RevokeDeviceModal>(model.modals.last())
        model.dismiss(cancelled); model.finishModal(cancelled); runCurrent()
        assertTrue(actions.calls.isEmpty())
        model.removeDevice(revocationKey)
        val modal = assertIs<RevokeDeviceModal>(model.modals.last())
        repeat(2) { model.confirmDeviceRevocation(modal) }
        runCurrent()
        assertEquals(1, actions.calls.size)
        assertTrue(assertIs<UiAction.RevokeDevice>(actions.calls.single()).userConfirmed)
        assertNotNull(modal.error); assertTrue(modal.visible); assertFalse(modal.busy)
        assertRegistrationsIntact(model.snapshot, model.devices.map { Row(it.local, it.via, it.memberKeys) })
        assertTrue(model.hiddenDevices.isEmpty())
        actions.reply = { action ->
            actions.state.value = actions.state.value.afterRevocation(assertIs<UiAction.RevokeDevice>(action).target)
            UiResult.Completed("服务器已确认撤销此设备。")
        }
        model.confirmDeviceRevocation(modal); runCurrent()
        assertEquals(2, actions.calls.size); assertFalse(modal.visible)
        assertFalse(model.devices.any { it.id == revocationKey })
        assertTrue(model.devices.any { it.profileId == "b" && it.did == "same" })
        assertTrue(model.hiddenDevices.isEmpty())
        assertTrue(model.modals.filterIsInstance<DeviceInfoModal>().none { it.visible })
        assertEquals("服务器已确认撤销此设备。", model.toastMessage)
    }

    @Test fun phoneLateResponseCannotDismissANewConfirmation() = runTest {
        val reply = CompletableDeferred<UiResult>()
        val actions = RevocationActions().apply { this.reply = { reply.await() } }
        val state = PhoneUiState(this, actions).apply { applySnapshot(actions.state.value) }
        state.requestDeviceRevocation(revocationKey)
        val old = assertIs<PhoneModal.RevokeDevice>(state.top())
        state.confirmDeviceRevocation(old); runCurrent()
        state.pop(); state.finishDismiss(old)
        state.requestDeviceRevocation(SavedDevice("same", "", "b").trustKey)
        val next = state.top()!!
        actions.state.value = actions.state.value.afterRevocation(old.target)
        reply.complete(UiResult.Completed("已撤销")); runCurrent()
        assertSame(next, state.top()); assertFalse(next.closing)
        assertNull(next.error); assertEquals(1, actions.calls.size)
    }

    @Test fun desktopLateResponseCannotDismissANewConfirmation() = runTest {
        val reply = CompletableDeferred<UiResult>()
        val actions = RevocationActions().apply { this.reply = { reply.await() } }
        val model = DesktopModel(this, actions).apply { applySnapshot(actions.state.value) }
        model.removeDevice(revocationKey)
        val old = assertIs<RevokeDeviceModal>(model.modals.last())
        model.confirmDeviceRevocation(old); runCurrent()
        model.dismiss(old); model.finishModal(old)
        model.removeDevice(SavedDevice("same", "", "b").trustKey)
        val next = model.modals.last()
        actions.state.value = actions.state.value.afterRevocation(old.target)
        reply.complete(UiResult.Completed("已撤销")); runCurrent()
        assertSame(next, model.modals.last()); assertTrue(next.visible)
        assertNull(next.error); assertEquals(1, actions.calls.size)
    }

    @Test fun sourceChangeBeforeConfirmationAndTailnetCannotDispatch() = runTest {
        val actions = RevocationActions()
        val phone = PhoneUiState(this, actions).apply { applySnapshot(actions.state.value) }
        val desktop = DesktopModel(this, actions).apply { applySnapshot(actions.state.value) }
        val tailnet = SavedDevice("same", "", TAILSCALE_IDENTITY).trustKey
        phone.requestDeviceRevocation(tailnet); desktop.removeDevice(tailnet)
        assertNull(phone.top()); assertTrue(desktop.modals.isEmpty())
        phone.requestDeviceRevocation(revocationKey); desktop.removeDevice(revocationKey)
        val p = assertIs<PhoneModal.RevokeDevice>(phone.top())
        val d = assertIs<RevokeDeviceModal>(desktop.modals.last())
        val changed = actions.state.value.copy(account = actions.state.value.account.copy(identities = emptyList()))
        phone.applySnapshot(changed); desktop.applySnapshot(changed)
        phone.confirmDeviceRevocation(p); desktop.confirmDeviceRevocation(d); runCurrent()
        assertNotNull(p.error); assertNotNull(d.error); assertTrue(actions.calls.isEmpty())
    }

    @Test fun acceptedRequestDoesNotCloseEitherConfirmation() = runTest {
        val actions = RevocationActions().apply { reply = { UiResult.Accepted() } }
        val phone = PhoneUiState(this, actions).apply { applySnapshot(actions.state.value) }
        val desktop = DesktopModel(this, actions).apply { applySnapshot(actions.state.value) }
        phone.requestDeviceRevocation(revocationKey); desktop.removeDevice(revocationKey)
        val p = assertIs<PhoneModal.RevokeDevice>(phone.top())
        val d = assertIs<RevokeDeviceModal>(desktop.modals.last())
        phone.confirmDeviceRevocation(p); desktop.confirmDeviceRevocation(d); runCurrent()
        assertFalse(p.closing); assertTrue(d.visible)
        assertRegistrationsIntact(phone.snapshot, phone.devices.map { Row(it.local, it.via, it.memberKeys) })
        assertRegistrationsIntact(desktop.snapshot, desktop.devices.map { Row(it.local, it.via, it.memberKeys) })
    }
}
