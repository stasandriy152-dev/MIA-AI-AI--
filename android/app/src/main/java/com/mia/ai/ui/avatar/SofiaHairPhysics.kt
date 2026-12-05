package com.mia.ai.ui.avatar

import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentInstance
import kotlin.math.sqrt

/**
 * Spring-bone hair physics (the same idea as VRM SpringBone), for models whose hair has its own bone chains.
 *
 * Every hair bone keeps a simulated tail point. Each frame the tail keeps part of its velocity (inertia),
 * is pulled back towards where the animation puts it (stiffness), falls a little (gravity), is pushed out
 * of sphere colliders around the head, neck and chest (so hair never goes through the body), and is kept at
 * the bone's length. The bone is then rotated to point at its tail.
 *
 * Hair bones are found by name: `hair`, `J_Sec_Hair`, `spring`, `ponytail`, `braid`. The bundled Meshy model
 * has no such bones (its hair is part of the single skinned mesh), so this does nothing for it and costs
 * nothing; see docs/SOFIA_3D_MODEL.md for adding hair bones in Blender.
 */
class SofiaHairPhysics(engine: Engine, instance: FilamentInstance) {
    private val tm = engine.transformManager

    private class Joint(val bone: Int, val child: Int, val length: Float) {
        val tail = FloatArray(3)
        val prevTail = FloatArray(3)
        var initialized = false
    }

    private class Collider(val bone: Int, val radius: Float)

    private val joints: List<Joint>
    private val colliders: List<Collider>
    val active: Boolean get() = joints.isNotEmpty()

    var stiffness = 0.55f
    var drag = 0.35f
    var gravity = 0.9f // m/s² equivalent pull, softer than real gravity so hair doesn't hang flat

    init {
        val byInstance = instance.entities.filter { tm.hasComponent(it) }.associate { e ->
            tm.getInstance(e) to (instance.asset.getName(e) ?: "").lowercase()
        }
        fun isHair(n: String) = HAIR_WORDS.any { n.contains(it) } && !n.contains("hairline")
        val hair = byInstance.filterValues { isHair(it) }.keys
        val children = mutableMapOf<Int, Int>()
        for (ti in byInstance.keys) {
            val parent = tm.getParent(ti)
            if (parent != 0 && tm.hasComponent(parent)) {
                val p = tm.getInstance(parent)
                if (p in hair && ti in hair) children.putIfAbsent(p, ti)
            }
        }
        val w = FloatArray(16)
        joints = hair.mapNotNull { b ->
            val c = children[b] ?: return@mapNotNull null
            tm.getWorldTransform(b, w); val a = Mat4.position(w)
            tm.getWorldTransform(c, w); val z = Mat4.position(w)
            val len = dist(a, z)
            if (len < 1e-4f) null else Joint(b, c, len)
        }
        // Colliders: head, neck and chest spheres sized from the skeleton.
        fun find(vararg names: String) = byInstance.entries.firstOrNull { (_, n) -> names.any { n.endsWith(it) } }?.key
        val head = find("head"); val neck = find("neck"); val chest = find("spine2", "chest", "upperchest")
        colliders = if (joints.isEmpty()) emptyList() else listOfNotNull(
            head?.let { Collider(it, 0.105f) },
            neck?.let { Collider(it, 0.065f) },
            chest?.let { Collider(it, 0.15f) },
        )
    }

    /** Call after the body animation and before updateBoneMatrices(). */
    fun update(dt: Float) {
        if (joints.isEmpty()) return
        val d = dt.coerceIn(0f, 1f / 30f)
        val w = FloatArray(16)
        val centers = colliders.map { c -> tm.getWorldTransform(c.bone, w); Mat4.position(w) to c.radius }
        for (j in joints) {
            tm.getWorldTransform(j.bone, w); val head = Mat4.position(w)
            tm.getWorldTransform(j.child, w); val animatedTail = Mat4.position(w)
            if (!j.initialized) {
                animatedTail.copyInto(j.tail); animatedTail.copyInto(j.prevTail); j.initialized = true
            }
            val next = FloatArray(3)
            for (k in 0 until 3) {
                val velocity = (j.tail[k] - j.prevTail[k]) * (1f - drag)
                next[k] = j.tail[k] + velocity + (animatedTail[k] - j.tail[k]) * stiffness
            }
            next[1] -= gravity * d * d * 60f
            SpringMath.collide(next, centers)
            SpringMath.keepLength(head, next, j.length)
            j.tail.copyInto(j.prevTail)
            next.copyInto(j.tail)
            // Rotate the bone so it points at the simulated tail.
            val rot = Mat4.rotationBetween(
                floatArrayOf(animatedTail[0] - head[0], animatedTail[1] - head[1], animatedTail[2] - head[2]),
                floatArrayOf(next[0] - head[0], next[1] - head[1], next[2] - head[2]),
                1f, 1.2f,
            )
            tm.getWorldTransform(j.bone, w)
            val world = Mat4.rotateAround(w, rot, head)
            val parent = tm.getParent(j.bone)
            val parentWorld = if (parent != 0 && tm.hasComponent(parent)) FloatArray(16).also { tm.getWorldTransform(tm.getInstance(parent), it) } else Mat4.identity()
            tm.setTransform(j.bone, Mat4.multiply(Mat4.inverse(parentWorld), world))
        }
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        val x = a[0] - b[0]; val y = a[1] - b[1]; val z = a[2] - b[2]
        return sqrt(x * x + y * y + z * z)
    }

    companion object {
        private val HAIR_WORDS = listOf("hair", "spring", "ponytail", "braid", "jsechair")
    }
}

/** Pure helpers of the spring solver (unit-tested). */
object SpringMath {
    /** Pushes point [p] out of every sphere (center, radius). */
    fun collide(p: FloatArray, spheres: List<Pair<FloatArray, Float>>) {
        for ((c, r) in spheres) {
            val x = p[0] - c[0]; val y = p[1] - c[1]; val z = p[2] - c[2]
            val len = sqrt(x * x + y * y + z * z)
            if (len < r && len > 1e-6f) {
                val k = r / len
                p[0] = c[0] + x * k; p[1] = c[1] + y * k; p[2] = c[2] + z * k
            }
        }
    }

    /** Moves [tail] along the head→tail direction so that its distance from [head] is [length]. */
    fun keepLength(head: FloatArray, tail: FloatArray, length: Float) {
        val x = tail[0] - head[0]; val y = tail[1] - head[1]; val z = tail[2] - head[2]
        val len = sqrt(x * x + y * y + z * z)
        if (len < 1e-6f) return
        val k = length / len
        tail[0] = head[0] + x * k; tail[1] = head[1] + y * k; tail[2] = head[2] + z * k
    }
}
