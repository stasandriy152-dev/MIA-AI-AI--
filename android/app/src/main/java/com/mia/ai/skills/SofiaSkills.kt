package com.mia.ai.skills

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.provider.MediaStore
import android.view.KeyEvent
import com.mia.ai.AppContainer
import com.mia.ai.data.db.MemoryCategory
import com.mia.ai.data.db.ReminderRepeat
import com.mia.ai.phone.AppMatcher
import com.mia.ai.phone.ToolParam
import com.mia.ai.phone.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Sofia's everyday skills in voice calls: remembering things about the user, reminders (also repeating ones
 * like birthdays), a morning briefing with free weather, music control, reading and answering messages from
 * notifications. Tool results are short English notes for the voice model, which answers in Ukrainian.
 */
class SofiaSkills(private val c: AppContainer) {
    private val context: Context get() = c.appContext
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val weather by lazy { Weather(c.httpClient) }

    /** Read new chat messages aloud as they come (opt-in in settings). */
    var announceMessages: Boolean
        get() = prefs.getBoolean(KEY_ANNOUNCE, false)
        set(v) { prefs.edit().putBoolean(KEY_ANNOUNCE, v).apply() }

    /** The user's home town for the weather ("я живу в Києві"). */
    var homeCity: String
        get() = prefs.getString(KEY_CITY, "").orEmpty()
        set(v) { prefs.edit().putString(KEY_CITY, v.trim().take(60)).apply() }

    fun handles(name: String) = TOOLS.any { it.name == name }

    suspend fun execute(name: String, args: Map<String, String>): String = runCatching {
        when (name) {
            TOOL_REMEMBER -> remember(args["fact"].orEmpty(), args["category"])
            TOOL_FORGET -> forget(args["what"].orEmpty())
            TOOL_ADD_REMINDER -> addReminder(args["text"].orEmpty(), args["when"], args["minutes_from_now"], args["repeat"])
            TOOL_LIST_REMINDERS -> listReminders()
            TOOL_DELETE_REMINDER -> deleteReminder(args["what"].orEmpty())
            TOOL_BRIEFING -> briefing(args["place"])
            TOOL_WEATHER -> weatherFor(args["place"]) ?: "Weather service is not reachable right now."
            TOOL_SET_CITY -> { homeCity = args["city"].orEmpty(); "Saved: the user lives in $homeCity (used for the weather)." }
            TOOL_MEDIA -> media(args["action"].orEmpty(), args["app"])
            TOOL_PLAY_MUSIC -> playMusic(args["query"].orEmpty(), args["app"])
            TOOL_READ_NOTIFICATIONS -> readNotifications(args["app"])
            TOOL_REPLY -> reply(args["number"], args["text"].orEmpty())
            else -> "Unknown action $name."
        }
    }.getOrElse { "Failed: ${it.message}" }

    // ------------------------------------------------------------------ memory & reminders

    private suspend fun remember(fact: String, category: String?): String {
        if (fact.isBlank()) return "Nothing to remember."
        val id = c.memory.add(category ?: MemoryCategory.FACT, fact, importance = 4)
        return if (id == null) "Already remembered." else "Remembered: $fact"
    }

    private suspend fun forget(what: String): String {
        val all = c.memory.all()
        val hit = all.map { it to similarity(what, it.content) }.filter { it.second > 0.34 }.maxByOrNull { it.second }?.first
            ?: return "Nothing like \"$what\" in memory. Things you remember: " + all.take(15).joinToString("; ") { it.content }
        c.memory.delete(hit.id)
        return "Forgot: ${hit.content}"
    }

    private suspend fun addReminder(text: String, whenText: String?, minutes: String?, repeat: String?): String {
        if (text.isBlank()) return "No reminder text."
        val inMinutes = minutes?.trim()?.toDoubleOrNull()
        val at: Long = when {
            inMinutes != null && inMinutes > 0 -> System.currentTimeMillis() + (inMinutes * 60_000).toLong()
            !whenText.isNullOrBlank() -> parseTime(whenText) ?: return "Couldn't understand the time \"$whenText\". Use yyyy-MM-ddTHH:mm."
            else -> return "When should I remind? Ask the user for the time."
        }
        val rule = ReminderRepeat.normalize(repeat)
        // A yearly date (birthday) that already passed this year moves to the next one.
        val time = if (at <= System.currentTimeMillis()) ReminderRepeat.next(rule, at) ?: return "That time has already passed." else at
        if (!c.settings.current().remindersEnabled) return "Reminders are turned off in Sofia AI settings → Notifications."
        c.reminders.add(text, time, createdByMia = true, repeatRule = rule) ?: return "This reminder already exists."
        val repeatNote = if (rule == ReminderRepeat.NONE) "" else " (repeats $rule)"
        return "Reminder set for ${HUMAN.format(Date(time))}$repeatNote: $text. A notification will come at that time."
    }

