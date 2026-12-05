package com.mia.ai.ui.avatar

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tiny column-major 4x4 matrix / vector helpers (the layout Filament's TransformManager uses):
 * element (row r, column c) is at index c * 4 + r; translation is in indices 12, 13, 14.
 */
object Mat4 {
    fun identity() = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

    fun translation(x: Float, y: Float, z: Float) = identity().also { it[12] = x; it[13] = y; it[14] = z }

    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (c in 0 until 4) for (r in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = s
        }
        return out
    }

    fun multiply(vararg ms: FloatArray): FloatArray = ms.reduce { acc, m -> multiply(acc, m) }

    /** Rotation of [angle] radians around the (normalized) axis. */
    fun rotation(ax: Float, ay: Float, az: Float, angle: Float): FloatArray {
        val len = sqrt(ax * ax + ay * ay + az * az)
        if (len < 1e-6f || abs(angle) < 1e-7f) return identity()
        val x = ax / len; val y = ay / len; val z = az / len
        val c = cos(angle); val s = sin(angle); val t = 1 - c
        val m = identity()
        m[0] = t * x * x + c;     m[4] = t * x * y - s * z; m[8] = t * x * z + s * y
        m[1] = t * x * y + s * z; m[5] = t * y * y + c;     m[9] = t * y * z - s * x
        m[2] = t * x * z - s * y; m[6] = t * y * z + s * x; m[10] = t * z * z + c
        return m
    }

    /** General 4x4 inverse; returns identity for a singular matrix. */
    fun inverse(m: FloatArray): FloatArray {
        val inv = FloatArray(16)
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15] + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10]
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15] - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10]
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15] + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9]
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14] - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9]
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15] - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10]
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15] + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10]
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15] - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9]
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14] + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9]
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15] + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6]
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15] - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6]
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15] + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5]
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14] - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5]
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11] - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6]
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11] + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6]
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11] - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5]
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10] + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5]
        val det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12]
        if (abs(det) < 1e-12f) return identity()
        val d = 1f / det
        for (i in 0 until 16) inv[i] *= d
        return inv
    }

    fun position(m: FloatArray) = floatArrayOf(m[12], m[13], m[14])

    /** Applies the rotation/scale part to a direction. */
    fun transformDir(m: FloatArray, v: FloatArray) = floatArrayOf(
        m[0] * v[0] + m[4] * v[1] + m[8] * v[2],
        m[1] * v[0] + m[5] * v[1] + m[9] * v[2],
        m[2] * v[0] + m[6] * v[1] + m[10] * v[2],
    )

    /** Pure rotation (columns normalized, translation removed). */
    fun rotationPart(m: FloatArray): FloatArray {
        val out = identity()
        for (c in 0 until 3) {
            val x = m[c * 4]; val y = m[c * 4 + 1]; val z = m[c * 4 + 2]
            val len = sqrt(x * x + y * y + z * z).takeIf { it > 1e-8f } ?: 1f
            out[c * 4] = x / len; out[c * 4 + 1] = y / len; out[c * 4 + 2] = z / len
        }
        return out
    }

    fun transpose3(m: FloatArray): FloatArray {
        val out = identity()
        for (r in 0 until 3) for (c in 0 until 3) out[c * 4 + r] = m[r * 4 + c]
        return out
    }

    /** Rotates [m] around the world-space [pivot]: T(p) · R · T(-p) · m. */
    fun rotateAround(m: FloatArray, rotation: FloatArray, pivot: FloatArray): FloatArray =
        multiply(translation(pivot[0], pivot[1], pivot[2]), rotation, translation(-pivot[0], -pivot[1], -pivot[2]), m)

    /** Rotation that turns direction [from] towards [to], limited to [weight] of the angle and [maxAngle]. */
    fun rotationBetween(from: FloatArray, to: FloatArray, weight: Float, maxAngle: Float): FloatArray {
        val a = normalize(from); val b = normalize(to)
        val axis = cross(a, b)
        val dot = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1f, 1f)
        val angle = (acos(dot) * weight).coerceAtMost(maxAngle)
        return rotation(axis[0], axis[1], axis[2], angle)
    }

    fun normalize(v: FloatArray): FloatArray {
        val len = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        return if (len < 1e-8f) floatArrayOf(0f, 0f, 1f) else floatArrayOf(v[0] / len, v[1] / len, v[2] / len)
    }

    fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )
}
