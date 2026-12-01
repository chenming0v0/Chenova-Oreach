// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.settings

import kotlin.test.*

class WindowsAutoStartTest {
    private val command = "\"C:\\Users\\测试用户\\辰夕 易达\\ChenovaOreachControl2.exe\" --data-dir \"C:\\用户数据\""

    @Test fun readsActualValueAcrossNewOwnersAndDeletesOnlyItsOwnEntry() {
        val store = FakeStartupEntry()
        val first = WindowsAutoStart(command, store)
        assertEquals(false, first.read().enabled)
        assertEquals(true, first.set(true).enabled)
        assertEquals(command, store.value)
        val reopened = WindowsAutoStart(command, store)
        assertEquals(true, reopened.read().enabled)
        reopened.set(true)
        assertEquals(1, store.writes)
        assertEquals(false, reopened.set(false).enabled)
        assertNull(store.value)
        assertEquals(1, store.deletes)
        store.value = command
        assertEquals(true, reopened.read().enabled)
    }

    @Test fun preservesOtherLauncherUserArgumentsAndUnexpectedValueTypes() {
        listOf<Any>("\"C:\\Other\\app.exe\"", "$command --custom-user-option", 123,
            "\"%LOCALAPPDATA%\\ChenovaOreachControl2.exe\"").forEach { existing ->
            val store = FakeStartupEntry().apply { value = existing }
            val owner = WindowsAutoStart(command, store)
            assertNotNull(owner.read().unavailableReason)
            assertNotNull(owner.set(true).unavailableReason)
            assertNotNull(owner.set(false).unavailableReason)
            assertEquals(existing, store.value)
            assertEquals(0, store.writes)
            assertEquals(0, store.deletes)
        }
    }

    @Test fun missingLauncherNeverTouchesRegistryAndFailedVerificationIsNotSuccess() {
        val store = FakeStartupEntry()
        val unavailable = WindowsAutoStart(null, store)
        assertNotNull(unavailable.read().unavailableReason)
        assertNotNull(unavailable.set(true).unavailableReason)
        assertEquals(0, store.writes)
        store.ignoreWrite = true
        val result = WindowsAutoStart(command, store).set(true)
        assertEquals(false, result.enabled)
        assertNotNull(result.error)
    }

    @Test fun windowsDisabledStartupStaysUnavailableUntilSystemApprovalChanges() {
        val store = FakeStartupEntry().apply { value = command; approved = byteArrayOf(3, 0, 0, 0) }
        val owner = WindowsAutoStart(command, store)
        assertEquals(false, owner.read().enabled)
        assertNotNull(owner.read().unavailableReason)
        assertNotNull(owner.set(true).unavailableReason)
        assertEquals(0, store.writes)
        // 卸载后留下禁用标记时，重新登记但不得把 Windows 禁用状态显示为开启。
        store.value = null
        val registeredButDisabled = owner.set(true)
        assertEquals(command, store.value)
        assertEquals(false, registeredButDisabled.enabled)
        assertNotNull(registeredButDisabled.unavailableReason)
        assertContentEquals(byteArrayOf(3, 0, 0, 0), store.approved)
        store.approved = byteArrayOf(2, 0, 0, 0)
        assertEquals(true, owner.read().enabled)
        assertNull(owner.read().unavailableReason)
    }

    @Test fun commandQuotesSpacesChineseAndTrailingSlashes() {
        assertEquals("\"C:\\辰林 文件\\app.exe\"", quoteWindowsArgument("C:\\辰林 文件\\app.exe"))
        assertEquals("\"C:\\data path\\\\\"", quoteWindowsArgument("C:\\data path\\"))
        assertEquals("\"a\\\"b\"", quoteWindowsArgument("a\"b"))
        assertEquals("\"\"", quoteWindowsArgument(""))
    }
}
