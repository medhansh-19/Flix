package com.flix.sender

import kotlin.math.abs

internal object PreviewFlick {
    // Values are from the Mac viewer's perspective. Phone tilt is independent.
    fun landing(dx: Float, dy: Float, minimum: Float): Double? {
        val horizontal = abs(dx)
        val rise = -dy
        val upwardSend = rise >= minimum && rise >= horizontal * 0.65f
        val sidewaysSend = horizontal >= minimum && rise >= -horizontal * 0.25f
        if (!upwardSend && !sidewaysSend) return null

        return when {
            horizontal < minimum * 0.35f || horizontal < rise * 0.35f -> 0.5
            dx < 0 -> 0.0
            else -> 1.0
        }
    }
}
