// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class PreconnectStreamRuntimeTest {
    @Test fun realRuntimeSavesThroughS0BeforeAuthorizationWithoutConnectingOrStopping() = runTest {
        val owner = StreamConfigurationOwner()
        val delegate = MediaTestPort()
        val port = object : MediaPlatformPort by delegate {
            override val streamConfigurationPort: StreamConfigurationPort = owner
        }
        val engine = MediaTestEngine()
        val runtime = UiRuntime(engine, Secrets(), this, mediaPlatform = port, clock = { 1_000_000 })
        try {
            backgroundScope.launch { runtime.media.observe() }
            runCurrent()
            val calls = engine.calls.toList()
            assertFalse(runtime.state.value.media.canPresent)
            assertIs<UiResult.Completed>(runtime.dispatch(UiAction.SaveNextStreamConfiguration(StreamPreference(fps = 120))))
            runCurrent()
            assertEquals(120, runtime.media.streamConfigurations.state.value.nextPreference.fps)
            assertEquals(owner.streamConfiguration.value, runtime.media.state.value.streamConfiguration)
            assertIs<UiResult.Completed>(runtime.dispatch(UiAction.SaveNextStreamConfiguration(StreamPreference(revision = 1))))
            runCurrent()
            assertEquals(StreamPreference(revision = 2), owner.streamConfiguration.value.nextPreference)
            assertNull(runtime.media.state.value.authorization)
            assertEquals(calls, engine.calls)
            assertTrue(delegate.starts.isEmpty())
            assertEquals(0, delegate.interrupts); assertEquals(0, delegate.releases)
        } finally { runtime.dispose() }
    }

    @Test fun realRevisionConflictAndAbsentPlatformReturnUnavailableWithoutMediaFailure() = runTest {
        for (present in listOf(false, true)) {
            val owner = StreamConfigurationOwner()
            val delegate = MediaTestPort()
            val port = object : MediaPlatformPort by delegate {
                override val streamConfigurationPort: StreamConfigurationPort? = owner.takeIf { present }
            }
            val engine = MediaTestEngine()
            val runtime = UiRuntime(engine, Secrets(), this, mediaPlatform = port)
            try {
                runCurrent()
                owner.saveNextStart(StreamPreference(fps = 60))
                val result = runtime.dispatch(UiAction.SaveNextStreamConfiguration(StreamPreference(fps = 120)))
                val reason = assertIs<UiResult.Unavailable>(result).reason
                assertEquals(if (present) "配置已更新，请重新选择" else "当前平台尚未接入流配置", reason)
                assertEquals(60, owner.streamConfiguration.value.nextPreference.fps)
                assertNull(runtime.media.state.value.notice)
                assertTrue(engine.calls.isEmpty()); assertTrue(delegate.starts.isEmpty())
                assertEquals(0, delegate.interrupts); assertEquals(0, delegate.releases)
            } finally { runtime.dispose() }
        }
    }

    private class Secrets : SecretStore {
        private val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
}
