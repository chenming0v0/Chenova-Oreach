// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.chenova.oreach.engine.NoopEngineBridge

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MoFoApp(engine = NoopEngineBridge())
        }
    }
}
