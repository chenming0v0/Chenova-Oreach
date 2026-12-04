// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.domain.MediaUiState
import org.junit.Assert.*
import org.junit.Test

/** 在 API24/25 与 API26+ 云端分别运行；无 feature 的设备也必须准确报告不可用。 */
class AndroidPipAvailabilityTest {
    @Test fun realActivityCapabilityRequiresSystemSupportAndCurrentMedia() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val window = AndroidPipWindow(activity)
                val expected = Build.VERSION.SDK_INT >= 26 && activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                assertEquals(expected, window.supported)
                val app = activity.application as OreachApplication
                assertNull(app.mediaPort.pip.action(MediaUiState()))
                if (!expected) assertFalse(window.enter(1920, 1080))
                @Suppress("DEPRECATION")
                val info = activity.packageManager.getActivityInfo(activity.componentName, 0)
                val config = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or
                    ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_SCREEN_LAYOUT
                assertEquals(config, info.configChanges and config)
            }
        }
    }
}
