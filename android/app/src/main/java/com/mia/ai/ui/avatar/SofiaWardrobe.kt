package com.mia.ai.ui.avatar

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.annotation.StringRes
import com.google.android.filament.Engine
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.android.TextureHelper
import com.google.android.filament.gltfio.FilamentInstance
import com.mia.ai.R

/**
 * Sofia's wardrobe: dress colours and hair colours the user can pick. The model's own base-colour texture
 * (assets/wardrobe/wine.jpg = wine dress, natural dark hair) is recoloured on the phone with two masks
 * (dress_mask.png, hair_mask.png, built by tools/avatar/make_wardrobe.py): the fabric/strand detail is kept
 * and multiplied onto the new colour. Mesh, rig and animations stay the same; the hairstyle itself is part
 * of the 3D mesh and can't change here. The choice is shared by the app and the live wallpaper.
 */
enum class SofiaOutfit(val id: String, @StringRes val label: Int, val swatch: Long, val color: FloatArray?) {
    WINE("wine", R.string.outfit_wine, 0xFF7A1F33, null),
    BLACK("black", R.string.outfit_black, 0xFF1C1B22, floatArrayOf(0.10f, 0.095f, 0.11f)),
    RED("red", R.string.outfit_red, 0xFFB01822, floatArrayOf(0.55f, 0.05f, 0.07f)),
    CORAL("coral", R.string.outfit_coral, 0xFFE0705C, floatArrayOf(0.75f, 0.36f, 0.30f)),
    ROSE("rose", R.string.outfit_rose, 0xFFC9708A, floatArrayOf(0.66f, 0.34f, 0.43f)),
    LAVENDER("lavender", R.string.outfit_lavender, 0xFF9A86C2, floatArrayOf(0.50f, 0.42f, 0.62f)),
    PURPLE("purple", R.string.outfit_purple, 0xFF5E2380, floatArrayOf(0.30f, 0.10f, 0.40f)),
    NAVY("navy", R.string.outfit_navy, 0xFF1F3170, floatArrayOf(0.08f, 0.13f, 0.31f)),
    SKY("sky", R.string.outfit_sky, 0xFF6E9FD6, floatArrayOf(0.35f, 0.52f, 0.70f)),
    EMERALD("emerald", R.string.outfit_emerald, 0xFF0E5C43, floatArrayOf(0.05f, 0.27f, 0.19f)),
    MINT("mint", R.string.outfit_mint, 0xFF7CC4A6, floatArrayOf(0.40f, 0.62f, 0.52f)),
    MUSTARD("mustard", R.string.outfit_mustard, 0xFFC4961E, floatArrayOf(0.62f, 0.46f, 0.10f)),
    BEIGE("beige", R.string.outfit_beige, 0xFFC4A886, floatArrayOf(0.62f, 0.52f, 0.40f)),
    CHOCOLATE("chocolate", R.string.outfit_chocolate, 0xFF4E2C1C, floatArrayOf(0.25f, 0.14f, 0.09f)),
    GREY("grey", R.string.outfit_grey, 0xFF7A7A80, floatArrayOf(0.38f, 0.38f, 0.40f)),
    WHITE("white", R.string.outfit_white, 0xFFE8E4DF, floatArrayOf(0.66f, 0.645f, 0.63f));

    companion object {
        fun fromId(id: String?): SofiaOutfit = entries.firstOrNull { it.id == id } ?: WINE
    }
}

enum class SofiaHair(val id: String, @StringRes val label: Int, val swatch: Long, val color: FloatArray?) {
    NATURAL("natural", R.string.hair_natural, 0xFF3A2A22, null),
    BLACK("black", R.string.hair_black, 0xFF141212, floatArrayOf(0.05f, 0.045f, 0.045f)),
    CHESTNUT("chestnut", R.string.hair_chestnut, 0xFF6B3E22, floatArrayOf(0.30f, 0.17f, 0.09f)),
    COPPER("copper", R.string.hair_copper, 0xFFA8461E, floatArrayOf(0.42f, 0.16f, 0.07f)),
    BLONDE("blonde", R.string.hair_blonde, 0xFFD2AE6E, floatArrayOf(0.50f, 0.38f, 0.22f)),
    PLATINUM("platinum", R.string.hair_platinum, 0xFFDCD6C8, floatArrayOf(0.64f, 0.60f, 0.54f));

    companion object {
        fun fromId(id: String?): SofiaHair = entries.firstOrNull { it.id == id } ?: NATURAL
    }
}

/** What Sofia wears: dress colour + hair colour. */
data class SofiaLook(val outfit: SofiaOutfit, val hair: SofiaHair) {
    /** The look the GLB already has: nothing to recolour. */
    val isDefault: Boolean get() = outfit.color == null && hair.color == null
}

object SofiaWardrobe {
    private const val PREFS = "sofia_wardrobe"
    private const val KEY = "outfit"
    private const val KEY_HAIR = "hair"
    private const val BASE = "wardrobe/wine.jpg"
    private const val DRESS_MASK = "wardrobe/dress_mask.png"
    private const val HAIR_MASK = "wardrobe/hair_mask.png"
    /** Median brightness of the dress / hair texels in the base texture (from make_wardrobe.py). */
    private const val DRESS_REF = 0.1425f
    private const val HAIR_REF = 0.1203f

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun current(context: Context): SofiaLook {
        val p = prefs(context)
        return SofiaLook(SofiaOutfit.fromId(p.getString(KEY, null)), SofiaHair.fromId(p.getString(KEY_HAIR, null)))
    }

