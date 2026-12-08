package com.mia.ai.phone

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer

/** An app the user can launch from the home screen. */
data class AppEntry(val label: String, val packageName: String)

/** One argument of a voice tool. [type] is "string" or "integer". */
data class ToolParam(val name: String, val type: String, val description: String, val required: Boolean = true)

/** A phone action the voice model may call. */
data class ToolSpec(val name: String, val description: String, val params: List<ToolParam> = emptyList())

/**
 * What Sofia can do on the phone when asked by voice: open an app by its name, list apps, go to the home
 * screen, go back, show recent apps, and "close" the current app.
 *
 * Android never lets one app force-stop another, so "close" means sending the current app to the
 * background (home screen), like the user would. Home/back/recents and opening apps while Sofia's screen
 * is in the background need the optional [SofiaAccessibilityService] that the user turns on themselves.
 */
class PhoneActions(private val context: Context) {
    /** When an action last put another app (or a phone call) on the screen, by SystemClock.elapsedRealtime. */
    @Volatile var lastLaunchAt = 0L
        private set

    private var cache: List<AppEntry> = emptyList()
    private var cacheAt = 0L

    fun installedApps(): List<AppEntry> {
        val now = System.currentTimeMillis()
        if (cache.isNotEmpty() && now - cacheAt < 60_000) return cache
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) }.getOrDefault(emptyList())
            .mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                AppEntry(ri.loadLabel(pm).toString().trim(), pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
        cache = list
        cacheAt = now
        return list
    }

    /** Runs a tool call from the voice model and returns a short result for it (in English). */
    suspend fun execute(name: String, args: Map<String, String>): String = withContext(Dispatchers.Main) {
        runCatching {
            when (name) {
                TOOL_OPEN_APP -> openApp(args["name"].orEmpty())
                TOOL_LIST_APPS -> "Installed apps: " + installedApps().joinToString(", ") { it.label }.take(3000)
                TOOL_GO_HOME, TOOL_CLOSE_APP -> global(AccessibilityService.GLOBAL_ACTION_HOME,
                    if (name == TOOL_CLOSE_APP) "The current app was closed (sent to the background, home screen is shown). Android does not allow force-stopping other apps."
                    else "Home screen is shown.")
                TOOL_GO_BACK -> global(AccessibilityService.GLOBAL_ACTION_BACK, "Went back.")
                TOOL_RECENTS -> global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recent apps are shown; the user can swipe an app away to close it.")
                TOOL_CALL -> comms.call(args["contact"].orEmpty(), args["app"], args["video"].toBool())
                    .also { if (it.startsWith("Calling")) markLaunched() }
                TOOL_SMS -> comms.message(args["contact"].orEmpty(), args["text"].orEmpty(), args["app"])
                TOOL_ALARM -> launch(alarmIntent(num(args["hour"]), num(args["minute"]) ?: 0, args["label"]),
                    "Alarm set for ${num(args["hour"])}:${(num(args["minute"]) ?: 0).toString().padStart(2, '0')}.")
                TOOL_TIMER -> launch(timerIntent(num(args["seconds"]), args["label"]),
                    "Timer started for ${num(args["seconds"])} seconds.")
                TOOL_SEARCH -> launch(
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com/search?q=" + android.net.Uri.encode(args["query"].orEmpty()))),
                    "Opened a web search for \"${args["query"]}\" on the screen.")
                TOOL_NAVIGATE -> launch(
                    Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=" + android.net.Uri.encode(args["destination"].orEmpty()))),
                    "Started navigation to ${args["destination"]}.")
                else -> "Unknown action $name."
            }
        }.getOrElse { "Failed: ${it.message}" }
    }

    private fun openApp(query: String): String {
        if (query.isBlank()) return "No app name given."
        val apps = installedApps()
        val match = AppMatcher.best(query, apps)
            ?: return "No app called \"$query\" found. Some installed apps: " +
                AppMatcher.suggestions(query, apps).joinToString(", ") { it.label }.ifEmpty { "(none)" } +
                ". Ask the user which one, or call list_apps."
        val launch = context.packageManager.getLaunchIntentForPackage(match.packageName)
            ?: return "${match.label} can't be opened."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return launch(launch, "Opened ${match.label}.")
    }

    private val comms by lazy { PhoneComms(context) { intent, ok -> launch(intent, ok) } }

    private fun String?.toBool() = this?.trim()?.lowercase() in setOf("true", "yes", "1", "так")

    private fun num(v: String?): Int? = v?.trim()?.toDoubleOrNull()?.toInt()

    /** Starts an activity: through phone control if on (works from the background), else only in the foreground. */
    fun launch(intent: Intent, ok: String = "Done."): String {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val service = SofiaAccessibilityService.instance
        return try {
            when {
                service != null -> { service.startActivity(intent); markLaunched(); ok }
                appInForeground() -> { context.startActivity(intent); markLaunched(); "$ok $NEEDS_ACCESSIBILITY_LATER" }
                else -> {
                    com.mia.ai.assistant.WakeWordService.notifyPhoneControlOff(context)
                    "Can't do this while Sofia is in the background. " +
                        if (SofiaAccessibilityService.enabledInSettings(context)) ACCESSIBILITY_STOPPED else ASK_ACCESSIBILITY
                }
            }
        } catch (e: android.content.ActivityNotFoundException) {
            "No app on this phone can do that."
        }
    }

    /** Another app (or a phone call, or music) now takes over: the voice call hands off and ends. */
    fun markLaunched() { lastLaunchAt = android.os.SystemClock.elapsedRealtime() }

    private fun alarmIntent(hour: Int?, minute: Int, label: String?) =
        Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
            if (hour != null) putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            if (!label.isNullOrBlank()) putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
            putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, hour != null)
        }

    private fun timerIntent(seconds: Int?, label: String?) =
        Intent(android.provider.AlarmClock.ACTION_SET_TIMER).apply {
            if (seconds != null) putExtra(android.provider.AlarmClock.EXTRA_LENGTH, seconds.coerceIn(1, 86_400))
            if (!label.isNullOrBlank()) putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
            putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, seconds != null)
        }

    private suspend fun global(action: Int, ok: String): String {
        val service = SofiaAccessibilityService.instance
        if (service == null) {
            // Without phone control the home screen can still be shown while Sofia herself is on screen
            // (and on some phones from the background too, so it is always tried).
            val home = action == AccessibilityService.GLOBAL_ACTION_HOME && SofiaAccessibilityService.homeWithoutService(context)
            if (home && appInForeground()) return "$ok $NEEDS_ACCESSIBILITY_LATER"
            com.mia.ai.assistant.WakeWordService.notifyPhoneControlOff(context)
            return if (SofiaAccessibilityService.enabledInSettings(context)) "Maybe not done. $ACCESSIBILITY_STOPPED"
            else "Not possible yet. $ASK_ACCESSIBILITY"
        }
        // Some phones ignore the first request right after an app opened: try once more.
        return if (service.performGlobalAction(action) || run { kotlinx.coroutines.delay(250); service.performGlobalAction(action) }) ok
        else "The phone refused this action."
    }

    private fun appInForeground() =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    companion object {
        const val TOOL_OPEN_APP = "open_app"
        const val TOOL_LIST_APPS = "list_apps"
        const val TOOL_GO_HOME = "go_home"
        const val TOOL_GO_BACK = "go_back"
        const val TOOL_CLOSE_APP = "close_app"
        const val TOOL_RECENTS = "show_recent_apps"
        const val TOOL_CALL = "call_contact"
        const val TOOL_SMS = "send_message"
        const val TOOL_ALARM = "set_alarm"
        const val TOOL_TIMER = "set_timer"
        const val TOOL_SEARCH = "web_search"
        const val TOOL_NAVIGATE = "navigate_to"
        /** Handled by the call itself: ends the voice conversation. */
        const val TOOL_END_CALL = "end_conversation"
        const val TOOL_SLEEP = "sleep_mode"

        private const val ASK_ACCESSIBILITY =
            "Tell the user to turn on phone control: Sofia AI settings → Voice → Phone control → Turn on (Accessibility)."
        private const val ACCESSIBILITY_STOPPED =
            "Phone control is switched on, but Android has stopped it. Tell the user to open Accessibility settings, " +
                "switch \"Sofia AI\" off and on again (Sofia AI settings → Voice → Phone control)."
        private const val NEEDS_ACCESSIBILITY_LATER =
            "(Phone control is off, so you can't close it or open other apps after this until the user turns it on in Sofia AI settings.)"

        /** Opens the system screen where the user can turn on Sofia's accessibility service. */
        fun openAccessibilitySettings(context: Context) {
            val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(i) }
        }

        private val NAME = ToolParam("name", "string", "App name")
        private val CONTACT = ToolParam("contact", "string", "Contact name as the user said it (e.g. \"мама\", \"Олег\", \"Сашко\"), without the app name, or a phone number")
        private val APP = ToolParam("app", "string", "Where: \"phone\" (normal call / SMS, default), \"telegram\", \"viber\" or \"whatsapp\"", required = false)

        /** Phone actions offered to the voice model (both Gemini Live and OpenAI Realtime), plus Sofia's skills. */
        val TOOLS: List<ToolSpec> get() = PHONE_TOOLS + com.mia.ai.skills.SofiaSkills.TOOLS + com.mia.ai.courier.CourierTools.TOOLS

        private val PHONE_TOOLS = listOf(
            ToolSpec(TOOL_OPEN_APP, "Open (launch) an app on the user's phone by its name. Pass the app name as it is likely shown on the phone, e.g. \"YouTube\", \"Telegram\", \"Камера\".", listOf(NAME)),
            ToolSpec(TOOL_LIST_APPS, "List the names of the apps installed on the user's phone."),
            ToolSpec(TOOL_CLOSE_APP, "Close the app the user is in now (sends it to the background and shows the home screen)."),
            ToolSpec(TOOL_GO_HOME, "Go to the phone's home screen."),
            ToolSpec(TOOL_GO_BACK, "Press the phone's Back button."),
            ToolSpec(TOOL_RECENTS, "Show the recent apps screen."),
            ToolSpec(TOOL_CALL, "Call a contact from the user's address book (or a number): a normal phone call, or a call in Telegram / Viber / WhatsApp when the user names the app (\"подзвони в телеграмі Сашку\" → contact \"Сашку\", app \"telegram\"). Only when the user clearly asks to call someone; if several contacts match, ask which one.",
                listOf(CONTACT, APP, ToolParam("video", "boolean", "true for a video call (only in a messenger)", required = false))),
            ToolSpec(TOOL_SMS, "Send a message to a contact: an SMS, or a message in Telegram / Viber / WhatsApp when the user names the app (\"напиши Сашку в телеграм, що я їду\"). It is SENT right away, so ALWAYS first say who gets it and the exact text, and call this only after the user clearly confirms (\"так\", \"відправ\").",
                listOf(CONTACT, ToolParam("text", "string", "Message text, exactly as confirmed"), APP)),
            ToolSpec(TOOL_ALARM, "Set an alarm in the clock app.", listOf(
                ToolParam("hour", "integer", "Hour 0-23"), ToolParam("minute", "integer", "Minute 0-59", required = false),
                ToolParam("label", "string", "Optional label", required = false))),
            ToolSpec(TOOL_TIMER, "Start a countdown timer.", listOf(
                ToolParam("seconds", "integer", "Length in seconds"), ToolParam("label", "string", "Optional label", required = false))),
            ToolSpec(TOOL_SEARCH, "Open a Google search on the phone's screen (for things the user wants to see, like news, weather, prices).", listOf(ToolParam("query", "string", "Search query"))),
            ToolSpec(TOOL_NAVIGATE, "Start navigation in the maps app to a place or address.", listOf(ToolParam("destination", "string", "Place or address"))),
            ToolSpec(TOOL_END_CALL, "End this voice conversation when the user says goodbye (say a short goodbye first), or right away without a word when they tell you to be quiet (\"помовч\", \"замовкни\", \"тихо\")."),
            ToolSpec(TOOL_SLEEP, "Sleep mode: end the conversation and stop reacting to your name until the user says \"Соню, прокинься\". Use when the user says \"спи\", \"не слухай мене\", \"не турбуй\", \"відпочинь\". Say one short line first, e.g. \"Добре, сплю. Скажи «Соню, прокинься»\"."),
        )
    }
}