    private suspend fun listReminders(): String {
        val list = c.reminders.pending()
        if (list.isEmpty()) return "No reminders scheduled."
        return "Scheduled reminders: " + list.take(15).joinToString("; ") { r ->
            "${HUMAN.format(Date(r.triggerAt))} — ${r.text}" + if (r.repeatRule != ReminderRepeat.NONE) " (${r.repeatRule})" else ""
        }
    }

    private suspend fun deleteReminder(what: String): String {
        val list = c.reminders.pending()
        val hit = list.map { it to similarity(what, it.text) }.filter { it.second > 0.3 }.maxByOrNull { it.second }?.first
            ?: return "No reminder like \"$what\". " + listReminders()
        c.reminders.delete(hit.id)
        return "Deleted the reminder: ${hit.text}"
    }

    // ------------------------------------------------------------------ briefing & weather

    private suspend fun weatherFor(place: String?): String? {
        val p = when {
            !place.isNullOrBlank() -> weather.findPlace(place) ?: return "No place called \"$place\" found."
            homeCity.isNotBlank() -> weather.findPlace(homeCity)
            else -> null
        } ?: weather.placeFromNetwork() ?: return null
        val note = if (place.isNullOrBlank() && homeCity.isBlank()) " (Place guessed from the internet connection; if it's wrong, ask the user where they live and call set_home_city.)" else ""
        return weather.forecast(p)?.plus(note)
    }

    /** Facts for "Соню, що сьогодні?" and the morning greeting. */
    suspend fun briefingFacts(place: String? = null): String = buildString {
        appendLine("Now: ${SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())}.")
        weatherFor(place)?.let { appendLine(it) } ?: appendLine("Weather: not available (no internet).")
        nextAlarm()?.let { appendLine(it) }
        val now = System.currentTimeMillis()
        val soon = c.reminders.pending().filter { it.triggerAt in now..(now + 36 * 3_600_000L) }
        if (soon.isEmpty()) appendLine("No reminders today.")
        else appendLine("Reminders: " + soon.joinToString("; ") { "${TIME.format(Date(it.triggerAt))} ${it.text}" })
        val dates = c.reminders.pending().filter { it.repeatRule == ReminderRepeat.YEARLY && it.triggerAt in now..(now + 7 * 86_400_000L) }
        if (dates.isNotEmpty()) appendLine("Important dates this week: " + dates.joinToString("; ") { "${HUMAN.format(Date(it.triggerAt))} ${it.text}" })
        val unread = SofiaNotificationListener.recent().count { it.reply != null }
        if (unread > 0) appendLine("Unread chat messages: $unread (read_notifications to read them).")
    }.trim()

    private suspend fun briefing(place: String?): String =
        briefingFacts(place) + "\nTell it as a short friendly morning summary (weather and what to wear, alarm, reminders, dates), 3–5 sentences."

    private fun nextAlarm(): String? {
        val am = context.getSystemService(AlarmManager::class.java) ?: return null
        val next = am.nextAlarmClock ?: return "No alarm is set."
        return "Next alarm: ${HUMAN.format(Date(next.triggerTime))}."
    }

    // ------------------------------------------------------------------ music

    /** The music app the user prefers (set when they name one: "увімкни в саундклауді"). */
    var musicApp: String
        get() = prefs.getString(KEY_MUSIC_APP, "").orEmpty()
        set(v) { prefs.edit().putString(KEY_MUSIC_APP, v).apply() }

