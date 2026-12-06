package com.mia.ai.ui.avatar

import android.util.Log
import com.google.android.filament.Engine
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.mia.ai.ai.ConversationCues
import com.mia.ai.ai.Cue
import com.mia.ai.ai.Mood
import com.mia.ai.voice.LipFrame
import dev.romainguy.kotlin.math.Float3
import io.github.sceneview.node.CameraNode
import kotlin.math.atan
import kotlin.math.max

/** How much of Sofia the camera shows. */
enum class Framing { PORTRAIT, HALF, FULL }

/**
 * Drives Sofia's GLB every frame on the render thread by combining the controllers:
 *  [SofiaBehaviorController] decides (base state, gestures, face mood, eye contact) →
 *  [SofiaAnimationController] plays and blends body clips →
 *  [SofiaLipSyncController] + [SofiaEmotionController] drive the face (when the model has blend shapes) →
 *  head and neck turn towards the camera (the user), relaxed while a head gesture plays or while thinking.
 *
 * Assumes the glTF convention: the character faces +Z in its rest pose.
 */
class AvatarRig(engine: Engine, private val instance: FilamentInstance, greetOnStart: Boolean) {
    private val asset: FilamentAsset = instance.asset
    private val animator = instance.animator
    private val tm = engine.transformManager

    private class Bone(val instance: Int, val restLocal: FloatArray, val restWorld: FloatArray)

    private val head: Bone?
    private val neck: Bone?
    private val chest: Bone?

    val animation = SofiaAnimationController(engine, instance)
    val emotion = SofiaEmotionController(engine, instance)
    val lipSync = SofiaLipSyncController(emotion.shapes)
    val hair = SofiaHairPhysics(engine, instance)
    val behavior = SofiaBehaviorController(animation.available, greetOnStart = greetOnStart && animation.hasBody)

    /** Short human-readable summary, logged once for troubleshooting a new model. */
    val summary: String

    private var cameraEye = floatArrayOf(0f, 1.5f, 2f)
    private var cueSeq = ConversationCues.latest()
    private val cues = ArrayList<Cue>(8)
    private var eyeContact = 1f
    private var lastDecision: BehaviorDecision? = null

