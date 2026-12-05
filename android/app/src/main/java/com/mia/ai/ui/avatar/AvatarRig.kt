package com.mia.ai.ui.avatar

import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.mia.ai.ai.Mood
import com.mia.ai.voice.LipFrame
import dev.romainguy.kotlin.math.Float3
import io.github.sceneview.node.CameraNode
import kotlin.math.atan
import kotlin.math.max

/**
 * Drives Sofia's GLB every frame on the render thread:
 *  - body clips from the file (idle / talking / listening / thinking / happy / sad) with crossfades,
 *    procedural breathing if the file has no clips;
 *  - blend shapes (blink, smile, emotions, visemes from real audio, eye gaze) via [ExpressionMixer];
 *  - head (and neck) turned towards the camera, plus small mood/state head motion.
 *
 * Assumes the glTF convention: the character faces +Z in its rest pose.
 */
class AvatarRig(private val engine: Engine, private val instance: FilamentInstance) {
    private val asset: FilamentAsset = instance.asset
    private val animator = instance.animator
    private val tm = engine.transformManager
    private val rm = engine.renderableManager

    private class MorphBinding(val renderable: Int, val shapes: Array<Shape?>, val weights: FloatArray)
    private class Bone(val instance: Int, val restLocal: FloatArray, val restWorld: FloatArray)

    private val morphs: List<MorphBinding>
    private val head: Bone?
    private val neck: Bone?
    private val chest: Bone?
    private val clipNames: List<String> = (0 until animator.animationCount).map { animator.getAnimationName(it) ?: "clip$it" }

    val mixer: ExpressionMixer

    /** Short human-readable summary, logged once for troubleshooting a new model. */
    val summary: String

    private var cameraEye = floatArrayOf(0f, 1.5f, 2f)
    private var currentClip = -1
    private var currentTime = 0f
    private var previousClip = -1
    private var previousTime = 0f
    private var fade = 1f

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
        mixer = ExpressionMixer(found)

        val named = instance.entities.map { it to (asset.getName(it) ?: "") }
        fun bone(exact: List<String>, contains: String, exclude: List<String>): Bone? {
            val norm = named.map { (e, n) -> e to n.lowercase().filter { it.isLetterOrDigit() } }
            val entity = exact.firstNotNullOfOrNull { want -> norm.firstOrNull { it.second == want }?.first }
                ?: norm.firstOrNull { (_, n) -> n.endsWith(contains) && exclude.none { n.contains(it) } }?.first
                ?: return null
            if (!tm.hasComponent(entity)) return null
            val ti = tm.getInstance(entity)
            val local = FloatArray(16).also { tm.getTransform(ti, it) }
            val world = FloatArray(16).also { tm.getWorldTransform(ti, it) }
            return Bone(ti, local, world)
        }
        head = bone(
            listOf("head", "mixamorighead", "jbipchead", "ccbasehead", "bip01head", "bip001head", "defhead", "headjnt"),
            "head", listOf("top", "end", "nub", "headset", "hair"),
        )
        neck = bone(listOf("neck", "mixamorigneck", "jbipcneck", "ccbaseneckTwist01".lowercase(), "bip01neck", "defneck"), "neck", listOf("twist2", "end"))
        chest = bone(
            listOf("spine2", "mixamorigspine2", "jbipcupperchest", "jbipcchest", "upperchest", "chest", "ccbasespine02", "spine02", "spine1", "mixamorigspine1"),
            "chest", listOf("end"),
        )

