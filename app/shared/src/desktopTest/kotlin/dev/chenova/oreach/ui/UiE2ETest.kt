// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.semantics.getOrNull
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.LocalHost
import dev.chenova.oreach.LocalStreaming
import dev.chenova.oreach.engine.AccountSessionInfo
import dev.chenova.oreach.engine.EngineBridge
import dev.chenova.oreach.engine.HostBridge
import dev.chenova.oreach.engine.HostRuntimeState
import dev.chenova.oreach.engine.NoopStreamingBridge
import dev.chenova.oreach.engine.PendingPairing
import dev.chenova.oreach.engine.StreamingBridge
import dev.chenova.oreach.engine.StreamState
import dev.chenova.oreach.engine.VideoFrame
import dev.chenova.oreach.engine.TailscaleStatusInfo
import dev.chenova.oreach.ui.model.DeviceOs
import dev.chenova.oreach.ui.model.FailureReason
import dev.chenova.oreach.ui.model.HostState
import dev.chenova.oreach.ui.model.LoginKind
import dev.chenova.oreach.ui.model.PairedDevice
import dev.chenova.oreach.ui.model.RouteOption
import dev.chenova.oreach.ui.model.ServerProfile
import dev.chenova.oreach.ui.model.SessionState
import dev.chenova.oreach.ui.state.AppUiState
import dev.chenova.oreach.ui.theme.MoFoTheme
import dev.chenova.oreach.ui.page.ConnectionPage
import dev.chenova.oreach.ui.page.DevicesPage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

