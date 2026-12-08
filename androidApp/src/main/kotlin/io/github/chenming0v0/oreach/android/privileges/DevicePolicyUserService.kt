// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import io.github.chenming0v0.oreach.android.BuildConfig

/** Dhizuku 官方构造参数属于设备所有者；应用身份从本构建的包名解析。 */
class DevicePolicyUserService(ownerContext: Context) : IDevicePolicyService.Stub() {
    private val ownerPackage = ownerContext.applicationInfo.packageName
    private val ownerUid = ownerContext.applicationInfo.uid
    private val appInfo = ownerContext.packageManager.getApplicationInfo(BuildConfig.APPLICATION_ID, 0)
    private val appPackage = appInfo.packageName
    private val appUid = appInfo.uid
    private val systemApp = appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    private val manager = ownerContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val gate = Any()
    private var owner: IBinder? = null
    private var closed = false
    private val ownerDeath = IBinder.DeathRecipient { close() }

    init {
        check(ownerUid == Process.myUid()) { "Dhizuku 未提供设备所有者进程 Context" }
    }

    override fun getProtocolVersion(): Int {
        enforceAppCaller()
        return synchronized(gate) {
            check(!closed) { "设备策略服务已关闭，请重新连接" }
            PROTOCOL_VERSION
        }
    }

    override fun query(owner: IBinder): Bundle = withOwner(owner) {
        snapshot(requireDeviceOwner())
    }

    override fun permitOreachAccessibility(owner: IBinder): Bundle = withOwner(owner) {
        val admin = requireDeviceOwner()
        val permitted = manager.getPermittedAccessibilityServices(admin)
        // null 表示不限制；系统应用也始终允许。只追加本应用，保留全部原有包项。
        if (permitted == null || appPackage in permitted || systemApp) return@withOwner snapshot(admin)
        val updated = permitted.toMutableList().apply { add(appPackage) }
        val accepted = manager.setPermittedAccessibilityServices(admin, updated)
        snapshot(admin).apply {
            putBoolean(CHANGED, accepted && getBoolean(ACCESSIBILITY_ALLOWED))
            if (!accepted || !getBoolean(ACCESSIBILITY_ALLOWED)) {
                putString(ERROR, "系统未确认无障碍允许列表更新，请检查设备管理策略后重试")
            }
        }
    }

    /** 官方生命周期由 DO UID 调用；业务 AIDL 始终只接受 Oreach UID。 */
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.FIRST_CALL_TRANSACTION + 1 || code == IBinder.FIRST_CALL_TRANSACTION + 2) {
            if (Binder.getCallingUid() != ownerUid) throw SecurityException("无权调用 Dhizuku 生命周期事务")
            data.enforceInterface(DESCRIPTOR)
            if (code == IBinder.FIRST_CALL_TRANSACTION + 2) close()
            if (flags and IBinder.FLAG_ONEWAY == 0) reply?.writeNoException()
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun enforceAppCaller() {
        if (Binder.getCallingUid() != appUid) throw SecurityException("调用 UID 与 Oreach 应用不符")
    }

    private fun <T> withOwner(token: IBinder, action: () -> T): T {
        enforceAppCaller()
        return synchronized(gate) {
            check(!closed) { "设备策略服务已关闭，请重新连接" }
            check(token.isBinderAlive) { "Oreach 应用 owner 已失效" }
            if (owner == null) {
                token.linkToDeath(ownerDeath, 0)
                owner = token
            }
            check(owner == token) { "设备策略服务已绑定其他应用 owner" }
            val identity = Binder.clearCallingIdentity()
            try { action() } finally { Binder.restoreCallingIdentity(identity) }
        }
    }

    private fun requireDeviceOwner(): ComponentName {
        check(manager.isDeviceOwnerApp(ownerPackage)) { "当前 Dhizuku 不是设备所有者，无法管理设备级无障碍策略" }
        return checkNotNull(manager.activeAdmins?.firstOrNull { it.packageName == ownerPackage }) {
            "设备所有者管理组件已失效"
        }
    }

    private fun snapshot(admin: ComponentName): Bundle {
        val permitted = manager.getPermittedAccessibilityServices(admin)
        return Bundle().apply {
            putString(OWNER_PACKAGE, ownerPackage)
            putString(OWNER_COMPONENT, admin.flattenToString())
            putInt(OWNER_UID, ownerUid)
            putString(APP_PACKAGE, appPackage)
            putInt(APP_UID, appUid)
            putBoolean(ACCESSIBILITY_RESTRICTED, permitted != null)
            putBoolean(ACCESSIBILITY_ALLOWED, permitted == null || appPackage in permitted || systemApp)
        }
    }

    private fun close(): Unit = synchronized(gate) {
        if (closed) return@synchronized
        closed = true
        owner?.let { runCatching { it.unlinkToDeath(ownerDeath, 0) } }
        owner = null
        // 只释放本服务；进程的终止由 Dhizuku 官方 UserServiceManager 负责。
    }

    companion object {
        const val PROTOCOL_VERSION = 1
        const val OWNER_PACKAGE = "owner_package"
        const val OWNER_COMPONENT = "owner_component"
        const val OWNER_UID = "owner_uid"
        const val APP_PACKAGE = "app_package"
        const val APP_UID = "app_uid"
        const val ACCESSIBILITY_RESTRICTED = "accessibility_restricted"
        const val ACCESSIBILITY_ALLOWED = "accessibility_allowed"
        const val CHANGED = "changed"
        const val ERROR = "error"
    }
}
