// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.sun.jna.platform.win32.Advapi32Util
import io.github.chenming0v0.oreach.domain.IdentitySource
import io.github.chenming0v0.oreach.domain.ServerProfile
import io.github.chenming0v0.oreach.domain.normalizeOrigin
import io.github.chenming0v0.oreach.ffi.Engine
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import kotlinx.serialization.json.*

internal data class DesktopPlatformSetup(val notices: List<String>, val officialServer: ServerProfile?, val tailscaleConfigured: Boolean)
internal object DesktopPlatformConfiguration {
    fun installRoot(library: Path): Path {
        val configured = System.getProperty("oreach.install.root")
        val root = if (configured != null) Path.of(configured) else {
            val resources = requireNotNull(System.getProperty("compose.application.resources.dir")) {
                "开发媒体入口需要设置 oreach.install.root。"
            }
            requireNotNull(Path.of(resources).parent)
        }
        require(root.isAbsolute) { "安装根必须是绝对路径。" }
        return root.toRealPath().also { require(library.toRealPath().startsWith(it)) { "引擎不在当前安装目录。" } }
    }
    fun configure(native: Engine, library: Path, paths: DesktopPaths): DesktopPlatformSetup {
        val notices = mutableListOf<String>()
        var official: ServerProfile? = null
        var tailscaleConfigured = false
        runCatching {
            val root = installRoot(library)
            val config = root.resolve("resources/oreach-platform.json")
            check(Files.isRegularFile(config)) { "安装包缺少服务配置，官方服务和内置 Tailscale 尚未启用。" }
            require(Files.size(config) <= 16_384)
            val value = Json.parseToJsonElement(Files.readString(config)).jsonObject
            require(value.getValue("schema_version").jsonPrimitive.int == 1)
            require(value.keys.all { it in setOf("schema_version", "official_origin", "tailscale") })
            value["official_origin"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content?.let {
                val origin = runCatching { normalizeOrigin(it) }.getOrDefault(it.trim().trimEnd('/'))
                native.configurePlatformOfficial(origin)
                official = ServerProfile("official", "官方服务", origin, source = IdentitySource.Official)
            }
            val tailscale = value["tailscale"]?.takeUnless { it is JsonNull }?.jsonObject
            if (tailscale != null && tailscale.getValue("enabled").jsonPrimitive.boolean) {
                val dll = library.parent.resolve("oreach_tsnet.dll").toRealPath()
                require(dll.startsWith(root))
                val state = privateDirectory(paths.data.resolve("tailscale"))
                native.configurePlatformTailscale(dll.toString(), state.toString(), defaultTailscaleHostname(),
                    tailscale["control_url"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content)
                tailscaleConfigured = true
            }
        }.onFailure { notices += "服务初始化失败：${DesktopDiagnostics.message(it)}" }
        return DesktopPlatformSetup(notices, official, tailscaleConfigured)
    }
    internal fun defaultTailscaleHostname(
        computerName: String? = System.getenv("COMPUTERNAME"),
        fallbackHost: () -> String? = { runCatching { InetAddress.getLocalHost().hostName }.getOrNull() },
    ): String {
        val raw = computerName?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackHost()?.substringBefore('.')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "windows"
        val machine = raw.replace(Regex("[^A-Za-z0-9-]+"), "-").trim('-').ifEmpty { "windows" }
        return "oreach-$machine".take(58).trimEnd('-')
    }
    private fun privateDirectory(path: Path): Path {
        Files.createDirectories(path)
        val view = requireNotNull(Files.getFileAttributeView(path, AclFileAttributeView::class.java))
        val lookup = path.fileSystem.userPrincipalLookupService
        val user = lookup.lookupPrincipalByName(System.getProperty("user.name"))
        val system = lookup.lookupPrincipalByName(Advapi32Util.getAccountBySid("S-1-5-18").fqn)
        view.acl = listOf(user, system).map { principal ->
            AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(principal)
                .setPermissions(AclEntryPermission.values().toSet())
                .setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT).build()
        }
        return path.toRealPath()
    }
}
