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

/**
 * What Sofia can do on the phone when asked by voice: open an app by its name, list apps, go to the home
 * screen, go back, show recent apps, and "close" the current app.
 *
 * Android never lets one app force-stop another, so "close" means sending the current app to the
 * background (home screen), like the user would. Home/back/recents and opening apps while Sofia's screen
 * is in the background need the optional [SofiaAccessibilityService] that the user turns on themselves.
 */
class PhoneActions(private val context: Context) {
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
        val service = SofiaAccessibilityService.instance
        return when {
            service != null -> { service.startActivity(launch); "Opened ${match.label}." }
            appInForeground() -> { context.startActivity(launch); "Opened ${match.label}. " + NEEDS_ACCESSIBILITY_LATER }
            else -> "Can't open apps while Sofia is in the background. $ASK_ACCESSIBILITY"
        }
    }

    private fun global(action: Int, ok: String): String {
        val service = SofiaAccessibilityService.instance ?: return "Not possible yet. $ASK_ACCESSIBILITY"
        return if (service.performGlobalAction(action)) ok else "The phone refused this action."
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

        private const val ASK_ACCESSIBILITY =
            "Tell the user to turn on phone control: Sofia AI settings → Voice → Phone control → Turn on (Accessibility)."
        private const val NEEDS_ACCESSIBILITY_LATER =
            "(Phone control is off, so you can't close it or open other apps after this until the user turns it on in Sofia AI settings.)"

        /** Opens the system screen where the user can turn on Sofia's accessibility service. */
        fun openAccessibilitySettings(context: Context) {
            val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(i) }
        }

        /** The tools as (name, description, has "name" argument). Shared by both voice protocols. */
        val TOOLS = listOf(
            Triple(TOOL_OPEN_APP, "Open (launch) an app on the user's phone by its name. Pass the app name as it is likely shown on the phone, e.g. \"YouTube\", \"Telegram\", \"Камера\".", true),
            Triple(TOOL_LIST_APPS, "List the names of the apps installed on the user's phone.", false),
            Triple(TOOL_CLOSE_APP, "Close the app the user is in now (sends it to the background and shows the home screen).", false),
            Triple(TOOL_GO_HOME, "Go to the phone's home screen.", false),
            Triple(TOOL_GO_BACK, "Press the phone's Back button.", false),
            Triple(TOOL_RECENTS, "Show the recent apps screen.", false),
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
