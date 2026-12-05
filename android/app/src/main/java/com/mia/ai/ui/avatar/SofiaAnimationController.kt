package com.mia.ai.ui.avatar

import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentInstance

/**
 * Plays the body clips stored in the GLB with two layers and smooth transitions:
 *  - base layer: looping state clip (idle variants, talking, listening, thinking), cross-faded on change;
 *  - gesture layer: one gesture at a time (wave, nod, head tilt...) faded in and out on top of the base,
 *    only on the bones that the gesture animates (a nod moves the head, the body keeps breathing).
 *
 * Blending is done here on decomposed bone transforms (translation, quaternion, scale), not with
 * Filament's single cross-fade, so both layers and a base transition can be active at once.
 */
class SofiaAnimationController(engine: Engine, private val instance: FilamentInstance) {
    private val animator = instance.animator
    private val tm = engine.transformManager

    val clipNames: List<String> = (0 until animator.animationCount).map { animator.getAnimationName(it) ?: "clip$it" }
    private val clipIndex: Map<SofiaClip, Int> = SofiaClip.resolve(clipNames)
    val available: Set<SofiaClip> get() = clipIndex.keys

    /** True when the model has at least a base clip this controller can drive. */
    val hasBody: Boolean = SofiaClip.IDLE in clipIndex

    /** Transform instances of every bone animated by any clip. */
    private val bones: IntArray
    private val rest: BonePose
    private val masks: Array<BooleanArray>
    private val restMatrices: Array<FloatArray>
    private val headBones: BooleanArray

    private val basePose: BonePose
    private val scratch: BonePose
    private val gesturePose: BonePose
    private val matrix = FloatArray(16)

    private var base: SofiaClip? = null
    private var baseTime = 0f
    private var prevBase: SofiaClip? = null
    private var prevTime = 0f
    private var baseFade = 1f

    private var gesture: GestureRequest? = null
    private var gestureTime = 0f
    private var gestureLength = 0f

    /** 0..1 weight of the running gesture on the head (used to relax "look at camera" during a nod or look-around). */
    var headGestureWeight = 0f
        private set

    init {
        val candidates = instance.entities.filter { tm.hasComponent(it) }.map { tm.getInstance(it) }
        val restLocal = candidates.associateWith { ti -> FloatArray(16).also { tm.getTransform(ti, it) } }
        // Find which bones each clip animates: put a sentinel in every candidate, apply the clip, see what changed.
        val sentinel = Mat4.translation(SENTINEL, SENTINEL, SENTINEL)
        val read = FloatArray(16)
        val perClip = clipNames.indices.map { clip ->
            candidates.forEach { tm.setTransform(it, sentinel) }
            animator.applyAnimation(clip, 0f)
            candidates.filter { ti -> tm.getTransform(ti, read); !read.contentEquals(sentinel) }.toSet()
        }
        restLocal.forEach { (ti, m) -> tm.setTransform(ti, m) }
        val union = perClip.flatten().toSet()
        bones = candidates.filter { it in union }.toIntArray()
        rest = BonePose(bones.size).also { p -> bones.forEachIndexed { i, ti -> p.setFromMatrix(i, restLocal.getValue(ti)) } }
        restMatrices = Array(bones.size) { restLocal.getValue(bones[it]) }
        masks = Array(clipNames.size) { c -> BooleanArray(bones.size) { i -> bones[i] in perClip[c] } }
        val names = instance.entities.associate { e -> (if (tm.hasComponent(e)) tm.getInstance(e) else -1) to (instance.asset.getName(e) ?: "") }
        headBones = BooleanArray(bones.size) { i -> names[bones[i]].orEmpty().lowercase().let { it.endsWith("head") || it.endsWith("neck") } }
        basePose = BonePose(bones.size)
        scratch = BonePose(bones.size)
        gesturePose = BonePose(bones.size)
        Log.i(TAG, "clips=$clipNames mapped=${clipIndex.mapValues { clipNames[it.value] }} bones=${bones.size}")
    }

    fun setBase(clip: SofiaClip) {
        val c = if (clip in clipIndex) clip else SofiaClip.IDLE
        if (c == base) return
        if (base != null) {
            prevBase = base
            prevTime = baseTime
            baseFade = 0f
        }
        base = c
        baseTime = 0f
    }

    /** Priority of the running gesture, or -1. */
    val gesturePriority: Int get() = gesture?.priority ?: -1

    fun play(request: GestureRequest): Boolean {
        val idx = clipIndex[request.clip] ?: return false
        if (request.priority <= gesturePriority) return false
        gesture = request
        gestureTime = 0f
        gestureLength = animator.getAnimationDuration(idx) * request.repeats.coerceAtLeast(1)
        return true
    }

    /** Advances time, blends the layers and writes the bone transforms. */
    fun update(dt: Float) {
        val b = base ?: return
        val bi = clipIndex[b] ?: return
        baseTime = loop(bi, baseTime + dt)
        sample(bi, baseTime, basePose)
        val pb = prevBase
        if (pb != null && baseFade < 1f) {
            val pi = clipIndex.getValue(pb)
            prevTime = loop(pi, prevTime + dt)
            baseFade = (baseFade + dt / BASE_FADE_SEC).coerceAtMost(1f)
            sample(pi, prevTime, scratch)
            scratch.blendTowards(basePose, smooth(baseFade))
            basePose.copyFrom(scratch)
            if (baseFade >= 1f) prevBase = null
        }

        headGestureWeight = 0f
        gesture?.let { g ->
            val gi = clipIndex.getValue(g.clip)
            gestureTime += dt
            if (gestureTime >= gestureLength) {
                gesture = null
            } else {
                val fadeIn = minOf(GESTURE_FADE_IN, gestureLength * 0.3f)
                val fadeOut = minOf(GESTURE_FADE_OUT, gestureLength * 0.35f)
                val w = smooth(minOf(1f, gestureTime / fadeIn, (gestureLength - gestureTime) / fadeOut))
                val d = animator.getAnimationDuration(gi)
                sample(gi, if (d > 0f) gestureTime % d else 0f, gesturePose)
                basePose.blendTowards(gesturePose, w, masks[gi])
                if (headBones.indices.any { headBones[it] && masks[gi][it] }) headGestureWeight = w
            }
        }

        for (i in bones.indices) {
            basePose.toMatrix(i, matrix)
            tm.setTransform(bones[i], matrix)
        }
    }

    /** Samples clip [clip] at [t] into [out]; bones the clip doesn't animate get the rest pose. */
    private fun sample(clip: Int, t: Float, out: BonePose) {
        out.copyFrom(rest)
        val mask = masks[clip]
        // Channels a clip doesn't key (e.g. translation of a rotation-only gesture) come from the rest pose.
        for (i in bones.indices) if (mask[i]) tm.setTransform(bones[i], restMatrices[i])
        animator.applyAnimation(clip, t)
        for (i in bones.indices) {
            if (!mask[i]) continue
            tm.getTransform(bones[i], matrix)
            out.setFromMatrix(i, matrix)
        }
    }

    private fun loop(clip: Int, t: Float): Float {
        val d = animator.getAnimationDuration(clip)
        return if (d > 0f) t % d else 0f
    }

    private fun smooth(x: Float) = x * x * (3f - 2f * x)

    companion object {
        private const val TAG = "SofiaAvatar"
        private const val SENTINEL = 12345.678f
        const val BASE_FADE_SEC = 0.6f
        const val GESTURE_FADE_IN = 0.3f
        const val GESTURE_FADE_OUT = 0.4f
    }
}