    fun set(context: Context, outfit: SofiaOutfit) {
        prefs(context).edit().putString(KEY, outfit.id).apply()
    }

    fun setHair(context: Context, hair: SofiaHair) {
        prefs(context).edit().putString(KEY_HAIR, hair.id).apply()
    }

    /** Calls [onChange] whenever the look changes; returns a function that stops listening. */
    fun observe(context: Context, onChange: (SofiaLook) -> Unit): () -> Unit {
        val p = prefs(context)
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY || key == KEY_HAIR) onChange(current(context))
        }
        p.registerOnSharedPreferenceChangeListener(l)
        return { p.unregisterOnSharedPreferenceChangeListener(l) }
    }

    private fun bitmap(context: Context, asset: String): Bitmap? =
        context.assets.open(asset).use { s ->
            BitmapFactory.decodeStream(s, null, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPremultiplied = false
            })
        }

    /** Builds the texture for [look]. Slow (2048² pixels): call it off the main thread. */
    fun decode(context: Context, look: SofiaLook): Bitmap? = runCatching {
        val base = bitmap(context, BASE) ?: return@runCatching null
        if (look.isDefault) return@runCatching base
        val w = base.width
        val h = base.height
        val px = IntArray(w * h)
        base.getPixels(px, 0, w, 0, 0, w, h)
        fun mask(asset: String): IntArray? {
            val m = bitmap(context, asset) ?: return null
            val scaled = if (m.width == w && m.height == h) m else Bitmap.createScaledBitmap(m, w, h, true).also { m.recycle() }
            val out = IntArray(w * h)
            scaled.getPixels(out, 0, w, 0, 0, w, h)
            scaled.recycle()
            return out
        }
        val dress = look.outfit.color?.let { c -> mask(DRESS_MASK)?.let { c to it } }
        val hair = look.hair.color?.let { c -> mask(HAIR_MASK)?.let { c to it } }
        for (i in px.indices) {
            val p = px[i]
            var r = ((p shr 16) and 0xFF) / 255f
            var g = ((p shr 8) and 0xFF) / 255f
            var b = (p and 0xFF) / 255f
            val lum = (r + g + b) / 3f
            dress?.let { (c, m) ->
                val k = (m[i] and 0xFF) / 255f
                if (k > 0.004f) {
                    val f = Math.pow((lum / DRESS_REF).toDouble(), 1.1).toFloat()
                    r = mix(r, (c[0] * f).coerceIn(0f, 1f), k); g = mix(g, (c[1] * f).coerceIn(0f, 1f), k); b = mix(b, (c[2] * f).coerceIn(0f, 1f), k)
                }
            }
            hair?.let { (c, m) ->
                val k = (m[i] and 0xFF) / 255f
                if (k > 0.004f) {
                    val f = Math.pow((lum / HAIR_REF).toDouble(), 0.75).toFloat()
                    r = mix(r, (c[0] * f).coerceIn(0f, 1f), k); g = mix(g, (c[1] * f).coerceIn(0f, 1f), k); b = mix(b, (c[2] * f).coerceIn(0f, 1f), k)
                }
            }
            px[i] = (0xFF shl 24) or ((r * 255f + 0.5f).toInt() shl 16) or ((g * 255f + 0.5f).toInt() shl 8) or (b * 255f + 0.5f).toInt()
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        base.recycle()
        out
    }.onFailure { Log.w("SofiaWardrobe", "look $look not built: ${it.message}") }.getOrNull()

    private fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k
}

/**
 * Puts outfit textures on one model instance. Must be used on the thread that owns the Filament engine.
 * Keeps the texture it created so it can be freed when the outfit changes or the view goes away.
 */
class OutfitApplier(private val engine: Engine) {
    private var texture: Texture? = null

    fun apply(instance: FilamentInstance, bitmap: Bitmap) {
        val levels = (31 - Integer.numberOfLeadingZeros(maxOf(bitmap.width, bitmap.height))) + 1
        val tex = Texture.Builder()
            .width(bitmap.width).height(bitmap.height)
            .levels(levels)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.SRGB8_A8)
            .build(engine)
        TextureHelper.setBitmap(engine, tex, 0, bitmap)
        tex.generateMipmaps(engine)
        val sampler = TextureSampler(
            TextureSampler.MinFilter.LINEAR_MIPMAP_LINEAR,
            TextureSampler.MagFilter.LINEAR,
            TextureSampler.WrapMode.REPEAT,
        )
        val rm = engine.renderableManager
        for (e in instance.entities) {
            if (!rm.hasComponent(e)) continue
            val ri = rm.getInstance(e)
            for (p in 0 until rm.getPrimitiveCount(ri)) {
                val mi = rm.getMaterialInstanceAt(ri, p)
                if (mi.material.hasParameter("baseColorMap")) mi.setParameter("baseColorMap", tex, sampler)
            }
        }
        texture?.let { runCatching { engine.destroyTexture(it) } }
        texture = tex
    }

    fun release() {
        texture?.let { runCatching { engine.destroyTexture(it) } }
        texture = null
    }
}
