package com.mia.ai.wallpaper

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** Settings of Sofia's live wallpaper (its own screen, opened from the wallpaper picker or the app settings). */
data class WallpaperPrefs(
    val autoAnimations: Boolean = true,
    val touchReactions: Boolean = true,
    /** 0.5 .. 1.5 */
    val speed: Float = 1f,
    /** 0 .. 1.5: sway and breathing */
    val intensity: Float = 1f,
    /** 1 .. 1.6: how much bigger than "fills the screen" */
    val zoom: Float = 1f,
    /** -0.2 .. 0.2: moves her up (negative) or down on the screen */
    val shiftY: Float = 0f,
    /** Seconds between automatic pose changes (0 = never). */
    val changeEveryS: Int = 45,
    /** Pose ids that may be shown; empty = all. */
    val enabledPoses: Set<String> = emptySet(),
    val batterySaver: Boolean = false,
    /** Double tap: greeting pose (true) or open the voice mode (false). */
    val doubleTapGreets: Boolean = true,
)

object SofiaWallpaperSettings {
    private const val PREFS = "sofia_wallpaper"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): WallpaperPrefs {
        val p = prefs(context)
        return WallpaperPrefs(
            autoAnimations = p.getBoolean("auto", true),
            touchReactions = p.getBoolean("touch", true),
            speed = p.getFloat("speed", 1f).coerceIn(0.5f, 1.5f),
            intensity = p.getFloat("intensity", 1f).coerceIn(0f, 1.5f),
            zoom = p.getFloat("zoom", 1f).coerceIn(1f, 1.6f),
            shiftY = p.getFloat("shift_y", 0f).coerceIn(-0.2f, 0.2f),
            changeEveryS = p.getInt("change_every", 45).coerceIn(0, 3600),
            enabledPoses = p.getStringSet("poses", emptySet())?.toSet() ?: emptySet(),
            batterySaver = p.getBoolean("saver", false),
            doubleTapGreets = p.getBoolean("double_tap_greets", true),
        )
    }

    fun save(context: Context, s: WallpaperPrefs) {
        prefs(context).edit()
            .putBoolean("auto", s.autoAnimations)
            .putBoolean("touch", s.touchReactions)
            .putFloat("speed", s.speed)
            .putFloat("intensity", s.intensity)
            .putFloat("zoom", s.zoom)
            .putFloat("shift_y", s.shiftY)
            .putInt("change_every", s.changeEveryS)
            .putStringSet("poses", s.enabledPoses)
            .putBoolean("saver", s.batterySaver)
            .putBoolean("double_tap_greets", s.doubleTapGreets)
            .apply()
    }

    /** Calls [onChange] whenever a setting changes; returns the function that stops listening. */
    fun observe(context: Context, onChange: (WallpaperPrefs) -> Unit): () -> Unit {
        val p = prefs(context)
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChange(load(context)) }
        p.registerOnSharedPreferenceChangeListener(l)
        return { p.unregisterOnSharedPreferenceChangeListener(l) }
    }
}

/** The pose set bundled in assets/wallpaper/ (made by tools/wallpaper/make_poses.py). */
object PoseLibrary {
    const val ROOT = "wallpaper/poses"

    fun load(context: Context): List<PoseInfo> = runCatching {
        val json = context.assets.open("$ROOT/poses.json").bufferedReader().use { it.readText() }
        parse(json)
    }.getOrDefault(emptyList())

    fun parse(json: String): List<PoseInfo> {
        val a = JSONObject(json).getJSONArray("poses")
        return (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            PoseInfo(o.getString("id"), o.optString("group", o.getString("id")), o.optBoolean("blink", true), o.optBoolean("smile", true), o.optBoolean("talk", false), o.optBoolean("real_mouth", false))
        }
    }
}
