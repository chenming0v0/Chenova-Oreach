// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import io.github.chenming0v0.oreach.domain.IdentitySource
import io.github.chenming0v0.oreach.domain.ServerProfile
import io.github.chenming0v0.oreach.domain.normalizeOrigin
import io.github.chenming0v0.oreach.ffi.Engine
import java.io.File
import java.net.NetworkInterface
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class AndroidPlatformConfiguration(private val context: Context) {
    val officialServer: ServerProfile? = BuildConfig.OFFICIAL_ORIGIN.takeIf { it.isNotBlank() }?.let {
        val origin = runCatching { normalizeOrigin(it) }.getOrDefault(it.trim().trimEnd('/'))
        ServerProfile("official", "官方服务", origin, source = IdentitySource.Official)
    }
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recovery = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val connectivityRestored = recovery.asSharedFlow()
    fun resume() { recovery.tryEmit(Unit) }

    fun configure(engine: Engine) {
        officialServer?.let { engine.configurePlatformOfficial(it.url) }
        val state = File(context.noBackupFilesDir, "tailscale")
        val machine = Build.MODEL.orEmpty().trim().replace(Regex("[^A-Za-z0-9-]+"), "-").trim('-').ifEmpty { "android" }
        engine.configurePlatformTailscale(AndroidNativePaths.tailscale(context),
            state.absolutePath, "oreach-$machine".take(58).trimEnd('-'), null)
        engine.request("tailscale", JSONObject().put("op", "network_update").put("network_state", networkState()).toString())
    }
    /** initialize 的网络快照来自系统；不接受页面提供的库、目录或网络接口信息。 */
    fun payload(operation: String, payload: String): String {
        if (operation != "tailscale") return payload
        val value = JSONObject(payload)
        require(!value.has("library_path") && !value.has("state_dir") && (!value.has("hostname") || value.optString("op") == "rename") && !value.has("control_url") &&
            !value.has("network_state")) { "permission_denied: 隧道平台配置只能来自应用" }
        if (value.optString("op") == "initialize") value.put("network_state", networkState())
        return value.toString()
    }
    fun observe(native: NativeEnginePort) {
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { update(); recovery.tryEmit(Unit) }
            override fun onLost(network: Network) = update()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = update()
            private fun update() {
                scope.launch {
                    runCatching {
                        native.callIfOpen {
                            it.request("tailscale", JSONObject().put("op", "network_update")
                                .put("network_state", networkState()).toString())
                        }
                    }
                }
            }
        })
    }
    fun networkState(): JSONObject {
        val properties = connectivity.getLinkProperties(connectivity.activeNetwork)
        val interfaces = JSONArray()
        NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
            interfaces.put(JSONObject().put("index", iface.index).put("name", iface.name).put("mtu", iface.mtu)
                .put("up", iface.isUp).put("loopback", iface.isLoopback).put("multicast", iface.supportsMulticast())
                .put("point_to_point", iface.isPointToPoint).put("addresses", JSONArray(iface.interfaceAddresses.map {
                    "${it.address.hostAddress?.substringBefore('%')}/${it.networkPrefixLength}"
                })))
        }
        return JSONObject().put("default_interface", properties?.interfaceName.orEmpty())
            .put("default_gateway", properties?.routes?.firstOrNull { it.isDefaultRoute }?.gateway?.hostAddress.orEmpty())
            .put("interfaces", interfaces)
    }
}

object AndroidNativeLibraries {
    @Synchronized fun load() {
        System.loadLibrary("oreach_android_host")
        io.github.chenming0v0.oreach.media.client.NativeBridge.initialize()
        System.loadLibrary("oreach_engine")
        System.loadLibrary("oreach_app_registry")
    }
}