    init {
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
            "head", listOf("top", "end", "nub", "headset", "hair", "front"),
        )
        neck = bone(listOf("neck", "mixamorigneck", "jbipcneck", "ccbaseneckTwist01".lowercase(), "bip01neck", "defneck"), "neck", listOf("twist2", "end"))
        chest = bone(
            listOf("spine2", "mixamorigspine2", "jbipcupperchest", "jbipcchest", "upperchest", "chest", "ccbasespine02", "spine02", "spine1", "mixamorigspine1"),
            "chest", listOf("end"),
        )
        summary = "clips=${animation.clipNames}, body=${animation.hasBody}, gestures=${animation.available.size}, " +
            "blendShapes=${emotion.shapes.size} (${emotion.shapes.joinToString(limit = 12)}), lipSync=${lipSync.mode}, hairPhysics=${hair.active}, " +
            "head=${head != null}, neck=${neck != null}, chest=${chest != null}"
        Log.i("SofiaAvatar", summary)
    }

    /** Camera placement computed by [cameraPose]: eye, target (world) and lens. */
    class CameraPose(val eye: FloatArray, val target: FloatArray, val focal: Double, val near: Float, val far: Float)

    /**
     * Computes the camera for [framing]. [zoom] > 1 moves closer; [lift] shifts the subject down in the frame
     * by that fraction of her height (used by the wallpaper to leave room for the clock).
     * Uses the head bone if there is one; a model without a head bone may be a bust, so then the whole
     * bounding box is framed.
     */
    fun cameraPose(framing: Framing, zoom: Float, lift: Float = 0f): CameraPose {
        val box = asset.boundingBox
        val c = box.center
        val h = box.halfExtent
        val height = max(0.1f, h[1] * 2f)
        val bottom = c[1] - h[1]
        val top = c[1] + h[1]
        val headPos = head?.let { Mat4.position(it.restWorld) } ?: floatArrayOf(c[0], top - 0.07f * height, c[2])
        val (visible, targetY) = if (head == null) {
            height * 1.1f to c[1]
        } else when (framing) {
            Framing.PORTRAIT -> 0.42f * height to headPos[1] - 0.09f * height
            Framing.HALF -> 0.66f * height to headPos[1] - 0.22f * height
            Framing.FULL -> 1.12f * height to bottom + 0.5f * height
        }
        val focal = SofiaLook.LENS_MM
        val tanHalf = 12f / focal.toFloat() // 24 mm sensor height
        val distance = (visible / 2f) / tanHalf / zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val target = floatArrayOf(headPos[0], targetY + lift * height, headPos[2])
        val eye = floatArrayOf(target[0], target[1] + 0.02f * height, headPos[2] + distance)
        return CameraPose(eye, target, focal, max(0.01f, distance * 0.05f), distance * 20f + height * 4f)
    }

    /** Places the SceneView camera (in-app view). */
    fun frameCamera(camera: CameraNode, framing: Framing, zoom: Float) {
        val pose = cameraPose(framing, zoom)
        camera.focalLength = pose.focal
        camera.near = pose.near
        camera.far = pose.far
        camera.lookAt(Float3(pose.eye[0], pose.eye[1], pose.eye[2]), Float3(pose.target[0], pose.target[1], pose.target[2]), Float3(0f, 1f, 0f))
        setCameraEye(pose.eye)
    }

    /** Where the viewer is (world), for eye contact. Set it whenever the camera moves. */
    fun setCameraEye(eye: FloatArray) { cameraEye = eye.copyOf() }

    /** Starts a gesture right away (e.g. a wave when the wallpaper is tapped). */
    fun playGesture(request: GestureRequest) = animation.play(request)

    /** One frame of animation. [dt] in seconds. */
    fun update(dt: Float, mood: Mood, lip: LipFrame, speaking: Boolean, listening: Boolean, thinking: Boolean) {
        cues.clear()
        cueSeq = ConversationCues.drain(cueSeq, cues)
        val lipFrame = lipSync.update(dt, lip, speaking)
        val decision = behavior.update(
            dt,
            BehaviorInput(mood, speaking, listening, thinking, lipSync.voiceLevel),
            cues,
            animation.gesturePriority,
        )
        lastDecision = decision

        if (animation.hasBody) {
            animation.setBase(decision.base)
            decision.gesture?.let { animation.play(it) }
            animation.update(dt)
        } else {
            // Models without usable clips: restore procedurally driven bones so changes never accumulate.
            for (b in listOfNotNull(head, neck, chest)) tm.setTransform(b.instance, b.restLocal)
        }

        val pose = emotion.update(dt, decision.faceMood, lipFrame, speaking, listening, decision.thinking)

        // Procedural breathing only when the file has no body clips (the clips breathe themselves).
        if (!animation.hasBody) chest?.let { b ->
            val world = world(b.instance)
            val rot = Mat4.rotation(1f, 0f, 0f, -0.012f * pose.breath)
            setWorld(b.instance, Mat4.rotateAround(world, rot, Mat4.position(world)))
        }

        // Eye contact: head and neck turn towards the camera, less during head gestures and thinking.
        val wantContact = decision.eyeContact * (1f - 0.85f * animation.headGestureWeight)
        eyeContact += (wantContact - eyeContact) * (1f - kotlin.math.exp(-dt.coerceIn(0f, 0.1f) * 4f))
        // With a full body rig the clips already move the head, so the expression offsets are softened.
        val offsets = if (animation.hasBody) 0.5f else 1f
        neck?.let { lookAtCamera(it, weight = 0.35f * eyeContact, offsetScale = 0.4f * offsets, pose) }
        head?.let { lookAtCamera(it, weight = 0.7f * eyeContact, offsetScale = 0.6f * offsets, pose) }

        hair.update(dt)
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

    companion object {
        /** Fallback framing of the whole bounding box (used when the rig could not be built). */
        fun frameWholeModel(asset: FilamentAsset, camera: CameraNode) {
            val c = asset.boundingBox.center
            val h = asset.boundingBox.halfExtent
            val height = max(0.1f, h[1] * 2f)
            camera.focalLength = SofiaLook.LENS_MM
            val distance = (height * 1.15f / 2f) / (12f / SofiaLook.LENS_MM.toFloat())
            camera.near = max(0.01f, distance * 0.05f)
            camera.far = distance * 20f
            camera.lookAt(Float3(c[0], c[1], c[2] + distance), Float3(c[0], c[1], c[2]), Float3(0f, 1f, 0f))
        }

        const val MIN_ZOOM = 0.6f
        const val MAX_ZOOM = 2.2f
        private val MAX_TURN = atan(1f) * 0.8f // ~36°
    }
}
