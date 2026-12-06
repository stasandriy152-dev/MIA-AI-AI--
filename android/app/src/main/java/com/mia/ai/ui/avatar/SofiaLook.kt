package com.mia.ai.ui.avatar

import com.google.android.filament.ColorGrading
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.LightManager
import com.google.android.filament.ToneMapper
import com.google.android.filament.View

/** Cosy evening room around Sofia: lit wooden floor + blurred room picture behind her (tools/avatar/make_room.py). */
const val SOFIA_ROOM_ASSET = "models/room.glb"

/**
 * The realistic "cosy room" look, shared by the app and the live wallpaper:
 *  - warm key light from the front-left above, casting soft real shadows on the floor;
 *  - two rim lights from behind (cool "window" light on the right, warm lamp on the left) that outline her
 *    hair and shoulders against the dark background;
 *  - weaker image based light, so the shadows keep their depth;
 *  - soft (DPCF) shadows, ambient occlusion, ACES colours and an 85 mm portrait lens (see AvatarRig).
 * Intensities assume the f/16, 1/125 s, ISO 100 camera exposure used by SceneView and the wallpaper.
 */
object SofiaLook {
    /** Portrait lens: flatters the face and makes the background feel further away. */
    const val LENS_MM = 85.0

    /** Image based light (fill), dimmer than Filament's default 30 000. */
    const val IBL_INTENSITY = 12_000f

    /** Colour behind the room picture (linear), seen only at the far edges of very wide screens. */
    val SKY = floatArrayOf(0.012f, 0.0068f, 0.0047f)

    /** Key light: the only directional light, the one that casts shadows. */
    fun keyLight(): LightManager.Builder {
        val c = Colors.cct(3200f)
        return LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(c[0], c[1], c[2])
            .intensity(180_000f)
            .direction(0.45f, -0.51f, -0.73f)
            .castShadows(true)
            .shadowOptions(LightManager.ShadowOptions().apply {
                mapSize = 1024
                shadowCascades = 1
                normalBias = 0.6f
                constantBias = 0.002f
                stable = true
                shadowBulbRadius = 0.12f
            })
    }

    /** Creates the two rim lights; returns their entities (add them to the scene, destroy them on dispose). */
    fun createRimLights(engine: Engine): IntArray {
        fun spot(cct: Float, candela: Float, px: Float, py: Float, pz: Float, tx: Float, ty: Float, tz: Float): Int {
            val e = EntityManager.get().create()
            val c = Colors.cct(cct)
            LightManager.Builder(LightManager.Type.FOCUSED_SPOT)
                .color(c[0], c[1], c[2])
                .intensityCandela(candela)
                .position(px, py, pz)
                .direction(tx - px, ty - py, tz - pz)
                .spotLightCone(0.15f, 0.45f)
                .falloff(6f)
                .castShadows(false)
                .build(engine, e)
            return e
        }
        return intArrayOf(
            spot(7500f, 2_200_000f, 1.3f, 2.6f, -2.2f, 0f, 1.35f, 0f),   // cool, from the window side
            spot(3000f, 1_300_000f, -1.4f, 2.4f, -2.0f, 0f, 1.3f, 0f),   // warm, from the lamp side
        )
    }

    fun destroyLights(engine: Engine, entities: IntArray) {
        entities.forEach { engine.lightManager.destroy(it); EntityManager.get().destroy(it) }
    }

    /** Soft shadows, ambient occlusion and colour grading. Cheap enough for phones (one 1024 shadow map). */
    fun configureView(engine: Engine, view: View) {
        view.setShadowingEnabled(true)
        view.setShadowType(View.ShadowType.DPCF)
        view.softShadowOptions = view.softShadowOptions.apply { penumbraScale = 2.5f }
        view.ambientOcclusionOptions = view.ambientOcclusionOptions.apply {
            enabled = true
            radius = 0.25f
            intensity = 0.9f
            quality = View.QualityLevel.LOW
        }
        view.antiAliasing = View.AntiAliasing.FXAA
        view.colorGrading = ColorGrading.Builder()
            .toneMapper(ToneMapper.ACESLegacy())
            .build(engine)
    }

    /** Turns shadow casting / receiving on for the given renderable entities. */
    fun setShadows(engine: Engine, entities: IntArray, cast: Boolean, receive: Boolean) {
        val rm = engine.renderableManager
        for (e in entities) {
            if (!rm.hasComponent(e)) continue
            val i = rm.getInstance(e)
            rm.setCastShadows(i, cast)
            rm.setReceiveShadows(i, receive)
        }
    }
}