/** Finds the app the user meant, across Ukrainian/Russian/English spellings ("ютуб" → YouTube). */
object AppMatcher {
    private val ALIASES = mapOf(
        "ютуб" to "youtube", "ютюб" to "youtube", "телеграм" to "telegram", "телега" to "telegram",
        "інстаграм" to "instagram", "инстаграм" to "instagram", "інста" to "instagram", "тікток" to "tiktok", "тикток" to "tiktok",
        "вайбер" to "viber", "вотсап" to "whatsapp", "ватсап" to "whatsapp", "фейсбук" to "facebook", "хром" to "chrome",
        "гугл" to "google", "мапи" to "maps", "карти" to "maps", "карты" to "maps", "камера" to "camera", "галерея" to "gallery",
        "фото" to "photos", "налаштування" to "settings", "настройки" to "settings", "калькулятор" to "calculator",
        "годинник" to "clock", "часы" to "clock", "будильник" to "clock", "календар" to "calendar", "календарь" to "calendar",
        "музика" to "music", "музыка" to "music", "спотіфай" to "spotify", "спотифай" to "spotify", "нетфлікс" to "netflix",
        "плей маркет" to "play store", "плеймаркет" to "play store", "маркет" to "play store", "пошта" to "gmail", "почта" to "gmail",
        "джимейл" to "gmail", "контакти" to "contacts", "телефон" to "phone", "дзвінки" to "phone", "повідомлення" to "messages",
        "смс" to "messages", "нотатки" to "notes", "заметки" to "notes", "файли" to "files", "файлы" to "files",
        "дія" to "diia", "монобанк" to "monobank", "моно" to "monobank", "приват" to "privat24", "приватбанк" to "privat24",
        "розетка" to "rozetka", "олх" to "olx", "болт" to "bolt", "убер" to "uber", "uklon" to "uklon", "уклон" to "uklon",
    )
    private val TRANSLIT = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "h", 'ґ' to "g", 'д' to "d", 'е' to "e", 'є' to "ye", 'ж' to "zh", 'з' to "z",
        'и' to "y", 'і' to "i", 'ї' to "yi", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
        'ь' to "", 'ю' to "yu", 'я' to "ya", 'ы' to "y", 'э' to "e", 'ё' to "yo", 'ъ' to "",
    )

    fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun translit(s: String) = buildString { s.forEach { append(TRANSLIT[it] ?: it.toString()) } }

    private fun variants(query: String): List<String> {
        val q = query.lowercase().trim()
        val out = mutableListOf(normalize(q))
        ALIASES[q]?.let { out += normalize(it) }
        ALIASES.entries.firstOrNull { q.contains(it.key) }?.let { out += normalize(it.value) }
        out += normalize(translit(q)).replace("kh", "h")
        out += normalize(translit(q))
        return out.filter { it.isNotEmpty() }.distinct()
    }

    fun score(query: String, label: String): Int {
        val l = normalize(label)
        val lt = normalize(translit(label.lowercase()))
        if (l.isEmpty()) return 0
        var best = 0
        for (v in variants(query)) {
            for (cand in listOf(l, lt)) {
                best = maxOf(best, when {
                    cand == v -> 100
                    cand.startsWith(v) && v.length >= 3 -> 80
                    v.startsWith(cand) && cand.length >= 4 -> 70
                    cand.contains(v) && v.length >= 3 -> 60
                    v.length >= 4 && distance(cand, v) <= maxOf(1, v.length / 4) -> 50
                    else -> 0
                })
            }
        }
        return best
    }

    fun best(query: String, apps: List<AppEntry>): AppEntry? =
        apps.map { it to score(query, it.label) }.filter { it.second >= 50 }
            .maxWithOrNull(compareBy<Pair<AppEntry, Int>> { it.second }.thenBy { -it.first.label.length })?.first

    fun suggestions(query: String, apps: List<AppEntry>): List<AppEntry> {
        val q = normalize(query).take(2)
        return apps.filter { q.isNotEmpty() && normalize(it.label).startsWith(q) }.take(8).ifEmpty { apps.take(12) }
    }

    private fun distance(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
