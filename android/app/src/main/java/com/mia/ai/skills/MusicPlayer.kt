package com.mia.ai.skills

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore

/**
 * Music apps Sofia can drive by voice. With notification access she sees the players' media sessions
 * (MediaSessionManager), so she can pause/skip the exact app and ask SoundCloud, Spotify, YouTube Music...
 * to play from a search, the way car systems and assistants do. Without it, media keys and app links are used.
 */
object MusicPlayer {
    data class App(val id: String, val packageName: String, val label: String, val names: List<String>)

    val SOUNDCLOUD = App("soundcloud", "com.soundcloud.android", "SoundCloud", listOf("soundcloud", "саундклауд", "саунд клауд", "саундклаут"))
    val APPS = listOf(
        SOUNDCLOUD,
        App("youtube_music", "com.google.android.apps.youtube.music", "YouTube Music", listOf("youtube music", "ютуб музик", "ютуб мюзік", "ютуб музика")),
        App("spotify", "com.spotify.music", "Spotify", listOf("spotify", "спотіфай", "спотифай")),
        App("deezer", "deezer.android.app", "Deezer", listOf("deezer", "дізер")),
        App("apple_music", "com.apple.android.music", "Apple Music", listOf("apple music", "епл музик")),
        App("youtube", "com.google.android.youtube", "YouTube", listOf("youtube", "ютуб", "ютюб")),
    )

    /** The music app the user named ("в саундклауді" → SoundCloud), or null. */
    fun byName(name: String?): App? {
        val n = name?.lowercase()?.trim().orEmpty()
        if (n.isEmpty()) return null
        // Longest alias first: "ютуб музика" is YouTube Music, not YouTube.
        return APPS.flatMap { a -> a.names.map { it to a } }.sortedByDescending { it.first.length }
            .firstOrNull { (alias, _) -> n.contains(alias) }?.second ?: APPS.firstOrNull { it.id == n }
    }

    fun byId(id: String?): App? = APPS.firstOrNull { it.id == id }

    fun installed(context: Context, app: App): Boolean =
        runCatching { context.packageManager.getPackageInfo(app.packageName, 0); true }.getOrDefault(false)

    /** Media sessions of the players (needs notification access), most recently active first. */
    fun sessions(context: Context): List<MediaController> = runCatching {
        val msm = context.getSystemService(MediaSessionManager::class.java) ?: return emptyList()
        msm.getActiveSessions(ComponentName(context, SofiaNotificationListener::class.java))
    }.getOrDefault(emptyList())

    /** The player to control: the one playing now, else the app asked for, else the most recent one. */
    fun controller(context: Context, app: App? = null): MediaController? {
        val list = sessions(context)
        if (app != null) list.firstOrNull { it.packageName == app.packageName }?.let { return it }
        return list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
    }

    fun label(context: Context, pkg: String): String =
        APPS.firstOrNull { it.packageName == pkg }?.label ?: runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)

    /** Asks a running player to search and play (works when the app supports it, e.g. for car systems). */
    fun playFromSession(context: Context, app: App, query: String): Boolean {
        val c = sessions(context).firstOrNull { it.packageName == app.packageName } ?: return false
        val actions = c.playbackState?.actions ?: 0L
        if (actions and PlaybackState.ACTION_PLAY_FROM_SEARCH == 0L) return false
        return runCatching { c.transportControls.playFromSearch(query, Bundle()); true }.getOrDefault(false)
    }

    /** "Play from search" intent aimed at [app], or null when the app doesn't accept it. */
    fun searchIntent(context: Context, app: App?, query: String): Intent? {
        val i = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(android.app.SearchManager.QUERY, query)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
        }
        val handlers = runCatching { context.packageManager.queryIntentActivities(i, 0) }.getOrDefault(emptyList())
            .map { it.activityInfo.packageName }
        val pkg = if (app != null) app.packageName.takeIf { it in handlers }
        else APPS.map { it.packageName }.firstOrNull { it in handlers } ?: handlers.firstOrNull()
        return pkg?.let { i.setPackage(it) }
    }

    /** Opens the app's own search page for [query] (the user taps a track if it doesn't start by itself). */
    fun searchPage(app: App, query: String): Intent? {
        val q = Uri.encode(query)
        val url = when (app.id) {
            "soundcloud" -> if (isLikes(query)) "https://soundcloud.com/you/likes" else "https://soundcloud.com/search?q=$q"
            "youtube_music" -> "https://music.youtube.com/search?q=$q"
            "spotify" -> "spotify:search:$q"
            "youtube" -> "https://www.youtube.com/results?search_query=$q"
            else -> return null
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(app.packageName)
    }

    /** "мої лайки", "вподобане", "my likes". */
    fun isLikes(query: String): Boolean {
        val q = query.lowercase()
        return listOf("лайк", "вподоба", "улюблен", "мої треки", "likes", "liked", "избранн").any { q.contains(it) }
    }

    /** Opens the app itself (to continue where the user left off). */
    fun launchIntent(context: Context, app: App): Intent? =
        context.packageManager.getLaunchIntentForPackage(app.packageName)
}
