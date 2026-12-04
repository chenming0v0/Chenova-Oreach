// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.staticCompositionLocalOf

/** 对齐原型 motion.css；线性采样曲线对应支持 CSS linear() 的浏览器。 */
object OreachMotion {
    val sink = CubicBezierEasing(.2f, .8f, .2f, 1f)
    val rise = CubicBezierEasing(.2f, .9f, .25f, 1f)
    val out = CubicBezierEasing(.22f, 1f, .36f, 1f)
    val inOut = CubicBezierEasing(.65f, 0f, .35f, 1f)
    val cssEaseInOut = CubicBezierEasing(.42f, 0f, .58f, 1f)
    val spring: Easing = sampled(floatArrayOf(0f, .062f, .207f, .388f, .571f, .734f, .866f, .964f, 1.029f, 1.066f, 1.082f, 1.082f, 1.073f, 1.059f, 1.044f, 1.029f, 1.016f, 1.007f, 1f, .996f, .994f, .993f, .993f, .994f, .996f, .997f, 1f))
    val bounce: Easing = sampled(floatArrayOf(0f, .094f, .312f, .568f, .803f, .984f, 1.099f, 1.154f, 1.161f, 1.137f, 1.098f, 1.057f, 1.021f, .995f, .98f, .974f, .975f, .98f, .986f, .993f, .998f, 1.002f, 1.004f, 1.004f, 1.004f, 1.003f, 1f))
    const val fastMs = 160
    const val baseMs = 240
    const val slowMs = 360
    const val pressMs = 120
    const val releaseMs = 550
    const val pageMs = 620
    const val pageStaggerMs = 36
    const val detailMs = 600
    const val detailStaggerMs = 28
    const val sheetMs = 620
    const val dialogMs = 500
    const val scrimMs = 300
    const val exitMs = 240
    const val popupMs = 380
    const val dialogItemMs = 550
    const val dialogStaggerMs = 30
    const val pressScale = .93f
    const val buttonScale = .96f
    const val iconScale = .86f

    private fun sampled(values: FloatArray): Easing = Easing { fraction ->
        val position = fraction.coerceIn(0f, 1f) * (values.size - 1)
        val index = position.toInt().coerceAtMost(values.lastIndex - 1)
        values[index] + (values[index + 1] - values[index]) * (position - index)
    }
}

data class PrototypeMotionSettings(val reduced: Boolean = false, val decorations: Boolean = true)
val LocalPrototypeMotion = staticCompositionLocalOf { PrototypeMotionSettings() }