@OptIn(ExperimentalTestApi::class)
class UiE2ETest {
    private lateinit var tempDir: Path

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("mofo-ui-e2e")
        System.setProperty("mofo.dataDir", tempDir.toString())
    }

    @After
    fun tearDown() {
        System.clearProperty("mofo.dataDir")
        tempDir.toFile().deleteRecursively()
    }

    private fun renderApp(
        engine: FakeEngine = FakeEngine(),
        host: FakeHost = FakeHost(),
        streaming: StreamingBridge = NoopStreamingBridge(),
    ): Pair<AppUiState, FakeEngine> {
        val state = AppUiState(engine)
        return state to engine
    }

    @Composable
    private fun AppUnderTest(
        state: AppUiState,
        engine: FakeEngine,
        host: FakeHost,
        streaming: StreamingBridge,
    ) {
        MoFoTheme {
            CompositionLocalProvider(
                LocalEngine provides engine,
                LocalStreaming provides streaming,
                LocalHost provides host,
            ) {
                AppRoot(state)
            }
        }
    }

    @Test
    fun navigation_switches_between_four_tabs() = runComposeUiTest {
        val (state, engine) = renderApp()
        setContent { AppUnderTest(state, engine, FakeHost(), NoopStreamingBridge()) }

        onNodeWithText("服务器").performClick()
        onNodeWithText("官方服务器").assertExists()

        onNodeWithText("我的").performClick()
        onNodeWithText("登录账号").assertExists()

        onNodeWithText("远程协助").performClick()
        onNodeWithText("远控伙伴设备").assertExists()
    }

    @Test
    fun add_self_hosted_server_updates_list_and_engine() = runComposeUiTest {
        val (state, engine) = renderApp()
        setContent { AppUnderTest(state, engine, FakeHost(), NoopStreamingBridge()) }

        onNodeWithText("服务器").performClick()
        onNodeWithContentDescription("添加服务器").performClick()

        val fields = onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("老辰的家")
        fields[1].performTextReplacement("https://home.chenlin.dev")
        fields[2].performTextReplacement("chenlin")

        onNodeWithText("保存").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("老辰的家").fetchSemanticsNodes().isNotEmpty()
        }

        check(
            state.servers.value.filterIsInstance<ServerProfile.SelfHosted>()
                .any { it.label == "老辰的家" },
        ) {
            "服务器配置未进入 UI 状态"
        }
        check(engine.addedServers.any { it.first == "老辰的家" }) {
            "服务器配置未同步到引擎"
        }
    }

    @Test
    fun login_success_updates_profile_account() = runComposeUiTest {
        val (state, engine) = renderApp()
        setContent { AppUnderTest(state, engine, FakeHost(), NoopStreamingBridge()) }

        onNodeWithText("我的").performClick()
        onNodeWithText("官方账号").performClick()

        val fields = onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("https://backend.example.com")
        fields[1].performTextReplacement("chenlin")
        fields[2].performTextReplacement("secret")
        onNodeWithText("登录").performClick()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("测试账号").fetchSemanticsNodes().isNotEmpty()
        }
        check(engine.loginCalls == 1) { "登录接口未被调用" }
        check(state.primaryAccount()?.displayName == "测试账号") {
            "主账号未按登录结果更新"
        }
    }

    @Test
    fun login_failure_shows_error_without_fake_account() = runComposeUiTest {
        val engine = FakeEngine().apply { loginFails = true }
        val (state, _) = renderApp(engine)
        setContent { AppUnderTest(state, engine, FakeHost(), NoopStreamingBridge()) }

        onNodeWithText("我的").performClick()
        onNodeWithText("官方账号").performClick()
        val fields = onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("https://backend.example.com")
        fields[1].performTextReplacement("chenlin")
        fields[2].performTextReplacement("wrong")
        onNodeWithText("登录").performClick()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("账号或密码错误", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        check(state.primaryAccount() == null) { "失败登录不应产生账号" }
    }

    @Test
    fun route_picker_selects_lan_route() = runComposeUiTest {
        val (state, engine) = renderApp()
        setContent { AppUnderTest(state, engine, FakeHost(), NoopStreamingBridge()) }

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("测试设备").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("切换").performClick()
        onNodeWithText("选择连接线路").assertExists()
        onNode(hasText("局域网直连") and hasClickAction()).performClick()

        waitUntil(timeoutMillis = 5_000) { state.selectedRouteId.value == "lan" }
    }

    @Test
    fun host_switch_calls_host_bridge() = runComposeUiTest {
        val host = FakeHost()
        val (state, engine) = renderApp()
        setContent { AppUnderTest(state, engine, host, NoopStreamingBridge()) }

        onNodeWithText("允许被控制").performClick()
        waitUntil(timeoutMillis = 5_000) { host.lastEnabled == true }
    }

    @Test
    fun client_shows_generated_pin_and_pairs_with_it() = runComposeUiTest {
        val engine = FakeEngine()
        val state = AppUiState(engine)
        val streaming = FakeStreaming()
        setContent {
            MoFoTheme {
                CompositionLocalProvider(
                    LocalEngine provides engine,
                    LocalStreaming provides streaming,
                    LocalHost provides FakeHost(),
                ) {
                    ConnectionPage(fingerprint = "abcdef1234567890", uiState = state, onBack = {})
                }
            }
        }

        onNodeWithText("请在被控端输入配对码").assertExists()
        val shownPin = onNodeWithTag("pairing-pin")
            .fetchSemanticsNode()
            .config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
            ?.firstOrNull()
            ?.text
            .orEmpty()
        check(shownPin.length == 4 && shownPin.all { it.isDigit() }) {
            "配对码应为 4 位数字，实际: $shownPin"
        }

        onNodeWithText("配对并串流").performClick()
        waitUntil(timeoutMillis = 5_000) { streaming.pairedPins.isNotEmpty() }
        check(streaming.pairedPins.last() == shownPin) {
            "配对使用的 PIN 与界面显示不一致: ${streaming.pairedPins.last()} vs $shownPin"
        }
    }

    @Test
    fun host_approves_pending_pairing_with_client_pin() = runComposeUiTest {
        val engine = FakeEngine()
        val state = AppUiState(engine)
        val host = FakeHost().apply {
            setPending(listOf(PendingPairing("pair-1", "老辰的笔记本", "127.0.0.1")))
        }
        setContent {
            MoFoTheme {
                CompositionLocalProvider(
                    LocalEngine provides engine,
                    LocalStreaming provides NoopStreamingBridge(),
                    LocalHost provides host,
                ) {
                    DevicesPage(uiState = state, onConnect = {})
                }
            }
        }

        onNodeWithText("老辰的笔记本 · 127.0.0.1").assertExists()
        onAllNodes(hasSetTextAction())[0].performTextReplacement("1234")
        onNodeWithText("批准").performClick()
        waitUntil(timeoutMillis = 5_000) { host.approved.isNotEmpty() }
        check(host.approved.last() == ("pair-1" to "1234")) {
            "宿主批准参数错误: ${host.approved.last()}"
        }
    }
}

private class FakeEngine : EngineBridge {
    override val isAvailable = true
    override val session = MutableStateFlow<SessionState>(SessionState.Disconnected)
    override val host = MutableStateFlow(
        HostState(enabled = false, deviceName = "测试设备", listeningPort = null, lanBeaconActive = false),
    )

    var loginCalls = 0
    var loginFails = false
    val addedServers = mutableListOf<Triple<String, String, String>>()
    private var account: AccountSessionInfo? = null

