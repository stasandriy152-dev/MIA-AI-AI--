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
 * Sofia's wardrobe: dress colours the user can pick. Each outfit is a full base-colour texture
 * (assets/wardrobe/<id>.jpg, built by tools/avatar/make_wardrobe.py) that replaces the model's baseColorMap at
 * runtime; mesh, rig and animations stay the same. The choice is shared by the app and the live wallpaper.
 */
enum class SofiaOutfit(val id: String, @StringRes val label: Int, val swatch: Long) {
    WINE("wine", R.string.outfit_wine, 0xFF7A1F33),
    BLACK("black", R.string.outfit_black, 0xFF1C1B22),
    EMERALD("emerald", R.string.outfit_emerald, 0xFF0E5C43),
    NAVY("navy", R.string.outfit_navy, 0xFF1F3170),
    ROSE("rose", R.string.outfit_rose, 0xFFC9708A),
    WHITE("white", R.string.outfit_white, 0xFFE8E4DF);

    val asset: String get() = "wardrobe/$id.jpg"

    companion object {
        fun fromId(id: String?): SofiaOutfit = entries.firstOrNull { it.id == id } ?: WINE
    }
}

object SofiaWardrobe {
    private const val PREFS = "sofia_wardrobe"
    private const val KEY = "outfit"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun current(context: Context): SofiaOutfit = SofiaOutfit.fromId(prefs(context).getString(KEY, null))

    fun set(context: Context, outfit: SofiaOutfit) {
        prefs(context).edit().putString(KEY, outfit.id).apply()
    }

    /** Calls [onChange] whenever the outfit changes; returns a function that stops listening. */
    fun observe(context: Context, onChange: (SofiaOutfit) -> Unit): () -> Unit {
        val p = prefs(context)
        val l = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == KEY) onChange(SofiaOutfit.fromId(sp.getString(KEY, null)))
        }
        p.registerOnSharedPreferenceChangeListener(l)
        return { p.unregisterOnSharedPreferenceChangeListener(l) }
    }

    /** Decodes the outfit texture. Slow (a 2048² JPEG): call it off the main thread. */
    fun decode(context: Context, outfit: SofiaOutfit): Bitmap? = runCatching {
        context.assets.open(outfit.asset).use { s ->
            BitmapFactory.decodeStream(s, null, BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPremultiplied = false
            })
        }
    }.onFailure { Log.w("SofiaWardrobe", "outfit ${outfit.id} not loaded: ${it.message}") }.getOrNull()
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
