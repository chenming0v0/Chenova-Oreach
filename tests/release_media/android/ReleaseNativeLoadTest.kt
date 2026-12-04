// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.release

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sun.jna.NativeLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseNativeLoadTest {
    @Test
    fun productionLibrariesResolveOnActualApiAndPageSize() {
        listOf("c++_shared", "oreach_android_host", "oreach_media_client", "oreach_android_media",
            "oreach_engine", "oreach_app_registry", "oreach_tsnet").forEach { System.loadLibrary(it) }
        NativeLibrary.getInstance("oreach_engine").let { engine ->
            listOf("register_surface", "unregister_surface", "acquire_surface", "register_capture",
                "unregister_capture", "acquire_capture", "release_platform_pin").forEach {
                assertNotNull(engine.getFunction("oreach_media_${it}_v1"))
            }
        }
        NativeLibrary.getInstance("oreach_tsnet").let { tunnel ->
            assertEquals(1, tunnel.getFunction("oreach_tsnet_abi_version").invokeInt(emptyArray<Any>()))
            listOf("call", "free", "close", "read", "write", "shutdown_write").forEach {
                assertNotNull(tunnel.getFunction("oreach_tsnet_$it"))
            }
        }
    }
}
