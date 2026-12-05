package com.mia.ai.ui.avatar

import kotlin.math.sqrt

/**
 * A skeleton pose: local translation (x,y,z), rotation quaternion (x,y,z,w) and scale per bone,
 * packed in flat arrays so blending allocates nothing per frame.
 */
class BonePose(val size: Int) {
    val t = FloatArray(size * 3)
    val r = FloatArray(size * 4)
    val s = FloatArray(size * 3)

    fun copyFrom(o: BonePose) {
        o.t.copyInto(t); o.r.copyInto(r); o.s.copyInto(s)
    }

    /** Reads bone [i] from a column-major 4x4 local matrix (as Filament's TransformManager returns). */
    fun setFromMatrix(i: Int, m: FloatArray) {
        t[i * 3] = m[12]; t[i * 3 + 1] = m[13]; t[i * 3 + 2] = m[14]
        val sx = len(m[0], m[1], m[2]); val sy = len(m[4], m[5], m[6]); val sz = len(m[8], m[9], m[10])
        s[i * 3] = sx; s[i * 3 + 1] = sy; s[i * 3 + 2] = sz
        val ix = if (sx > 1e-8f) 1f / sx else 0f; val iy = if (sy > 1e-8f) 1f / sy else 0f; val iz = if (sz > 1e-8f) 1f / sz else 0f
        Quat.fromRotationMatrix(
            m[0] * ix, m[4] * iy, m[8] * iz,
            m[1] * ix, m[5] * iy, m[9] * iz,
            m[2] * ix, m[6] * iy, m[10] * iz,
            r, i * 4,
        )
    }

    /** Writes bone [i] as a column-major 4x4 matrix into [out]. */
    fun toMatrix(i: Int, out: FloatArray) {
        val x = r[i * 4]; val y = r[i * 4 + 1]; val z = r[i * 4 + 2]; val w = r[i * 4 + 3]
        val sx = s[i * 3]; val sy = s[i * 3 + 1]; val sz = s[i * 3 + 2]
        out[0] = (1 - 2 * (y * y + z * z)) * sx; out[1] = (2 * (x * y + z * w)) * sx; out[2] = (2 * (x * z - y * w)) * sx; out[3] = 0f
        out[4] = (2 * (x * y - z * w)) * sy; out[5] = (1 - 2 * (x * x + z * z)) * sy; out[6] = (2 * (y * z + x * w)) * sy; out[7] = 0f
        out[8] = (2 * (x * z + y * w)) * sz; out[9] = (2 * (y * z - x * w)) * sz; out[10] = (1 - 2 * (x * x + y * y)) * sz; out[11] = 0f
        out[12] = t[i * 3]; out[13] = t[i * 3 + 1]; out[14] = t[i * 3 + 2]; out[15] = 1f
    }

    /**
     * this = lerp(this, [other], [weight]) for the bones where [mask] is true (all bones if null).
     * Rotations use normalized lerp along the shortest arc, which is smooth and stable for animation blending.
     */
    fun blendTowards(other: BonePose, weight: Float, mask: BooleanArray? = null) {
        val w = weight.coerceIn(0f, 1f)
        if (w <= 0f) return
        for (i in 0 until size) {
            if (mask != null && !mask[i]) continue
            for (k in 0 until 3) {
                val a = i * 3 + k
                t[a] += (other.t[a] - t[a]) * w
                s[a] += (other.s[a] - s[a]) * w
            }
            Quat.nlerp(r, i * 4, other.r, i * 4, w, r, i * 4)
        }
    }

    private fun len(a: Float, b: Float, c: Float) = sqrt(a * a + b * b + c * c)
}

object Quat {
    /** Normalized lerp along the shortest path: out = normalize(a + (±b - a) * w). Safe if out aliases a. */
    fun nlerp(a: FloatArray, ao: Int, b: FloatArray, bo: Int, w: Float, out: FloatArray, oo: Int) {
        val dot = a[ao] * b[bo] + a[ao + 1] * b[bo + 1] + a[ao + 2] * b[bo + 2] + a[ao + 3] * b[bo + 3]
        val sign = if (dot < 0f) -1f else 1f
        val x = a[ao] + (sign * b[bo] - a[ao]) * w
        val y = a[ao + 1] + (sign * b[bo + 1] - a[ao + 1]) * w
        val z = a[ao + 2] + (sign * b[bo + 2] - a[ao + 2]) * w
        val q = a[ao + 3] + (sign * b[bo + 3] - a[ao + 3]) * w
        val n = sqrt(x * x + y * y + z * z + q * q).takeIf { it > 1e-8f } ?: 1f
        out[oo] = x / n; out[oo + 1] = y / n; out[oo + 2] = z / n; out[oo + 3] = q / n
    }

    /** Quaternion (x,y,z,w) of a pure rotation matrix given row by row. */
    fun fromRotationMatrix(
        m00: Float, m01: Float, m02: Float,
        m10: Float, m11: Float, m12: Float,
        m20: Float, m21: Float, m22: Float,
        out: FloatArray, o: Int,
    ) {
        val trace = m00 + m11 + m22
        var x: Float; var y: Float; var z: Float; var w: Float
        if (trace > 0f) {
            val s = sqrt(trace + 1f) * 2f
            w = 0.25f * s; x = (m21 - m12) / s; y = (m02 - m20) / s; z = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1f + m00 - m11 - m22) * 2f
            w = (m21 - m12) / s; x = 0.25f * s; y = (m01 + m10) / s; z = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1f + m11 - m00 - m22) * 2f
            w = (m02 - m20) / s; x = (m01 + m10) / s; y = 0.25f * s; z = (m12 + m21) / s
        } else {
            val s = sqrt(1f + m22 - m00 - m11) * 2f
            w = (m10 - m01) / s; x = (m02 + m20) / s; y = (m12 + m21) / s; z = 0.25f * s
        }
        val n = sqrt(x * x + y * y + z * z + w * w).takeIf { it > 1e-8f } ?: 1f
        out[o] = x / n; out[o + 1] = y / n; out[o + 2] = z / n; out[o + 3] = w / n
    }
}
