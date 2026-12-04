// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.desktop.settings

import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Shell32
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import com.sun.jna.ptr.IntByReference
import io.github.chenming0v0.oreach.desktop.DpapiSecretStore
import io.github.chenming0v0.oreach.ui.desktop.DesktopSystemSetting
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** 仅由主代理在真实云端 Windows job 显式启用；注册表 fixture 永不使用系统 Run 路径。 */
class WindowsSystemSettingsNativeCloudTest {
    @get:Rule val temporary = TemporaryFolder()

    @Before fun requireCloudOptIn() {
        assumeTrue("需要显式启用云端平台回归", System.getenv("OREACH_WINDOWS_SETTINGS_NATIVE_TEST") == "1")
        assertEquals("true", System.getenv("GITHUB_ACTIONS"), "平台回归必须在 GitHub Actions 云端执行")
        assertEquals("Windows", System.getenv("RUNNER_OS"))
        assertEquals("github-hosted", System.getenv("RUNNER_ENVIRONMENT"), "禁止使用本机或自托管 runner")
        assertTrue(System.getProperty("os.name").startsWith("Windows"))
    }

    private fun registryFixture(block: (RegistryStartupEntry, String, String) -> Unit) {
        val root = "Software\\ChenovaOreachSettingsTest-${UUID.randomUUID()}"
        val runKey = "$root\\Run"
        val approvalKey = "$root\\Approved"
        try {
            Advapi32Util.registryCreateKey(HKEY_CURRENT_USER, runKey)
            Advapi32Util.registryCreateKey(HKEY_CURRENT_USER, approvalKey)
            block(RegistryStartupEntry(runKey, approvalKey), runKey, approvalKey)
        } finally {
            try {
                if (Advapi32Util.registryKeyExists(HKEY_CURRENT_USER, runKey)) Advapi32Util.registryDeleteKey(HKEY_CURRENT_USER, runKey)
            } finally {
                try {
                    if (Advapi32Util.registryKeyExists(HKEY_CURRENT_USER, approvalKey)) Advapi32Util.registryDeleteKey(HKEY_CURRENT_USER, approvalKey)
                } finally {
                    if (Advapi32Util.registryKeyExists(HKEY_CURRENT_USER, root)) Advapi32Util.registryDeleteKey(HKEY_CURRENT_USER, root)
                }
            }
        }
        assertFalse(Advapi32Util.registryKeyExists(HKEY_CURRENT_USER, root))
    }

