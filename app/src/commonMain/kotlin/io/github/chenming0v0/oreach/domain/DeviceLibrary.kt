// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class SavedDevice(val id: String, val name: String, val profileId: String? = null, val favorite: Boolean = false,
    val lastConnectedAt: Long? = null, val recentPath: String? = null, val assistId: String? = null,
    val ownerAccount: String? = null, val ownerInstance: String? = null) {
    internal fun sameRecord(other: SavedDevice) = trustKey == other.trustKey &&
        ownerAccount == other.ownerAccount && ownerInstance == other.ownerInstance

    private val legacyRecord get() = ownerAccount == null && ownerInstance == null
    internal fun canUpdate(other: SavedDevice) = sameRecord(other) || (legacyRecord && trustKey == other.trustKey)

    val key: String get() = "${profileId.orEmpty()}:$id"
    // 长度前缀避免手动设备、profile 和含分隔符的 ID 之间发生键碰撞。
    val trustKey: String get() = "${profileId?.let { "profile:${it.length}:$it" } ?: "manual"}:${id.length}:$id"
}
data class DeviceLibraryState(val devices: List<SavedDevice> = emptyList(), val notice: Notice? = null)

/** 仅记录设备身份与收藏，不保存邀请、验证码和账号密码。 */
class DeviceLibrary(private val secrets: SecretStore, private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default) {
    private val mutable = MutableStateFlow(DeviceLibraryState())
    val state = mutable.asStateFlow()
    private val gate = Mutex()

    fun load() = update {
        val raw = withContext(dispatcher) { secrets.read("device-library") } ?: return@update emptyList()
        val items = parseObject(raw)["items"] as? JsonArray ?: throw InputFailure("invalid_response")
        items.map { item ->
            val obj = item as? JsonObject ?: throw InputFailure("invalid_response")
            SavedDevice(obj.requiredText("id"), obj.requiredText("name"), obj.text("profile_id"), obj.flag("favorite"),
                obj.integer("last_connected_at"), obj.text("recent_path"),
                ownerAccount = obj.text("owner_account"), ownerInstance = obj.text("owner_instance"))
        }
    }

    private fun previousRecord(device: SavedDevice): SavedDevice {
        val previous = mutable.value.devices.firstOrNull { it.canUpdate(device) } ?: return device
        return previous.copy(ownerAccount = previous.ownerAccount ?: device.ownerAccount,
            ownerInstance = previous.ownerInstance ?: device.ownerInstance)
    }

    fun saveFavorite(device: SavedDevice) = update {
        val existing = previousRecord(device)
        replace(existing.copy(name = device.name, favorite = true))
    }

    fun toggleFavorite(device: SavedDevice) = update {
        val previous = previousRecord(device)
        replace(previous.copy(favorite = !previous.favorite))
    }

    fun connected(deviceId: String, at: Long) = connected(SavedDevice(deviceId, deviceId), at)

    fun connected(device: SavedDevice, at: Long, path: String? = null) = update {
        val previous = previousRecord(device)
        replace(previous.copy(lastConnectedAt = at, recentPath = path))
    }

    fun rename(profileId: String, deviceId: String, displayName: String) = update {
        mutable.value.devices.map { device ->
            if (device.profileId == profileId && device.id == deviceId) device.copy(name = displayName) else device
        }
    }

    fun removeRecent(device: SavedDevice) = update {
        val existing = mutable.value.devices.firstOrNull { it.canUpdate(device) } ?: return@update mutable.value.devices
        if (existing.favorite) mutable.value.devices.map {
            if (it.sameRecord(existing)) it.copy(lastConnectedAt = null, recentPath = null) else it
        } else mutable.value.devices.filterNot { it.sameRecord(existing) }
    }

    fun clearRecent(include: (SavedDevice) -> Boolean = { true }) = update {
        mutable.value.devices.mapNotNull { device ->
            when {
                !include(device) -> device
                device.favorite -> device.copy(lastConnectedAt = null, recentPath = null)
                else -> null
            }
        }
    }

    private fun replace(device: SavedDevice): List<SavedDevice> = (mutable.value.devices.filterNot { it.canUpdate(device) } + device)
        .sortedByDescending { it.lastConnectedAt ?: 0 }.let { items -> items.filter { it.favorite } + items.filterNot { it.favorite }.take(30) }

    private fun update(block: suspend () -> List<SavedDevice>) = scope.launch {
        gate.withLock {
            try {
                val devices = block()
                withContext(dispatcher) { secrets.write("device-library", buildJsonObject {
                    put("items", JsonArray(devices.map { d -> buildJsonObject {
                        put("id", d.id); put("name", d.name); put("favorite", d.favorite)
                        d.profileId?.let { put("profile_id", it) }
                        d.ownerAccount?.let { put("owner_account", it) }
                        d.ownerInstance?.let { put("owner_instance", it) }
                        d.lastConnectedAt?.let { put("last_connected_at", it) }
                        d.recentPath?.let { put("recent_path", it) }
                    } }))
                }.toString()) }
                mutable.value = DeviceLibraryState(devices)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { mutable.value = mutable.value.copy(notice = noticeFor(error)) }
        }
    }
}