    override suspend fun connect(deviceFingerprint: String, serverId: String): SessionState =
        SessionState.Failed(FailureReason.UNKNOWN, "测试未连接")

    override fun disconnect() = Unit

    override suspend fun setHostEnabled(enabled: Boolean) {
        host.value = host.value.copy(enabled = enabled)
    }

    override suspend fun addSelfHostedServer(
        label: String,
        url: String,
        username: String,
        password: String,
    ): String {
        addedServers += Triple(label, url, username)
        return "self-test"
    }

    override suspend fun confirmFingerprint(serverId: String, accepted: Boolean) = Unit

    override suspend fun importIdentity(json: String): Result<Unit> = Result.success(Unit)

    override suspend fun setDeviceName(name: String) = Unit

    override suspend fun availableRoutes(deviceFingerprint: String): List<RouteOption> = emptyList()

    override suspend fun discoveredDevices(): List<PairedDevice> = listOf(
        PairedDevice(
            id = "dev-test",
            name = "测试设备",
            fingerprint = "abcdef1234567890",
            lastSeenEpochMs = null,
            viaTailnet = false,
            lastServerId = "public",
            online = true,
            os = DeviceOs.WINDOWS,
        ),
    )

    override suspend fun loginAccount(
        backendUrl: String,
        username: String,
        password: String,
        kind: LoginKind,
        register: Boolean,
    ): Result<AccountSessionInfo> {
        loginCalls += 1
        if (loginFails) {
            return Result.failure(IllegalStateException("账号或密码错误"))
        }
        val info = AccountSessionInfo(
            id = "account-test",
            name = "测试账号",
            kind = kind,
            backendUrl = backendUrl,
        )
        account = info
        return Result.success(info)
    }

    override fun logoutAccount(): Boolean {
        account = null
        return true
    }

    override fun currentAccount(): AccountSessionInfo? = account

    override suspend fun measureLatency(url: String): Long? = 12L

    override fun tailscaleStatus(): TailscaleStatusInfo =
        TailscaleStatusInfo(configured = false, running = false, tailnetIp = null)

    override fun deviceName(): String = "测试设备"

    override suspend fun configureBackend(backendUrl: String?, certFingerprint: String?): Result<Unit> =
        Result.success(Unit)

    override suspend fun loginTailscale(authKey: String): Result<String> =
        Result.success("100.64.0.1")
}

private class FakeHost : HostBridge {
    override val isAvailable = true
    private val _state = MutableStateFlow(HostRuntimeState())
    override val state = _state
    var lastEnabled: Boolean? = null
    val approved = mutableListOf<Pair<String, String>>()

    fun setPending(pairings: List<PendingPairing>) {
        _state.value = _state.value.copy(pendingPairings = pairings)
    }

    override suspend fun setEnabled(enabled: Boolean): Result<Unit> {
        lastEnabled = enabled
        _state.value = _state.value.copy(
            enabled = enabled,
            status = if (enabled) "运行中" else "未启动",
        )
        return Result.success(Unit)
    }

    override suspend fun pendingPairings(): Result<List<PendingPairing>> =
        Result.success(_state.value.pendingPairings)

    override suspend fun approve(pairingId: String, pin: String): Result<Unit> {
        approved += pairingId to pin
        _state.value = _state.value.copy(
            pendingPairings = _state.value.pendingPairings.filterNot { it.id == pairingId },
        )
        return Result.success(Unit)
    }
}

private class FakeStreaming : StreamingBridge {
    override val isAvailable = true
    private val _frames = MutableStateFlow<VideoFrame?>(null)
    override val frames = _frames
    private val _state = MutableStateFlow<StreamState>(StreamState.Idle)
    override val state = _state
    val pairedPins = mutableListOf<String>()

    override suspend fun pair(host: String, pin: String): Result<Unit> {
        pairedPins += pin
        return Result.success(Unit)
    }

    override suspend fun start(
        host: String,
        appId: String,
        width: Int,
        height: Int,
        fps: Int,
        bitrateKbps: Int,
    ): Result<Unit> {
        _state.value = StreamState.Streaming(host)
        return Result.success(Unit)
    }

    override fun stop() {
        _state.value = StreamState.Idle
    }

    override fun mousePosition(x: Int, y: Int, refWidth: Int, refHeight: Int) = Unit
    override fun mouseButton(button: Int, pressed: Boolean) = Unit
    override fun key(vk: Int, pressed: Boolean) = Unit
    override fun scroll(delta: Int) = Unit
}