    private suspend fun media(action: String, appName: String?): String = withContext(Dispatchers.Main) {
        val am = context.getSystemService(AudioManager::class.java) ?: return@withContext "Audio is not available."
        fun key(code: Int) {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        // With notification access Sofia talks to the player itself (the exact app), else media keys go to the last one.
        val player = MusicPlayer.controller(context, MusicPlayer.byName(appName))
        val who = player?.let { " in ${MusicPlayer.label(context, it.packageName)}" }.orEmpty()
        val t = player?.transportControls
        when (action.lowercase().trim()) {
            "play", "resume" -> {
                if (t != null) t.play() else if (!resumeApp(appName)) key(KeyEvent.KEYCODE_MEDIA_PLAY)
                c.phone.markLaunched(); "Music resumed$who."
            }
            "pause", "stop" -> { if (t != null) t.pause() else key(KeyEvent.KEYCODE_MEDIA_PAUSE); "Music paused$who." }
            "next" -> { if (t != null) t.skipToNext() else key(KeyEvent.KEYCODE_MEDIA_NEXT); c.phone.markLaunched(); "Next track$who." }
            "previous", "prev", "back" -> { if (t != null) t.skipToPrevious() else key(KeyEvent.KEYCODE_MEDIA_PREVIOUS); c.phone.markLaunched(); "Previous track$who." }
            "volume_up", "louder" -> { repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0) }; volumeNote(am) }
            "volume_down", "quieter" -> { repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0) }; volumeNote(am) }
            "mute" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0); "Music muted." }
            "unmute" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); volumeNote(am) }
            else -> "Unknown music action \"$action\"."
        }
    }

    /** "Увімкни саундклауд": opens the named app and presses play so it continues where the user left off. */
    private fun resumeApp(appName: String?): Boolean {
        val app = MusicPlayer.byName(appName) ?: return false
        if (!MusicPlayer.installed(context, app)) return false
        val launch = MusicPlayer.launchIntent(context, app) ?: return false
        c.phone.launch(launch)
        c.appScope.launch {
            kotlinx.coroutines.delay(2500)
            val am = context.getSystemService(AudioManager::class.java) ?: return@launch
            MusicPlayer.controller(context, app)?.transportControls?.play() ?: run {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
            }
        }
        return true
    }

    private fun volumeNote(am: AudioManager): String {
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return "Music volume is now ${am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max}%."
    }

    private fun playMusic(query: String, appName: String?): String {
        val named = MusicPlayer.byName(appName) ?: MusicPlayer.byName(query)?.takeIf { appName.isNullOrBlank() && query.trim().length < 20 }
        if (named != null) musicApp = named.id
        val app = named ?: MusicPlayer.byId(musicApp)
        if (app != null && !MusicPlayer.installed(context, app)) return "${app.label} is not installed on this phone. Offer YouTube instead."
        // Only the app's name ("увімкни саундклауд"): continue what was playing there.
        val q = if (named != null && MusicPlayer.byName(query) == named) "" else query.trim()
        if (q.isBlank()) return if (app != null && resumeApp(app.id)) "Opened ${app.label} and pressed play." else playLast()

        if (app != null) {
            // 1) The player is already running: ask it to search and play (no taps needed).
            if (MusicPlayer.playFromSession(context, app, q)) { c.phone.markLaunched(); return "Playing \"$q\" in ${app.label}." }
            // 2) The app accepts "play from search".
            MusicPlayer.searchIntent(context, app, q)?.let { i ->
                val r = c.phone.launch(i, "Playing \"$q\" in ${app.label}.")
                if (!r.startsWith("No app")) return r
            }
            // 3) Its own search page: then press play after it opens, or the user taps the track.
            MusicPlayer.searchPage(app, q)?.let { i ->
                val r = c.phone.launch(i, "Opened \"$q\" in ${app.label}. If it doesn't start by itself, the user taps the first track.")
                if (!r.startsWith("No app")) {
                    c.appScope.launch {
                        kotlinx.coroutines.delay(3500)
                        if (MusicPlayer.playFromSession(context, app, q)) c.phone.markLaunched()
                    }
                    return r
                }
            }
        }
        MusicPlayer.searchIntent(context, null, q)?.let { i ->
            val r = c.phone.launch(i, "Playing \"$q\".")
            if (!r.startsWith("No app")) return r
        }
        // Fallback: YouTube search for the song.
        val yt = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/results?search_query=" + android.net.Uri.encode(q)))
        return c.phone.launch(yt, "Opened \"$q\" on YouTube: the user taps the song.")
    }

    private fun playLast(): String {
        val am = context.getSystemService(AudioManager::class.java) ?: return "Audio is not available."
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        c.phone.markLaunched()
        return "Music resumed in the last player."
    }

    // ------------------------------------------------------------------ notifications

    private fun readNotifications(app: String?): String {
        if (!SofiaNotificationListener.isEnabled(context)) return NEED_NOTIFICATION_ACCESS
        var list = SofiaNotificationListener.recent()
        if (!app.isNullOrBlank()) list = list.filter { AppMatcher.score(app, it.app) >= 50 }
        if (list.isEmpty()) return if (app.isNullOrBlank()) "No new notifications." else "No notifications from $app."
        return "Notifications (newest first; numbers are for reply_to_message): " +
            list.take(10).mapIndexed { i, n ->
                val ago = ((System.currentTimeMillis() - n.time) / 60_000).coerceAtLeast(0)
                "#${i + 1} ${n.app}, from ${n.title}, $ago min ago: ${n.text}" + if (n.reply != null) " [can reply]" else ""
            }.joinToString("; ")
    }

    private fun reply(number: String?, text: String): String {
        if (!SofiaNotificationListener.isEnabled(context)) return NEED_NOTIFICATION_ACCESS
        if (text.isBlank()) return "No reply text."
        val list = SofiaNotificationListener.recent().take(10)
        val n = number?.trim()?.trimStart('#')?.toIntOrNull()?.let { list.getOrNull(it - 1) }
            ?: number?.let { who -> list.filter { it.reply != null }.maxByOrNull { similarity(who, it.title) }?.takeIf { similarity(who, it.title) > 0.3 } }
            ?: return "Which message? Call read_notifications first and pass its number."
        if (n.reply == null) return "${n.app} doesn't allow answering from a notification. Offer to open the app instead."
        return if (SofiaNotificationListener.reply(context, n, text)) "Sent to ${n.title} in ${n.app}: \"$text\"."
        else "Couldn't send: the message is gone. Offer to open ${n.app}."
    }

    /** A new chat message arrived (from the notification listener). */
    fun onNewMessage(n: SeenNotification) {
        if (!announceMessages || c.live.state.value.inCall) return
        if (com.mia.ai.assistant.WakeWordService.isAsleep(context)) return
        val am = context.getSystemService(AudioManager::class.java)
        if (am != null && am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        if (SystemClock.elapsedRealtime() - lastAnnounceAt < 4000) return
        lastAnnounceAt = SystemClock.elapsedRealtime()
        val text = "${n.title} пише в ${n.app}: ${n.text.take(200)}"
        c.appScope.launch(Dispatchers.Main) { c.tts.speak(text) }
    }

    @Volatile private var lastAnnounceAt = 0L

    companion object {
        private const val PREFS = "sofia_skills"
        private const val KEY_ANNOUNCE = "announce_messages"
        private const val KEY_CITY = "home_city"
        private const val KEY_MUSIC_APP = "music_app"
        private val HUMAN get() = SimpleDateFormat("EEE d MMM HH:mm", Locale.ENGLISH)
        private val TIME get() = SimpleDateFormat("HH:mm", Locale.ENGLISH)

        const val TOOL_REMEMBER = "remember"
        const val TOOL_FORGET = "forget"
        const val TOOL_ADD_REMINDER = "add_reminder"
        const val TOOL_LIST_REMINDERS = "list_reminders"
        const val TOOL_DELETE_REMINDER = "delete_reminder"
        const val TOOL_BRIEFING = "daily_briefing"
        const val TOOL_WEATHER = "get_weather"
        const val TOOL_SET_CITY = "set_home_city"
        const val TOOL_MEDIA = "music_control"
        const val TOOL_PLAY_MUSIC = "play_music"
        const val TOOL_READ_NOTIFICATIONS = "read_notifications"
        const val TOOL_REPLY = "reply_to_message"
        const val TOOL_CAMERA = "look_through_camera"

        /** Tools that never put another app on the screen (the voice call goes on). */
        val STAY = setOf(TOOL_REMEMBER, TOOL_FORGET, TOOL_ADD_REMINDER, TOOL_LIST_REMINDERS, TOOL_DELETE_REMINDER,
            TOOL_BRIEFING, TOOL_WEATHER, TOOL_SET_CITY, TOOL_READ_NOTIFICATIONS, TOOL_REPLY, TOOL_CAMERA)

        private const val NEED_NOTIFICATION_ACCESS =
            "No access to notifications yet. Tell the user: Sofia AI settings → Voice → Messages → Allow access to notifications."

        private val PLACE = ToolParam("place", "string", "City or place, only if the user named one", required = false)

        val TOOLS = listOf(
            ToolSpec(TOOL_REMEMBER, "Save something about the user to your long-term memory when they ask you to remember it, or tell you an important fact, preference or date (birthdays, favourite things, names of people close to them).", listOf(
                ToolParam("fact", "string", "The fact in one short sentence, e.g. \"Мамин день народження 14 березня\""),
                ToolParam("category", "string", "One of: preference, fact, person, plan, interest", required = false))),
            ToolSpec(TOOL_FORGET, "Delete something from your memory when the user asks you to forget it.", listOf(ToolParam("what", "string", "What to forget"))),
            ToolSpec(TOOL_ADD_REMINDER, "Schedule a reminder (a notification at that time). For birthdays and anniversaries use repeat=yearly and remind in the morning (09:00) of that day.", listOf(
                ToolParam("text", "string", "What to remind about, in Ukrainian"),
                ToolParam("when", "string", "Local date and time yyyy-MM-ddTHH:mm", required = false),
                ToolParam("minutes_from_now", "integer", "Instead of when: in how many minutes (\"через 20 хвилин\")", required = false),
                ToolParam("repeat", "string", "none, daily, weekly, monthly or yearly", required = false))),
            ToolSpec(TOOL_LIST_REMINDERS, "List the scheduled reminders."),
            ToolSpec(TOOL_DELETE_REMINDER, "Delete a scheduled reminder.", listOf(ToolParam("what", "string", "Which reminder (its words)"))),
            ToolSpec(TOOL_BRIEFING, "Morning briefing: date, weather, next alarm, today's reminders, upcoming dates, unread messages. Use for \"що сьогодні?\", \"як мій день?\", \"доброго ранку, що там?\".", listOf(PLACE)),
            ToolSpec(TOOL_WEATHER, "Current weather and forecast for today and tomorrow.", listOf(PLACE)),
            ToolSpec(TOOL_SET_CITY, "Save the user's home city for the weather when they tell you where they live.", listOf(ToolParam("city", "string", "City"))),
            ToolSpec(TOOL_MEDIA, "Control the music or video playing on the phone (SoundCloud, Spotify, YouTube Music...).", listOf(
                ToolParam("action", "string", "play, pause, next, previous, volume_up, volume_down, mute or unmute"),
                ToolParam("app", "string", "Music app if the user named it, e.g. \"soundcloud\"", required = false))),
            ToolSpec(TOOL_PLAY_MUSIC, "Play a song, artist, playlist or genre in a music app: SoundCloud, Spotify, YouTube Music, YouTube. If the user names no app, the app they used last is taken. With app only and no song (\"увімкни саундклауд\"), it continues what was playing there. \"мої лайки\" on SoundCloud opens their likes.", listOf(
                ToolParam("query", "string", "What to play, e.g. \"Океан Ельзи\", \"спокійна музика\", \"мої лайки\"; empty to continue", required = false),
                ToolParam("app", "string", "soundcloud, spotify, youtube_music or youtube, if the user named one", required = false))),
            ToolSpec(TOOL_READ_NOTIFICATIONS, "Read the user's recent notifications and chat messages (Telegram, Viber, WhatsApp, SMS...).", listOf(
                ToolParam("app", "string", "Only from this app, if the user said", required = false))),
            ToolSpec(TOOL_REPLY, "Answer a chat message through its notification. ALWAYS first say the exact text you will send and who gets it, and call this only after the user clearly confirms (\"так\", \"відправ\").", listOf(
                ToolParam("number", "string", "Number of the notification from read_notifications (or the sender's name)"),
                ToolParam("text", "string", "Exact reply text"))),
            ToolSpec(TOOL_CAMERA, "Turn the phone camera on (on=true) to see what the user shows you, or off. Use for \"що ти бачиш?\", \"подивись\", \"що це?\". After it's on you receive pictures: describe what you see.", listOf(
                ToolParam("on", "boolean", "true = turn on, false = turn off"),
                ToolParam("front", "boolean", "true = selfie camera (to see the user)", required = false))),
        )

        /** Word overlap 0..1, tolerant to Ukrainian endings (first 4 letters of each word). */
        fun similarity(a: String, b: String): Double {
            fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.map { it.take(4) }.toSet()
            val wa = words(a); val wb = words(b)
            if (wa.isEmpty() || wb.isEmpty()) return 0.0
            return wa.intersect(wb).size.toDouble() / wa.size
        }

        /** "2026-12-07T09:00", "2026-12-07 09:00" or "2026-12-07" (then 09:00). */
        fun parseTime(text: String): Long? {
            val t = text.trim().replace(' ', 'T')
            val ldt = runCatching { LocalDateTime.parse(t.take(16)) }.getOrNull()
                ?: runCatching { java.time.LocalDate.parse(t.take(10)).atTime(9, 0) }.getOrNull()
                ?: return null
            return ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
    }
}
