// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.DesktopDiagnostics
import io.github.chenming0v0.oreach.desktop.media.app.jsonObject
import io.github.chenming0v0.oreach.desktop.media.app.text
import io.github.chenming0v0.oreach.desktop.media.app.verifyInputAccepted
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import javax.swing.JOptionPane

/** 用户本次选择的实际显示输出；虚拟副屏仍由 engine helper 返回真实 displayId。 */
internal data class HostDisplayChoice(
    val displayId: String,
    val label: String,
    val virtual: Boolean,
    val installedVirtual: Boolean = false,
) {
    override fun toString() = label
}

/** 所有者和状态在Application dispatcher上串行；等待、取消与回收使用独立协程。 */
internal class WindowsMediaPlatformPort(
    private val backend: SharedMediaBackend,
    private val surfaces: SharedSurfaceFactory,
    private val applicationScope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Swing,
    private val configurationError: String? = null,
    private val hostDisplayChooser: suspend (List<HostDisplayChoice>) -> HostDisplayChoice? = { choices ->
        withContext(Dispatchers.Swing) {
            val selected = JOptionPane.showInputDialog(null, "选择要共享的显示器；创建副屏需要先在 Windows 设置中安装驱动。",
                "Windows 屏幕共享", JOptionPane.QUESTION_MESSAGE, null, choices.toTypedArray(), choices.firstOrNull())
            choices.firstOrNull { it == selected }
        }
    },
) : MediaPlatformPort {
    private val mutable = MutableStateFlow(MediaPlatformState(volume = 0))
    override val state = mutable.asStateFlow()
    private val streamConfiguration = StreamConfigurationOwner()
    private val currentStream = WindowsCurrentStreamConfiguration(streamConfiguration, backend, enabled = true)
    override val streamConfigurationPort: StreamConfigurationPort get() = currentStream.port
    private val remoteMutable = MutableStateFlow<RemoteDisplay?>(null)
    internal val remoteDisplay = remoteMutable.asStateFlow()
    internal data class RemoteDisplay(val authorization: MediaAuthorization, val size: UiRemoteSize?, val input: UiRemoteInputCapabilities)
    private var capabilities: JsonObject? = null
    private var loadFailure: String? = null
    private var owner: Owner? = null
    private var attached = true
    private var terminated = false
    private var manual = false
    private var detachedCleanup: Job? = null
    private val releaseGate = Mutex()
    private val controls = Mutex()
    private class Owner(val authorization: MediaAuthorization, val stream: WindowsStreamConfiguration?) {
        var id: ULong? = null
        var target: MediaTarget? = null
        var surface: SharedMediaSurface? = null
        lateinit var starting: Deferred<String>
        val interrupted = CompletableDeferred<Unit>()
        var stopping = false
        var canControl = false
        var pointerEnabled = true
        var surfaceOptions: RemoteSurfaceOptions? = null
        var audioEnabled = false
        var virtualDisplay = false
        var attachmentStarted = false
        var attachment: Job? = null
    }

    suspend fun load() = withContext(dispatcher) {
        try {
            check(configurationError == null) { configurationError.orEmpty() }
            capabilities = jsonObject(backend.request("media.capabilities", "{\"schema_version\":1}"))
            loadFailure = null
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            capabilities = null
            loadFailure = "Windows 媒体组件初始化失败：${DesktopDiagnostics.message(error)}"
        }
        availability()
    }
    private fun availability() {
        fun available(role: String) = attached && !manual && capabilities?.get(role)?.jsonObject?.get("available") == JsonPrimitive(true)
        fun reason(role: String, fallback: String): String = when {
            !attached -> "Windows 媒体入口已关闭，正在回收资源。"
            manual -> "高级手动连接占用媒体入口"
            loadFailure != null -> loadFailure!!
            else -> (capabilities?.get(role) as? JsonObject)?.get("reason")?.let { it as? JsonObject }
                ?.text("detail")?.takeIf { it.isNotBlank() }
                ?.let { DesktopDiagnostics.message(IllegalStateException(it)) } ?: fallback
        }
        mutable.value = mutable.value.copy(clientAvailable = available("client"), hostAvailable = available("host"),
            clientReason = reason("client", "Windows 画面组件尚未就绪。"),
            hostReason = reason("host", "Windows 屏幕共享组件尚未就绪。"))
    }
    suspend fun useManual(enabled: Boolean) = withContext(dispatcher) {
        check(owner == null) { "请先停止并回收正式远控。" }
        manual = enabled; availability()
    }

    override suspend fun start(authorization: MediaAuthorization): String {
        // 在 dispatcher 切换及所有等待前冻结；之后保存仅影响下一次连接。
        val stream = if (authorization.role == MediaRole.Client)
            WindowsStreamConfiguration(streamConfiguration, streamConfiguration.begin(authorization)) else null
        var handedOff = false
        try {
            return withContext(dispatcher) {
                check(attached && !manual && owner == null && state.value.available(authorization.role)) { "busy: 媒体入口不可用或仍有资源等待回收。" }
                val current = Owner(authorization, stream)
                owner = current
                handedOff = true
                // 任务属于 Application；调用者取消不会丢弃迟到的原生编号。
                current.starting = applicationScope.async(dispatcher) {
                    try { startOwned(current) }
                    catch (error: Exception) { current.stream?.failed(error); throw error }
                }
                current.starting.await()
            }
        } catch (error: Exception) {
            // 交接后的失败由实际启动任务记录；调用者取消不能冒充原生启动失败。
            if (!handedOff) { stream?.failed(error); stream?.closed() }
            throw error
        }
    }
    private suspend fun startOwned(current: Owner): String {
        val auth = current.authorization
        checkRunning(current)
        val id = withContext(NonCancellable) {
            backend.takeover(auth).also { current.id = it }
        }
        if (current.stopping) { backend.cancel(id); error("cancelled: 媒体连接已取消。") }
        if (auth.role == MediaRole.Client) {
            val token = backend.token()
            checkRunning(current)
            current.surface = surfaces.create(token,
                send = { payload -> withContext(dispatcher) {
                    val sent = jsonObject(payload)
                    val target = requireNotNull(current.target)
                    check(owner === current && sent["media_id"] == JsonPrimitive(target.mediaId) &&
                        sent["generation"] == JsonPrimitive(target.generation)) { "输入上下文已失效。" }
                    val releasing = sent.getValue("events").jsonArray.all { it.jsonObject.text("kind") == "release_all" }
                    check(releasing || (!current.stopping && current.canControl && mutable.value.inputEnabled)) { "输入已关闭。" }
                    verifyInputAccepted(payload, backend.request("media.input", payload))
                } }, stopNative = { withContext(dispatcher) { stopNative(current) } },
                onClose = { onUiDetached(auth) }, onFailure = { failAndRetire(current, it) })
        }
        val surfaceId = current.surface?.let { surface ->
            coroutineScope {
                val ready = async { surface.ready() }
                try { select { ready.onAwait { it }; current.interrupted.onAwait { error("cancelled: 已取消画面挂载。") } } }
                finally { ready.cancel() }
            }
        }
        withTimeout(70_000) {
            while (true) {
                checkRunning(current)
                val view = backend.authorization(id)
                check(view.authorizationId == id && view.role == if (auth.role == MediaRole.Client) PlatformMediaRole.CLIENT else PlatformMediaRole.HOST)
                when (view.phase) {
                    MediaAuthorizationPhase.READY -> {
                        check(view.sessionId == auth.sessionId && view.peerDeviceId == auth.peerDeviceId && view.generation == auth.generation) { "可信授权响应不匹配。" }
                        break
                    }
                    MediaAuthorizationPhase.CANCELLED, MediaAuthorizationPhase.STOPPING -> error("cancelled: 已取消远程画面。")
                    MediaAuthorizationPhase.FAILED -> error(view.failure ?: "媒体装配失败。")
                    else -> delay(40)
                }
            }
        }
        checkRunning(current)
        val offer = if (auth.role == MediaRole.Client) backend.offer() else null
        checkRunning(current)
        val inputAvailable = offer?.let { inputSupported(it, auth) } ?: false
        if (offer != null) {
            val parsed = jsonObject(offer)
            val display = parsed["display"] as? JsonObject
            val width = display?.get("width")?.jsonPrimitive?.intOrNull
            val height = display?.get("height")?.jsonPrimitive?.intOrNull
            val size = if (width != null && height != null && width in 1..32767 && height in 1..32767) UiRemoteSize(width, height) else null
            val input = parsed.getValue("input").jsonObject
            remoteMutable.value = RemoteDisplay(auth, size, UiRemoteInputCapabilities(
                input["raw_keyboard"] == JsonPrimitive(true), input["mouse_buttons"] == JsonPrimitive(true),
                input["text"] == JsonPrimitive(true), input["scroll"] == JsonPrimitive(true),
                size != null && input["relative_mouse"] == JsonPrimitive(true)))
            size?.let { current.surface?.geometry(it.width, it.height) }
        }
        checkRunning(current)
        val options = if (auth.role == MediaRole.Client) {
            val local = jsonObject(backend.request("media.capabilities", "{\"schema_version\":1}"))
            checkRunning(current)
            val clientAudio = local.getValue("client").jsonObject.getValue("audio").jsonObject
            current.audioEnabled = clientAudio["playback"] == JsonPrimitive(true) &&
                clientAudio.getValue("modes").jsonArray.contains(JsonPrimitive("stereo")) &&
                stereoSupported(requireNotNull(offer), auth)
            requireNotNull(current.stream).options(requireNotNull(offer), auth, local, current.audioEnabled)
        } else {
            val choices = hostDisplayChoices(requireNotNull(capabilities))
            val availableDisplays = choices.filterNot { it.virtual }
            val choice = if (availableDisplays.size == 1) availableDisplays.single()
                else hostDisplayChooser(choices) ?: error("cancelled: 已取消显示器选择。")
            current.virtualDisplay = choice.virtual
            val displayId = if (choice.virtual) {
                withContext(Dispatchers.IO) { backend.startVirtualDisplay(requireNotNull(current.id), 1280u, 720u, 30u) }
            } else choice.displayId
            hostOptions(requireNotNull(capabilities), displayId)
        }
        return withContext(NonCancellable) {
            val accepted = backend.start(id, options, surfaceId)
            val target = acceptedTarget(accepted, auth)
            current.target = target
            if (!current.stopping) current.stream?.submitted(target)
            current.surface?.bind(target, currentStream.port.inputBarrier) { owner === current && current.canControl && !current.stopping }
            val hostAudio = if (auth.role == MediaRole.Host) jsonObject(options).text("audio") == "stereo" else false
            mutable.value = mutable.value.copy(inputAvailable = inputAvailable, fullscreenAvailable = current.surface != null,
                volumeAvailable = current.audioEnabled, volume = 0,
                permissionHint = if (auth.role == MediaRole.Host) {
                    "正在共享${if (current.virtualDisplay) "本次明确选择的虚拟副屏" else "本次选择的显示器"}；${if (hostAudio) "提供立体声。" else "声音关闭。"}"
                } else if (current.audioEnabled) "画面在独立窗口显示；声音默认静音，可使用音量控制。" else "画面在独立窗口显示；此设备当前没有可用的立体声播放。")
            if (current.stopping) backend.cancel(id)
            accepted
        }
    }
    private fun checkRunning(current: Owner) {
        check(owner === current && !current.stopping && attached) { "cancelled: 媒体连接已取消。" }
    }
    private fun matching(authorization: MediaAuthorization): Owner? = owner?.also {
        check(it.authorization == authorization) { "stale_handle: 本次媒体授权已变化。" }
    }
    override suspend fun interrupt(authorization: MediaAuthorization) = withContext(dispatcher) {
        val current = matching(authorization) ?: return@withContext
        current.stream?.retireCurrent()
        current.attachment?.cancel()
        current.stopping = true; current.canControl = false; current.interrupted.complete(Unit)
        mutable.value = mutable.value.copy(inputEnabled = false, pairingPin = null, pairingSessionId = null, pairingAttemptId = null)
        // 两条取消独立运行；输入失败不阻止原生唤醒配对/offer/start。
        supervisorScope {
            val native = async { current.id?.let { backend.cancel(it) } }
            val input = async { controls.withLock { current.surface?.input(false) } }
            val inputResult = runCatching { input.await() }
            native.await()
            // 已撤销媒体可能拒收ReleaseAll；真实backend.stop仍负责释放跟踪输入。
            if (inputResult.isFailure) mutable.value = mutable.value.copy(permissionHint = "输入释放将随媒体停止完成。")
        }
    }
    override suspend fun release(authorization: MediaAuthorization) = withContext(dispatcher) {
        releaseGate.withLock {
            val current = matching(authorization) ?: return@withLock
            interrupt(authorization)
            withTimeout(20_000) { current.starting.join() }
            controls.withLock {
                if (current.surface != null) current.surface!!.close() else stopNative(current)
                current.stream?.closed()
                if (owner === current) owner = null
                remoteMutable.value = null
                mutable.value = MediaPlatformState(volume = 0)
                availability()
            }
        }
    }
    private suspend fun stopNative(current: Owner) {
        current.stream?.retireCurrent()
        current.attachment?.cancel()
        current.target?.let { target ->
            backend.request("media.stop", target.payload())
            withTimeout(20_000) {
                while (true) {
                    val snapshot = checkedSnapshot(backend.request("media.snapshot", target.payload()), current.authorization, target)
                    if (snapshot.text("phase") == "closed") break
                    val operation = snapshot["operation"]?.jsonObject
                    check(operation?.text("kind") != "stop" || operation.text("state") != "failed") { "busy: 媒体回收失败，请重试停止。" }
                    delay(50)
                }
            }
        }
        current.id?.let { backend.release(it) }
    }
    private fun failAndRetire(current: Owner, error: Throwable) {
        if (owner === current && !current.stopping) {
            current.stream?.failed("画面呈现：${error.message ?: "呈现失败"}")
            onUiDetached(current.authorization)
        }
    }
    /** 供共享挂载点传入同manager的状态；普通连接或等待首帧都不能打开输入。 */
    suspend fun present(value: MediaUiState, options: RemoteSurfaceOptions? = null) = withContext(dispatcher + NonCancellable) {
        val current = owner ?: return@withContext
        if (current.authorization != value.authorization || current.target != value.target) return@withContext
        controls.withLock {
            if (owner !== current) return@withLock
            if (!current.stopping) {
                val notice = value.notice
                if (notice != null) current.stream?.failed("媒体运行：${notice.message}")
                else if (value.canPresent) {
                    current.stream?.streaming(requireNotNull(value.target))
                    val stream = current.stream
                    if (stream != null && !current.attachmentStarted) {
                        current.attachmentStarted = true
                        current.attachment = applicationScope.launch(dispatcher) {
                            currentStream.attach(stream, requireNotNull(value.target))
                        }
                    }
                }
            }
            val canControl = value.canControl && !current.stopping
            val pointerEnabled = options?.independentPointerEnabled ?: true
            if (options != null) current.surfaceOptions = options
            val enabled = canControl && pointerEnabled && mutable.value.inputEnabled && value.platform.inputEnabled && remoteMutable.value?.size != null
            try {
                // 先排空已接收的事件及释放，再关闭发送校验，避免正常禁输入触发回收。
                if (!enabled) current.surface?.input(false, current.surfaceOptions)
                current.canControl = canControl
                current.pointerEnabled = pointerEnabled
                if (enabled) current.surface?.input(true, current.surfaceOptions)
            } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { failAndRetire(current, error) }
        }
    }
    suspend fun showSurface() = withContext(dispatcher) { owner?.surface?.show() }
    override suspend fun setVolume(target: MediaTarget, percent: Int) = withContext(dispatcher) {
        require(percent in 0..100) { "音量必须在 0 到 100 之间。" }
        controls.withLock {
            val current = controllable(target)
            check(current.authorization.role == MediaRole.Client && current.audioEnabled && state.value.volumeAvailable) {
                "unsupported: 当前媒体没有可用的立体声播放。"
            }
            backend.setVolume(requireNotNull(current.id), target, percent)
            check(owner === current && !current.stopping) { "cancelled: 媒体正在停止。" }
            mutable.value = mutable.value.copy(volume = percent)
        }
    }
    override suspend fun setInputEnabled(target: MediaTarget, enabled: Boolean) = withContext(dispatcher) {
        controls.withLock {
            val current = controllable(target)
            check(state.value.inputAvailable) { "unsupported: 对端未开放键鼠控制。" }
            requireNotNull(current.surface).input(enabled && current.pointerEnabled && remoteMutable.value?.size != null,
                current.surfaceOptions)
            check(owner === current && !current.stopping) { "cancelled: 媒体正在停止。" }
            mutable.value = mutable.value.copy(inputEnabled = enabled)
        }
    }
    override suspend fun setFullscreen(target: MediaTarget, enabled: Boolean) = withContext(dispatcher) {
        controls.withLock {
            requireNotNull(controllable(target).surface).fullscreen(enabled)
            mutable.value = mutable.value.copy(fullscreen = enabled)
        }
    }
    private fun hostDisplayChoices(capabilities: JsonObject): List<HostDisplayChoice> {
        val host = capabilities.getValue("host").jsonObject
        val displays = host.getValue("displays").jsonArray.map { value ->
            val display = value.jsonObject
            val id = requireNotNull(display.text("display_id"))
            val virtual = display["virtual_display"] == JsonPrimitive(true)
            val name = display.text("name")?.let { "$it · $id" } ?: id
            HostDisplayChoice(id, if (virtual) "已安装虚拟显示器 · $name" else name,
                virtual = false, installedVirtual = virtual)
        }.sortedBy { it.installedVirtual }
        return displays + HostDisplayChoice("virtual", "创建受控虚拟副屏 · 1280×720 @30 Hz", virtual = true)
    }
    private fun controllable(target: MediaTarget): Owner = requireNotNull(owner).also {
        check(it.target == target && it.canControl && !it.stopping) { "stale_handle: 当前画面尚不可操作。" }
    }
    override fun onUiDetached(authorization: MediaAuthorization?) {
        if (terminated) return
        applicationScope.launch(dispatcher) {
            if (authorization != null && owner != null && owner?.authorization != authorization) return@launch
            attached = false; availability()
            if (detachedCleanup?.isActive == true) return@launch
            detachedCleanup = applicationScope.launch(dispatcher) cleanup@{
                while (!terminated) {
                    try { retire(); attached = true; availability(); return@cleanup }
                    catch (_: Exception) { mutable.value = mutable.value.copy(permissionHint = "正在重试回收远控资源，请稍候。") }
                    delay(1_000)
                }
            }
        }
    }
    private suspend fun retire() {
        val auth = owner?.authorization
        supervisorScope {
            val interrupt = async { auth?.let { interrupt(it) } }
            val disconnect = async { check(jsonObject(backend.request("disconnect", "{}")).text("status") == "idle") }
            val first = runCatching { interrupt.await() }
            val second = runCatching { disconnect.await() }
            first.getOrThrow(); second.getOrThrow()
        }
        auth?.let { release(it) }
    }
    suspend fun shutdown() = withContext(dispatcher) {
        if (terminated) return@withContext
        attached = false; availability()
        retire()
        terminated = true
        detachedCleanup?.cancelAndJoin()
    }
}