        summary = "clips=$clipNames, blendShapes=${found.size} (${found.joinToString(limit = 12)}), " +
            "head=${head != null}, neck=${neck != null}, chest=${chest != null}"
        Log.i("SofiaAvatar", summary)
    }

    /** Places the camera for a head-and-shoulders portrait, using the head bone if there is one. */
    fun frameCamera(camera: CameraNode) {
        val box = asset.boundingBox
        val c = box.center
        val h = box.halfExtent
        val height = max(0.1f, h[1] * 2f)
        val top = c[1] + h[1]
        val headPos = head?.let { Mat4.position(it.restWorld) } ?: floatArrayOf(c[0], top - 0.07f * height, c[2])
        // A model with no head bone may be a bust: then frame the whole box.
        val visible = if (head != null) 0.48f * height else height * 1.1f
        val target = if (head != null) floatArrayOf(headPos[0], headPos[1] - 0.11f * height, headPos[2]) else c.copyOf()
        val focal = 50.0
        camera.focalLength = focal
        val tanHalf = 12f / focal.toFloat() // 24 mm sensor height
        val distance = (visible / 2f) / tanHalf
        val eye = floatArrayOf(target[0], target[1] + 0.02f * height, headPos[2] + distance)
        camera.near = max(0.01f, distance * 0.05f)
        camera.far = distance * 20f + height * 4f
        camera.lookAt(Float3(eye[0], eye[1], eye[2]), Float3(target[0], target[1], target[2]), Float3(0f, 1f, 0f))
        cameraEye = eye
    }

    /** One frame of animation. [dt] in seconds. */
    fun update(dt: Float, mood: Mood, lip: LipFrame, speaking: Boolean, listening: Boolean, thinking: Boolean) {
        // 1. Restore procedurally driven bones so changes never accumulate (clips may overwrite them next).
        for (b in listOfNotNull(head, neck, chest)) tm.setTransform(b.instance, b.restLocal)

        // 2. Body animation from the file's clips, with crossfade between states.
        if (clipNames.isNotEmpty()) {
            val state = BodyState.from(mood, speaking, listening, thinking)
            val wanted = BodyState.pickClip(clipNames, state) ?: 0
            if (wanted != currentClip) {
                previousClip = currentClip
                previousTime = currentTime
                currentClip = wanted
                currentTime = 0f
                fade = if (previousClip < 0) 1f else 0f
            }
            currentTime = loop(currentClip, currentTime + dt)
            animator.applyAnimation(currentClip, currentTime)
            if (fade < 1f && previousClip >= 0) {
                previousTime = loop(previousClip, previousTime + dt)
                fade = (fade + dt / CROSSFADE_SEC).coerceAtMost(1f)
                animator.applyCrossFade(previousClip, previousTime, smooth(fade))
            }
        }

        // 3. Face.
        val pose = mixer.update(dt, mood, lip, speaking, listening, thinking)
        for (m in morphs) {
            for (i in m.weights.indices) m.weights[i] = m.shapes[i]?.let { mixer.weight(it) } ?: 0f
            rm.setMorphWeights(m.renderable, m.weights, 0)
        }

        // 4. Procedural breathing when the file has no body clips.
        if (clipNames.isEmpty()) chest?.let { b ->
            val world = world(b.instance)
            val rot = Mat4.rotation(1f, 0f, 0f, -0.012f * pose.breath)
            setWorld(b.instance, Mat4.rotateAround(world, rot, Mat4.position(world)))
        }

        // 5. Look at the camera (neck takes part of the turn), plus mood/state offsets.
        neck?.let { lookAtCamera(it, weight = 0.35f, offsetScale = 0.4f, pose) }
        head?.let { lookAtCamera(it, weight = 0.7f, offsetScale = 0.6f, pose) }

        animator.updateBoneMatrices()
    }

    private fun lookAtCamera(bone: Bone, weight: Float, offsetScale: Float, pose: HeadPose) {
        val now = world(bone.instance)
        val restRot = Mat4.rotationPart(bone.restWorld)
        val nowRot = Mat4.rotationPart(now)
        val delta = Mat4.multiply(nowRot, Mat4.transpose3(restRot))
        val forward = Mat4.transformDir(delta, floatArrayOf(0f, 0f, 1f))
        val pivot = Mat4.position(now)
        val toCam = floatArrayOf(cameraEye[0] - pivot[0], cameraEye[1] - pivot[1], cameraEye[2] - pivot[2])
        val look = Mat4.rotationBetween(forward, toCam, weight, MAX_TURN)
        val dir = Mat4.normalize(toCam)
        val offsets = Mat4.multiply(
            Mat4.rotation(0f, 1f, 0f, pose.yaw * offsetScale),
            Mat4.rotation(1f, 0f, 0f, pose.pitch * offsetScale),
            Mat4.rotation(dir[0], dir[1], dir[2], pose.roll * offsetScale),
        )
        setWorld(bone.instance, Mat4.rotateAround(now, Mat4.multiply(offsets, look), pivot))
    }

    private fun world(ti: Int) = FloatArray(16).also { tm.getWorldTransform(ti, it) }

    private fun setWorld(ti: Int, world: FloatArray) {
        val parent = tm.getParent(ti)
        val parentWorld = if (parent != 0 && tm.hasComponent(parent)) world(tm.getInstance(parent)) else Mat4.identity()
        tm.setTransform(ti, Mat4.multiply(Mat4.inverse(parentWorld), world))
    }

    private fun loop(clip: Int, t: Float): Float {
        val d = animator.getAnimationDuration(clip)
        return if (d > 0f) t % d else 0f
    }

    private fun smooth(x: Float) = x * x * (3f - 2f * x)

    companion object {
        const val CROSSFADE_SEC = 0.45f
        private val MAX_TURN = atan(1f) * 0.8f // ~36°
    }
}
