package com.mia.ai.ui.avatar

import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentInstance
import com.mia.ai.ai.Mood
import com.mia.ai.voice.LipFrame

/**
 * Facial expressions on the GLB's blend shapes (morph targets): emotions, blinking, eye gaze and the mouth
 * shapes requested by [SofiaLipSyncController]. The weights come from [ExpressionMixer].
 *
 * A model without blend shapes gets no face animation at all ([hasFace] = false): emotions are then shown
 * only through the body (gestures, posture, head), never by faking a face.
 */
class SofiaEmotionController(engine: Engine, instance: FilamentInstance) {
    private val rm = engine.renderableManager
    private val asset = instance.asset

    private class MorphBinding(val renderable: Int, val shapes: Array<Shape?>, val weights: FloatArray)

    private val morphs: List<MorphBinding>

    /** Blend shapes found in the model, by meaning. */
    val shapes: Set<Shape>
    val hasFace: Boolean get() = shapes.isNotEmpty()
    val mixer: ExpressionMixer

    init {
        val found = mutableSetOf<Shape>()
        morphs = instance.entities.toList().mapNotNull { entity ->
            val names = runCatching { asset.getMorphTargetNames(entity) }.getOrNull() ?: return@mapNotNull null
            if (names.isEmpty() || !rm.hasComponent(entity)) return@mapNotNull null
            val r = rm.getInstance(entity)
            val count = runCatching { rm.getMorphTargetCount(r) }.getOrDefault(names.size)
            if (count <= 0) return@mapNotNull null
            val shapes = Array(count) { i -> names.getOrNull(i)?.let { ShapeNames.classify(it) } }
            shapes.filterNotNull().forEach { found += it }
            if (shapes.all { it == null }) null else MorphBinding(r, shapes, FloatArray(count))
        }
        shapes = found
        mixer = ExpressionMixer(found)
    }

    /** One frame; returns the head offsets that go with the expression (thinking tilt, sad droop...). */
    fun update(dt: Float, mood: Mood, lip: LipFrame, speaking: Boolean, listening: Boolean, thinking: Boolean): HeadPose {
        val pose = mixer.update(dt, mood, lip, speaking, listening, thinking)
        for (m in morphs) {
            for (i in m.weights.indices) m.weights[i] = m.shapes[i]?.let { mixer.weight(it) } ?: 0f
            rm.setMorphWeights(m.renderable, m.weights, 0)
        }
        return pose
    }
}
