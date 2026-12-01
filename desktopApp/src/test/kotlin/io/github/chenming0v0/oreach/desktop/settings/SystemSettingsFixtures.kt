// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.settings

import io.github.chenming0v0.oreach.SecretStore

internal class FakeStartupEntry : StartupEntryStore {
    var value: Any? = null
    var approved: ByteArray? = null
    var writes = 0
    var deletes = 0
    var writeFailure = false
    var ignoreWrite = false
    override fun read() = value
    override fun write(command: String) {
        check(!writeFailure) { "注册表拒绝写入" }
        writes++
        if (!ignoreWrite) value = command
    }
    override fun delete() { deletes++; value = null }
    override fun approval() = approved
}

internal class SettingsSecrets(initial: String? = null) : SecretStore {
    var value = initial
    var failRead = false
    var failWrite = false
    override fun read(key: String): String? { check(!failRead) { "偏好读取失败" }; return value }
    override fun write(key: String, value: String) { check(!failWrite) { "偏好写入失败" }; this.value = value }
    override fun delete(key: String) { value = null }
}

internal class FakePowerApi : PowerRequestApi {
    val handles = mutableSetOf<Long>()
    val required = mutableSetOf<Long>()
    val calls = mutableListOf<String>()
    var failCreate = false
    var failSet = false
    var failClear = false
    var failClose = false
    private var next = 1L
    override fun create(): Long {
        calls += "create"
        check(!failCreate) { "create 失败" }
        return next++.also { handles += it }
    }
    override fun setSystemRequired(handle: Long) {
        calls += "set"
        check(handle in handles)
        check(!failSet) { "set 失败" }
        check(required.add(handle)) { "重复申请" }
    }
    override fun clearSystemRequired(handle: Long) {
        calls += "clear"
        check(!failClear) { "clear 失败" }
        check(required.remove(handle)) { "未持有请求" }
    }
    override fun close(handle: Long) {
        calls += "close"
        check(!failClose) { "close 失败" }
        check(handles.remove(handle)) { "重复关闭" }
        required.remove(handle)
    }
}
