// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.guide

import io.github.chenming0v0.oreach.SecretStore

/** 两端使用既有设置存储，重启后仍保留各页引导的已读状态。 */
class SecretGuideSeenStore(private val secrets: SecretStore) : GuideSeenStore {
    private val knownKeys = GuideScreen.entries.map { it.key }.toSet()

    override fun read(): Set<String> = secrets.read(STORAGE_KEY)
        ?.split(',')
        ?.filter { it in knownKeys }
        ?.toSet()
        ?: emptySet()

    override fun write(keys: Set<String>) {
        secrets.write(STORAGE_KEY, keys.filter { it in knownKeys }.sorted().joinToString(","))
    }

    private companion object {
        const val STORAGE_KEY = "ui-guide-seen-v1"
    }
}
