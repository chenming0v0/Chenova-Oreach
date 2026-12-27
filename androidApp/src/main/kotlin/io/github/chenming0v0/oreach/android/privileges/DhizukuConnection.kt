// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import com.rosan.dhizuku.api.DhizukuUserServiceArgs
import com.rosan.dhizuku.api.DhizukuUserServiceError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** ready 表示已读取设备所有者策略，不代表已启用无障碍或获得输入注入权限。 */
data class DeviceOwnerState(
    val phase: String = "uninitialized",
    val detail: String = "设备所有者策略尚未检查",
    val busy: Boolean = false,
    val canAllowAccessibility: Boolean = false,
    val ownerPackage: String? = null,
    val serverVersion: Int? = null,
    val accessibilityAllowed: Boolean? = null,
)

object DhizukuConnection {
    private const val OFFICIAL_PACKAGE = "com.rosan.dhizuku"
    private const val BIND_TIMEOUT_MS = 15_000L
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // 串行处理绑定、查询和解绑，避免前一次解绑影响下一次绑定。
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "oreach-device-policy").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val mutable = MutableStateFlow(DeviceOwnerState())
    val state: StateFlow<DeviceOwnerState> = mutable.asStateFlow()
    private lateinit var context: Context
    @Volatile private var active: Binding? = null
    @Volatile private var confirmedAccessibilityPolicy = false
    val accessibilityReady: Boolean get() = confirmedAccessibilityPolicy && active?.remote?.asBinder()?.isBinderAlive == true
    private var revision = 0L
    private var denied = false

    fun initialize(context: Context) = onMain {
        if (!this::context.isInitialized) {
            this.context = context.applicationContext
            refresh()
        }
    }

    fun refresh() = onMain { inspect(requestPermission = false) }

    /** 仅供用户主动点击授权按钮时调用。 */
    fun request() = onMain { inspect(requestPermission = true) }

    /** 仅供用户主动点击允许本应用无障碍的按钮时调用。 */
    fun allowAccessibility() = onMain {
        val binding = active ?: return@onMain
        if (!state.value.busy && state.value.canAllowAccessibility) readPolicy(binding, permit = true)
    }

    private fun inspect(requestPermission: Boolean) {
        if (!::context.isInitialized || state.value.busy) return
        val token = ++revision
        mutable.value = state.value.copy(phase = "checking", detail = "正在检查 Dhizuku 和设备所有者", busy = true,
            canAllowAccessibility = false, accessibilityAllowed = null)
        scope.launch {
            val result = withContext(worker) { runCatching { inspectServer() } }
            if (revision != token) return@launch
            result.fold(onSuccess = { observed ->
                if (observed.phase == "granted") {
                    denied = false
                    mutable.value = observed.copy(busy = true)
                    val binding = active
                    if (binding?.remote?.asBinder()?.isBinderAlive == true && binding.ownerPackage == observed.ownerPackage) {
                        readPolicy(binding, permit = false)
                    } else bind(observed)
                } else {
                    disconnect()
                    mutable.value = observed
                    if (requestPermission && observed.phase in listOf("permission", "denied")) requestGrant()
                }
            }, onFailure = { fail("unavailable", "Dhizuku 状态读取失败：${it.message}") })
        }
    }

    private fun inspectServer(): DeviceOwnerState {
        val installed = try {
            context.packageManager.getApplicationInfo(OFFICIAL_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) { false }
        val manager = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val admin = manager.activeAdmins?.firstOrNull { manager.isDeviceOwnerApp(it.packageName) }
        if (admin == null) return DeviceOwnerState(
            if (installed) "inactive" else "missing",
            if (installed) "Dhizuku 尚未成为当前设备的设备所有者" else "未安装 Dhizuku，当前设备也未配置设备所有者",
        )
        val observed = DeviceOwnerState(ownerPackage = admin.packageName)
        if (!Dhizuku.init(context) || !Dhizuku.isAvailable()) return observed.copy(
            phase = if (installed) "stopped" else "missing",
            detail = "设备所有者为 ${admin.packageName}，${if (installed) "Dhizuku 策略服务未启动或不可达" else "未发现可用的 Dhizuku 服务"}",
        )
        check(Dhizuku.getOwnerPackageName() == admin.packageName) { "Dhizuku 与当前设备所有者不一致" }
        val version = Dhizuku.getVersionCodeOr(0)
        check(version > 0) { "无法读取 Dhizuku 服务协议版本，请启动或更新 Dhizuku 后重试" }
        return if (Dhizuku.isPermissionGranted()) observed.copy(
            phase = "granted", detail = "Dhizuku 已授权，正在读取设备策略", serverVersion = version,
        ) else observed.copy(
            phase = if (denied) "denied" else "permission", serverVersion = version,
            detail = if (denied) "Dhizuku 尚未授权，可点击按钮重新申请" else "需要用户授予 Oreach Dhizuku 权限",
        )
    }

    private fun requestGrant() {
        val token = ++revision
        mutable.value = state.value.copy(phase = "authorizing", detail = "等待 Dhizuku 授权", busy = true)
        try {
            Dhizuku.requestPermission(object : DhizukuRequestPermissionListener() {
                override fun onRequestPermission(grantResult: Int) = onMain {
                    if (revision != token) return@onMain
                    denied = grantResult != PackageManager.PERMISSION_GRANTED
                    mutable.value = state.value.copy(busy = false)
                    if (denied) fail("denied", "Dhizuku 未授权或授权请求已超时，请确认后重试")
                    else refresh()
                }
            })
        } catch (error: Exception) { fail("unavailable", "无法打开 Dhizuku 授权：${error.message}") }
    }

    private fun bind(observed: DeviceOwnerState) {
        disconnect()
        val binding = Binding(checkNotNull(observed.ownerPackage))
        active = binding
        mutable.value = observed.copy(phase = "binding", detail = "正在连接 Dhizuku 设备策略服务", busy = true)
        val args = DhizukuUserServiceArgs(ComponentName(context, DevicePolicyUserService::class.java))
        scope.launch {
            val result = withContext(worker) { runCatching {
                check(Dhizuku.bindUserService(args, binding, BIND_TIMEOUT_MS) { _, reason, cause -> onMain {
                    if (active === binding) fail("unavailable", bindingError(reason, cause))
                } }) { "Dhizuku 拒绝绑定设备策略服务" }
            } }
            if (active === binding) result.exceptionOrNull()?.let { fail("unavailable", "无法绑定设备策略服务：${it.message}") }
        }
        // 旧版服务可能不分发错误监听器，独立计时避免永久停留在连接中。
        main.postDelayed({
            if (active === binding && binding.remote == null) fail("unavailable", "Dhizuku 设备策略服务连接超时，请重试")
        }, BIND_TIMEOUT_MS)
    }

    private class Binding(val ownerPackage: String) : ServiceConnection {
        val owner = Binder()
        var remote: IDevicePolicyService? = null
        var death: IBinder.DeathRecipient? = null

        override fun onServiceConnected(name: ComponentName, service: IBinder) = onMain {
            if (active !== this || remote?.asBinder() == service) return@onMain
            remote = IDevicePolicyService.Stub.asInterface(service)
            death = IBinder.DeathRecipient { onMain {
                if (active === this) fail("stopped", "Dhizuku 设备策略服务已停止，请重新连接")
            } }
            try {
                service.linkToDeath(checkNotNull(death), 0)
                readPolicy(this, permit = false)
            } catch (error: Exception) { fail("unavailable", "设备策略服务已失效：${error.message}") }
        }

        override fun onServiceDisconnected(name: ComponentName) = onMain {
            if (active === this) fail("stopped", "Dhizuku 设备策略服务已断开，请重新连接")
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName) = onMain {
            if (active === this) fail("unavailable", "Dhizuku 未返回设备策略服务")
        }
    }

    private class PermissionLost : IllegalStateException("Dhizuku 授权已失效，请重新授权")

    private fun readPolicy(binding: Binding, permit: Boolean) {
        val service = binding.remote ?: return
        val token = ++revision
        mutable.value = state.value.copy(phase = if (permit) "allowing" else "querying", busy = true,
            canAllowAccessibility = false, detail = if (permit) "正在将 Oreach 加入无障碍允许列表" else "正在查询设备所有者的无障碍策略")
        scope.launch {
            val result = withContext(worker) { runCatching {
                check(Dhizuku.isAvailable()) { "Dhizuku 未启动或已失去设备所有者身份" }
                if (!Dhizuku.isPermissionGranted()) throw PermissionLost()
                check(Dhizuku.getOwnerPackageName() == binding.ownerPackage) { "设备所有者已变更，请重新连接" }
                check(service.getProtocolVersion() == DevicePolicyUserService.PROTOCOL_VERSION) { "设备策略服务协议不兼容，请重新连接" }
                if (permit) service.permitOreachAccessibility(binding.owner) else service.query(binding.owner)
            } }
            if (active !== binding || revision != token) return@launch
            result.fold(onSuccess = { policy ->
                if (policy.getString(DevicePolicyUserService.APP_PACKAGE) != context.applicationInfo.packageName ||
                    policy.getInt(DevicePolicyUserService.APP_UID, -1) != context.applicationInfo.uid ||
                    policy.getString(DevicePolicyUserService.OWNER_PACKAGE) != binding.ownerPackage) {
                    fail("unavailable", "设备策略服务返回的应用或设备所有者身份不匹配")
                } else publishPolicy(policy)
            }, onFailure = { error ->
                fail(if (error is PermissionLost) "permission" else "unavailable", "设备策略操作失败：${error.message}")
            })
        }
    }

    private fun publishPolicy(policy: Bundle) {
        val allowed = policy.getBoolean(DevicePolicyUserService.ACCESSIBILITY_ALLOWED)
        val restricted = policy.getBoolean(DevicePolicyUserService.ACCESSIBILITY_RESTRICTED)
        val detail = when {
            policy.containsKey(DevicePolicyUserService.ERROR) -> policy.getString(DevicePolicyUserService.ERROR).orEmpty()
            policy.getBoolean(DevicePolicyUserService.CHANGED) -> "已保留原有条目并加入 Oreach；请在系统中启用无障碍服务"
            allowed -> "设备所有者策略已允许 Oreach 无障碍；仍需在系统中启用服务"
            else -> "设备所有者的无障碍允许列表尚未包含 Oreach"
        }
        confirmedAccessibilityPolicy = allowed && !policy.containsKey(DevicePolicyUserService.ERROR)
        mutable.value = state.value.copy(phase = "ready", detail = detail, busy = false,
            canAllowAccessibility = restricted && !allowed, accessibilityAllowed = allowed)
    }

    private fun disconnect() {
        confirmedAccessibilityPolicy = false
        revision++
        val binding = active
        active = null
        if (binding == null) return
        binding.death?.let { death -> runCatching { binding.remote?.asBinder()?.unlinkToDeath(death, 0) } }
        binding.remote = null
        binding.death = null
        scope.launch(worker) { runCatching { Dhizuku.unbindUserService(binding, true) } }
    }

    private fun fail(phase: String, detail: String) {
        disconnect()
        mutable.value = state.value.copy(phase = phase, detail = detail, busy = false,
            canAllowAccessibility = false, accessibilityAllowed = null)
    }

    private fun bindingError(reason: Int, cause: Throwable?): String = when (reason) {
        DhizukuUserServiceError.TIMEOUT -> "Dhizuku 设备策略服务连接超时，请重试"
        DhizukuUserServiceError.START_FAILED -> "Dhizuku 无法启动设备策略服务，请检查版本后重试"
        DhizukuUserServiceError.DIED -> "Dhizuku 设备策略服务已停止，请重新连接"
        DhizukuUserServiceError.SERVER_DIED -> "Dhizuku 服务已停止，请启动后重试"
        DhizukuUserServiceError.REJECTED -> "Dhizuku 拒绝设备策略服务请求，请检查授权后重试"
        else -> "Dhizuku 连接失败：${cause?.message ?: reason}"
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post { action() }
    }
}
