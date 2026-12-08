// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import io.github.chenming0v0.oreach.android.media.host.input.HostInputKind

internal enum class PrivilegeChoice(val id: String, val title: String) {
    ACCESSIBILITY("accessibility", "普通无障碍"), ROOT("root", "Root"),
    SHIZUKU("shizuku", "Shizuku"), DHIZUKU("dhizuku", "Dhizuku");

    fun input(root: Boolean, shizuku: Boolean, dhizuku: Boolean, accessibility: Boolean): HostInputKind = when (this) {
        ROOT -> if (root) HostInputKind.ROOT else HostInputKind.VIEW_ONLY
        SHIZUKU -> if (shizuku) HostInputKind.SHIZUKU else HostInputKind.VIEW_ONLY
        DHIZUKU -> if (dhizuku && accessibility) HostInputKind.ACCESSIBILITY else HostInputKind.VIEW_ONLY
        ACCESSIBILITY -> if (accessibility) HostInputKind.ACCESSIBILITY else HostInputKind.VIEW_ONLY
    }
    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: ACCESSIBILITY
    }
}
