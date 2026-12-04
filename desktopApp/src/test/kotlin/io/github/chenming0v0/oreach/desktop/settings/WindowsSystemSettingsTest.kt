// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.desktop.settings

import io.github.chenming0v0.oreach.desktop.DesktopArguments
import io.github.chenming0v0.oreach.desktop.LaunchMode
import io.github.chenming0v0.oreach.ui.desktop.DesktopSystemSetting
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class WindowsSystemSettingsTest {
    private val sleep = DesktopSystemSetting.PreventSleep
    private val startup = DesktopSystemSetting.AutoStart

    @Test fun startsOffRestoresSavedChoiceAndReleasesOnExitWithoutChangingIntent() = runTest {
        val saved = SettingsSecrets()
        val api = FakePowerApi()
        val owner = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()), PowerRequestLease(api), saved,
            StandardTestDispatcher(testScheduler))
        try {
            assertEquals(false, owner.read(sleep).enabled)
            assertTrue(api.calls.isEmpty())
            assertEquals(true, owner.set(sleep, true).enabled)
            assertEquals("true", saved.value)
            owner.read(sleep)
            assertEquals(1, api.calls.count { it == "set" })
        } finally { owner.close() }
        assertTrue(api.handles.isEmpty())
        assertEquals(listOf("create", "set", "clear", "close"), api.calls)
        assertEquals("true", saved.value)
        assertNotNull(owner.set(sleep, true).unavailableReason)
        owner.close()
        val second = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()), PowerRequestLease(api), saved,
            StandardTestDispatcher(testScheduler))
        try {
            assertEquals(true, second.read(sleep).enabled)
            assertEquals(false, second.set(sleep, false).enabled)
            assertEquals("false", saved.value)
        } finally { second.close() }
        assertTrue(api.handles.isEmpty())
    }

    @Test fun failedAcquireReportsActualOffAndRefreshRetriesSavedIntent() = runTest {
        val saved = SettingsSecrets("true")
        val api = FakePowerApi().apply { failSet = true }
        val owner = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()), PowerRequestLease(api), saved,
            StandardTestDispatcher(testScheduler))
        try {
            val failed = owner.read(sleep)
            assertEquals(false, failed.enabled)
            assertNotNull(failed.error)
            assertTrue(failed.detail!!.contains("已保存开启"))
            assertTrue(api.handles.isEmpty())
            api.failSet = false
            assertEquals(true, owner.read(sleep).enabled)
            assertEquals("true", saved.value)
        } finally { owner.close() }
        assertTrue(api.handles.isEmpty())
    }

    @Test fun persistenceFailureRollsBackRequestAndKeepsSavedChoice() = runTest {
        val saved = SettingsSecrets("false")
        val api = FakePowerApi()
        val owner = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()), PowerRequestLease(api), saved,
            StandardTestDispatcher(testScheduler))
        try {
            owner.read(sleep)
            saved.failWrite = true
            val failedEnable = owner.set(sleep, true)
            assertEquals(false, failedEnable.enabled)
            assertNotNull(failedEnable.error)
            assertTrue(api.handles.isEmpty())
            assertEquals("false", saved.value)
            saved.failWrite = false
            assertEquals(true, owner.set(sleep, true).enabled)
            saved.failWrite = true
            val failedDisable = owner.set(sleep, false)
            assertEquals(true, failedDisable.enabled)
            assertNotNull(failedDisable.error)
            assertEquals("true", saved.value)
        } finally { owner.close() }
        assertTrue(api.handles.isEmpty())
    }

    @Test fun readAndRegistryFailuresRemainLocalAndCanRecover() = runTest {
        val saved = SettingsSecrets("true").apply { failRead = true }
        val api = FakePowerApi()
        val registry = FakeStartupEntry().apply { writeFailure = true }
        val owner = WindowsSystemSettings(WindowsAutoStart("\"C:\\app.exe\"", registry), PowerRequestLease(api), saved,
            StandardTestDispatcher(testScheduler))
        try {
            assertNotNull(owner.read(sleep).error)
            assertTrue(api.handles.isEmpty())
            assertEquals(false, owner.read(startup).enabled)
            assertNotNull(owner.set(startup, true).error)
            saved.failRead = false
            assertEquals(true, owner.read(sleep).enabled)
            registry.writeFailure = false
            assertEquals(true, owner.set(startup, true).enabled)
        } finally { owner.close() }
    }

    @Test fun clearFailureStillClosesHandleAndNeverReportsSuccess() = runTest {
        val api = FakePowerApi()
        val saved = SettingsSecrets("true")
        val owner = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()), PowerRequestLease(api), saved,
            StandardTestDispatcher(testScheduler))
        try {
            owner.read(sleep)
            api.failClear = true
            val result = owner.set(sleep, false)
            assertEquals(false, result.enabled)
            assertNotNull(result.error)
            assertTrue(api.handles.isEmpty())
            assertEquals("true", saved.value)
            api.failClear = false
            assertEquals(false, owner.set(sleep, false).enabled)
            assertEquals("false", saved.value)
        } finally { owner.close() }
    }

    @Test fun closeFailureRetainsOwnershipForFinallyRetry() = runTest {
        val api = FakePowerApi()
        val owner = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()), PowerRequestLease(api), SettingsSecrets("true"),
            StandardTestDispatcher(testScheduler))
        owner.read(sleep)
        api.failClear = true
        api.failClose = true
        try {
            assertFailsWith<IllegalStateException> { owner.close() }
            assertTrue(owner.hasPendingHandle)
            assertEquals(1, api.required.size)
            assertNotNull(owner.read(sleep).unavailableReason)
        } finally {
            api.failClear = false
            api.failClose = false
            owner.close()
        }
        assertFalse(owner.hasPendingHandle)
        assertTrue(api.required.isEmpty())
    }

    @Test fun createFailureAndExceptionCleanupDoNotLeakRequests() {
        val api = FakePowerApi().apply { failCreate = true }
        val lease = PowerRequestLease(api)
        assertFailsWith<IllegalStateException> { lease.setRequired(true) }
        assertFalse(lease.active)
        assertFalse(lease.hasHandle)
        api.failCreate = false
        assertFailsWith<IllegalStateException> {
            lease.use { it.setRequired(true); error("模拟窗口异常") }
        }
        assertTrue(api.handles.isEmpty())
        assertFalse(lease.active)
    }

    @Test fun queuedRequestCannotReacquireAfterOwnerCloses() = runTest {
        val api = FakePowerApi()
        val owner = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()), PowerRequestLease(api), SettingsSecrets("true"),
            StandardTestDispatcher(testScheduler))
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            assertNotNull(owner.read(sleep).unavailableReason)
        }
        owner.close()
        runCurrent()
        pending.join()
        assertTrue(api.calls.isEmpty())
        assertFalse(owner.hasPendingHandle)
    }

    @Test fun diagnosticModesNeverCreateRealPlatformOwner() {
        listOf(LaunchMode.SELF_TEST, LaunchMode.UI_SMOKE_TEST).forEach { mode ->
            assertNull(createWindowsSystemSettings(DesktopArguments(mode, null, null), SettingsSecrets("true")))
        }
    }
}
