package com.example.task_project.render

import kotlin.math.cos
import kotlin.math.sin

/**
 * Zero-allocation 3D math utilities for column-major 4x4 matrices matching
 * Filament's conventions.
 */
object MathUtils {

    private const val DEG_TO_RAD = (Math.PI / 180.0)

    /**
     * Writes an identity matrix into [out] (length >= 16).
     */
    fun setIdentity(out: FloatArray) {
        out[0] = 1f; out[1] = 0f; out[2] = 0f; out[3] = 0f
        out[4] = 0f; out[5] = 1f; out[6] = 0f; out[7] = 0f
        out[8] = 0f; out[9] = 0f; out[10] = 1f; out[11] = 0f
        out[12] = 0f; out[13] = 0f; out[14] = 0f; out[15] = 1f
    }

    /**
     * Builds a column-major transform matrix that:
     *   1. Translates model center (-cx, -cy, -cz) to the origin
     *   2. Uniformly scales by [scale] so the model fits unit radius
     *   3. Rotates around X by [pitchDeg] and around Y by [yawDeg] (Ry * Rx)
     *
     * Equivalent to: M = Ry(yaw) * Rx(pitch) * S(scale) * T(-center).
     */
    fun buildModelMatrix(
        centerX: Float,
        centerY: Float,
        centerZ: Float,
        scale: Float,
        yawDeg: Float,
        pitchDeg: Float,
        out: FloatArray
    ) {
        val yawRad = yawDeg * DEG_TO_RAD
        val pitchRad = pitchDeg * DEG_TO_RAD

        val cy = cos(yawRad).toFloat()
        val sy = sin(yawRad).toFloat()
        val cx = cos(pitchRad).toFloat()
        val sx = sin(pitchRad).toFloat()

        // R = Ry * Rx (column-major)
        val r00 = cy
        val r01 = sy * sx
        val r02 = sy * cx

        val r10 = 0f
        val r11 = cx
        val r12 = -sx

        val r20 = -sy
        val r21 = cy * sx
        val r22 = cy * cx

        // M = R * S
        out[0] = r00 * scale
        out[1] = r10 * scale
        out[2] = r20 * scale
        out[3] = 0f

        out[4] = r01 * scale
        out[5] = r11 * scale
        out[6] = r21 * scale
        out[7] = 0f

        out[8] = r02 * scale
        out[9] = r12 * scale
        out[10] = r22 * scale
        out[11] = 0f

        // Translation = -(R * S * center)
        out[12] = -(out[0] * centerX + out[4] * centerY + out[8] * centerZ)
        out[13] = -(out[1] * centerX + out[5] * centerY + out[9] * centerZ)
        out[14] = -(out[2] * centerX + out[6] * centerY + out[10] * centerZ)
        out[15] = 1f
    }

    /**
     * Multiplies two column-major 4x4 double matrices: out = a * b.
     * [out] must not alias [a] or [b].
     */
    fun multiplyMat4D(a: DoubleArray, b: DoubleArray, out: DoubleArray) {
        for (col in 0..3) {
            val b0 = b[col * 4]
            val b1 = b[col * 4 + 1]
            val b2 = b[col * 4 + 2]
            val b3 = b[col * 4 + 3]

            out[col * 4] = a[0] * b0 + a[4] * b1 + a[8] * b2 + a[12] * b3
            out[col * 4 + 1] = a[1] * b0 + a[5] * b1 + a[9] * b2 + a[13] * b3
            out[col * 4 + 2] = a[2] * b0 + a[6] * b1 + a[10] * b2 + a[14] * b3
            out[col * 4 + 3] = a[3] * b0 + a[7] * b1 + a[11] * b2 + a[15] * b3
        }
    }

    /**
     * Projects a world-space point `(wx, wy, wz)` through [viewMatrix] and
     * [projMatrix] (both column-major double[16]) into Android screen pixels
     * relative to the full SurfaceView (top-left origin, Y downward).
     *
     * Writes `(screenX, screenY, viewDepth)` into [outScreenXYZ] (length >= 3).
     * Returns `true` if the point is in front of the camera.
     */
    fun projectWorldToScreen(
        wx: Double,
        wy: Double,
        wz: Double,
        viewMatrix: DoubleArray,
        projMatrix: DoubleArray,
        vpLeft: Float,
        vpTop: Float,
        vpWidth: Float,
        vpHeight: Float,
        outScreenXYZ: FloatArray
    ): Boolean {
        // View space coordinates (camera looks down -Z).
        val vx = viewMatrix[0] * wx + viewMatrix[4] * wy + viewMatrix[8] * wz + viewMatrix[12]
        val vy = viewMatrix[1] * wx + viewMatrix[5] * wy + viewMatrix[9] * wz + viewMatrix[13]
        val vz = viewMatrix[2] * wx + viewMatrix[6] * wy + viewMatrix[10] * wz + viewMatrix[14]
        val vw = viewMatrix[3] * wx + viewMatrix[7] * wy + viewMatrix[11] * wz + viewMatrix[15]

        // Reject points behind the camera.
        if (vz >= -0.001) {
            return false
        }

        // Clip space coordinates.
        val cx = projMatrix[0] * vx + projMatrix[4] * vy + projMatrix[8] * vz + projMatrix[12] * vw
        val cy = projMatrix[1] * vx + projMatrix[5] * vy + projMatrix[9] * vz + projMatrix[13] * vw
        val cw = projMatrix[3] * vx + projMatrix[7] * vy + projMatrix[11] * vz + projMatrix[15] * vw

        if (cw <= 1e-5) {
            return false
        }

        val ndcX = cx / cw
        val ndcY = cy / cw

        outScreenXYZ[0] = vpLeft + ((ndcX * 0.5 + 0.5) * vpWidth).toFloat()
        outScreenXYZ[1] = vpTop + ((0.5 - ndcY * 0.5) * vpHeight).toFloat()
        outScreenXYZ[2] = (-vz).toFloat()
        return true
    }

    /**
     * Clamps [value] into `[min, max]`.
     */
    fun clamp(value: Float, min: Float, max: Float): Float {
        return when {
            value < min -> min
            value > max -> max
            else -> value
        }
    }
}