    @Test fun hkcuFixtureVerifiesReadWriteConflictApprovalAndNeighbourPreservation() = registryFixture { store, key, approval ->
        val command = quoteWindowsArgument("C:\\用户 空间\\辰夕易达\\ChenovaOreachControl2.exe")
        val neighbour = "OtherApplication"
        Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, key, neighbour, "keep-other-value")
        val owner = WindowsAutoStart(command, store)
        assertEquals(false, owner.read().enabled)
        assertEquals(true, owner.set(true).enabled)
        assertEquals(command, Advapi32Util.registryGetStringValue(HKEY_CURRENT_USER, key, STARTUP_VALUE_NAME))
        assertEquals(true, WindowsAutoStart(command, store).read().enabled)
        store.write("$command --keep-user-arguments")
        assertNotNull(owner.set(false).unavailableReason)
        assertEquals("$command --keep-user-arguments", store.read())
        store.write(command)
        Advapi32Util.registrySetBinaryValue(HKEY_CURRENT_USER, approval, STARTUP_VALUE_NAME, byteArrayOf(3, 0, 0, 0) + ByteArray(8))
        assertEquals(false, owner.read().enabled)
        assertNotNull(owner.set(true).unavailableReason)
        Advapi32Util.registryDeleteValue(HKEY_CURRENT_USER, approval, STARTUP_VALUE_NAME)
        assertEquals(true, owner.read().enabled)
        assertEquals(false, owner.set(false).enabled)
        assertNull(store.read())
        assertEquals("keep-other-value", Advapi32Util.registryGetStringValue(HKEY_CURRENT_USER, key, neighbour))
    }

    @Test fun packagedLauncherAndWindowsArgumentParserPreserveChineseSpacesAndDataDirectory() {
        val root = temporary.newFolder("中文 安装路径").toPath()
        val launcher = Files.write(root.resolve("$STARTUP_VALUE_NAME.exe"), byteArrayOf(0))
        val app = Files.createDirectories(root.resolve("app"))
        Files.writeString(app.resolve("$STARTUP_VALUE_NAME.cfg"), "[Application]\napp.mainclass=io.github.chenming0v0.oreach.desktop.MainKt\n")
        val data = root.resolve("用户 数据")
        val command = assertNotNull(packagedStartupCommand(launcher.toString(), data))
        assertEquals(listOf(launcher.toRealPath().toString(), "--data-dir", data.toAbsolutePath().toString()), parseWindows(command))
        val unusual = listOf("C:\\程序 空间\\app.exe", "--data-dir", "C:\\用户 数据\\", "a\"b")
        assertEquals(unusual, parseWindows(unusual.joinToString(" ") { quoteWindowsArgument(it) }))
        val java = Files.write(root.resolve("java.exe"), byteArrayOf(0))
        assertNull(packagedStartupCommand(java.toString(), null))
        assertNull(packagedStartupCommand(launcher.toString(), root.resolve("很长".repeat(160))))
        Files.delete(app.resolve("$STARTUP_VALUE_NAME.cfg"))
        assertNull(packagedStartupCommand(launcher.toString(), null))
    }

    private fun parseWindows(command: String): List<String> {
        val count = IntByReference()
        val pointer = assertNotNull(Shell32.INSTANCE.CommandLineToArgvW(WString(command), count))
        return try { pointer.getWideStringArray(0, count.value).toList() }
        finally { assertNull(Kernel32.INSTANCE.LocalFree(pointer)) }
    }

    @Test fun realPowerRequestAcquiresAndReleasesAcrossThreadsAndExceptionCleanup() {
        val lease = PowerRequestLease(WindowsPowerRequestApi("Oreach 314 cloud fixture ${UUID.randomUUID()}"))
        val worker = Executors.newSingleThreadExecutor()
        try {
            worker.submit { lease.setRequired(true) }.get(15, TimeUnit.SECONDS)
            assertTrue(lease.active)
            assertTrue(lease.hasHandle)
            lease.close()
            assertFalse(lease.active)
            assertFalse(lease.hasHandle)
            assertFailsWith<IllegalStateException> {
                lease.use { it.setRequired(true); error("模拟窗口异常") }
            }
            assertFalse(lease.hasHandle)
        } finally {
            try { lease.close() } finally { worker.shutdownNow() }
        }
    }

    @Test fun dpapiChoiceSurvivesOwnerRestartAndReacquiresRealRequest() = runTest {
        val secrets = DpapiSecretStore(temporary.newFolder("isolated-secrets").toPath())
        val setting = DesktopSystemSetting.PreventSleep
        fun newOwner() = WindowsSystemSettings(WindowsAutoStart(null, FakeStartupEntry()),
            PowerRequestLease(WindowsPowerRequestApi("Oreach 314 persisted choice ${UUID.randomUUID()}")), secrets,
            StandardTestDispatcher(testScheduler))
        val first = newOwner()
        try {
            assertEquals(false, first.read(setting).enabled)
            val enabled = first.set(setting, true)
            assertNull(enabled.error)
            assertEquals(true, enabled.enabled)
        } finally { first.close() }
        val second = newOwner()
        try {
            val restored = second.read(setting)
            assertNull(restored.error)
            assertEquals(true, restored.enabled)
            val disabled = second.set(setting, false)
            assertNull(disabled.error)
            assertEquals(false, disabled.enabled)
            assertEquals("false", secrets.read(PREVENT_SLEEP_KEY))
        } finally { second.close() }
    }
}
