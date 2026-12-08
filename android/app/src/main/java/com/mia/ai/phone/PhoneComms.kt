package com.mia.ai.phone

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

/**
 * Calls and messages by voice: a normal phone call / SMS, or a call / message in Telegram, Viber or WhatsApp.
 *
 * Contacts are read only to find the person the user named; nothing leaves the phone. Messengers that sync
 * contacts (Telegram, WhatsApp, Viber) add their own "call" / "message" rows to the address book: opening such a
 * row starts the call or opens the chat right in that app. Without a row the chat is opened by the phone number,
 * and the call / Send button is pressed through phone control ([SofiaAccessibilityService]).
 */
class PhoneComms(private val context: Context, private val launch: (Intent, String) -> String) {

    /** One person in the address book (all their numbers and messenger rows). */
    internal data class Person(val name: String, val numbers: List<String>, val rows: List<MessengerRow>)

    /** A messenger's own address-book row for a person, e.g. Telegram's "Voice call +380...". */
    internal data class MessengerRow(val id: Long, val mime: String)

    /** What a messenger's address-book row does. */
    internal enum class RowKind { CALL, VIDEO, MESSAGE, OTHER }

    /** Messengers Sofia can call / write in. [key] is the word in their address-book row types. */
    enum class Messenger(val id: String, val label: String, val key: String, val packages: List<String>) {
        TELEGRAM("telegram", "Telegram", "telegram", listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus")),
        VIBER("viber", "Viber", "viber", listOf("com.viber.voip")),
        WHATSAPP("whatsapp", "WhatsApp", "whatsapp", listOf("com.whatsapp", "com.whatsapp.w4b"));

        companion object {
            /** "telegram", "Телеграм", "в телеграмі", "вайбер", "ватсап"... → the messenger; "phone"/"sms"/empty → null. */
            fun of(app: String?): Messenger? {
                val words = com.mia.ai.courier.CourierControl.norm(app.orEmpty()).split(' ').filter { it.isNotEmpty() }
                fun any(vararg keys: String) = words.any { w -> w == "тг" && "тг" in keys || w == "tg" && "tg" in keys || keys.any { it.length > 2 && w.startsWith(com.mia.ai.courier.CourierControl.norm(it)) } }
                return when {
                    any("telegram", "телеграм", "телег", "тг", "tg") -> TELEGRAM
                    any("viber", "вайбер", "вибер") -> VIBER
                    any("whatsapp", "вотсап", "ватсап", "вацап", "воцап", "whats") -> WHATSAPP
                    else -> null
                }
            }
        }
    }

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Asks for missing permissions on the screen (a system "Allow" dialog) and returns a note for the voice model. */
    private fun ask(vararg perms: String): String {
        val missing = perms.filterNot { has(it) }
        val shown = PermissionActivity.request(context, missing.toTypedArray())
        return if (shown) "Sofia has no permission for this yet. An Allow dialog is now on the screen: tell the user to tap «Дозволити», then ask again."
        else ASK_PERMISSIONS
    }

    // ------------------------------------------------------------------ calls

    suspend fun call(who: String, app: String?, video: Boolean): String {
        val messenger = Messenger.of(app) ?: Messenger.of(who)
        val name = stripAppWords(who)
        if (!has(Manifest.permission.CALL_PHONE) || !has(Manifest.permission.READ_CONTACTS) && !looksLikeNumber(name)) {
            return ask(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        }
        val person = when (val r = resolve(name, messenger)) {
            is Resolved.One -> r.person
            is Resolved.Many -> return "Several contacts match: ${r.names.joinToString(", ")}. Ask the user which one."
            null -> return notFound(name)
        }
        if (messenger == null) return phoneCall(person)
        return messengerCall(person, messenger, video)
    }

    private fun phoneCall(p: Person): String {
        val number = p.numbers.firstOrNull() ?: return "${p.name} has no phone number."
        val tm = context.getSystemService(TelecomManager::class.java) ?: return "Calls are not available on this device."
        return try {
            tm.placeCall(Uri.fromParts("tel", number, null), null)
            "Calling ${p.name}."
        } catch (e: SecurityException) {
            ask(Manifest.permission.CALL_PHONE)
        } catch (e: Exception) {
            // Some phones refuse placeCall from the background: the dialer intent still works.
            launch(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)), "Calling ${p.name}.")
        }
    }

    private suspend fun messengerCall(p: Person, m: Messenger, video: Boolean): String {
        val pkg = installed(m) ?: return "${m.label} is not installed on this phone."
        val kind = if (video) RowKind.VIDEO else RowKind.CALL
        val row = p.rows.firstOrNull { it.mime.contains(m.key) && kindOf(it.mime) == kind }
        val what = if (video) "video call" else "call"
        if (row != null) {
            val r = launch(rowIntent(row, pkg), "Calling ${p.name} in ${m.label}.")
            if (!r.startsWith("Calling")) return r
            // Some versions ask "Call X?" first: press its Call button (the user asked for the call).
            delay(1800)
            ScreenActions.press(pkg, CONFIRM_CALL_WORDS, onlyDialog = true)
            return r
        }
        // No row in the address book (contact sync off in the messenger): open the chat by number, press Call.
        val number = p.numbers.firstOrNull()
            ?: return "${p.name} has no phone number and no ${m.label} entry in the address book, so Sofia can't find them in ${m.label}."
        val opened = launch(chatIntent(m, pkg, number), "Opened")
        if (!opened.startsWith("Opened")) return opened
        if (SofiaAccessibilityService.instance == null) return "Opened the ${m.label} chat with ${p.name}; phone control is off, so the user has to tap Call."
        val pressed = ScreenActions.pressWhenShown(pkg, if (video) VIDEO_CALL_WORDS else CALL_WORDS, timeoutMs = 6000, exact = true, topOnly = true)
        if (!pressed) return "Opened the ${m.label} chat with ${p.name}, but can't find the $what button. Ask the user to tap it."
        delay(1500)
        ScreenActions.press(pkg, CONFIRM_CALL_WORDS, onlyDialog = true)
        return "Calling ${p.name} in ${m.label}."
    }

    // ------------------------------------------------------------------ messages

    suspend fun message(who: String, text: String, app: String?): String {
        if (text.isBlank()) return "No message text. Ask the user what to write."
        val messenger = Messenger.of(app) ?: Messenger.of(who)
        val name = stripAppWords(who)
        if (!has(Manifest.permission.READ_CONTACTS) && !looksLikeNumber(name)) {
            return ask(Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE)
        }
        val person = when (val r = resolve(name, messenger)) {
            is Resolved.One -> r.person
            is Resolved.Many -> return "Several contacts match: ${r.names.joinToString(", ")}. Ask the user which one."
            null -> return notFound(name)
        }
        return if (messenger == null) sms(person, text) else messengerText(person, messenger, text)
    }

    private suspend fun sms(p: Person, text: String): String {
        val number = p.numbers.firstOrNull() ?: return "${p.name} has no phone number."
        if (has(Manifest.permission.SEND_SMS)) {
            val sent = runCatching {
                @Suppress("DEPRECATION")
                val sms = (if (android.os.Build.VERSION.SDK_INT >= 31) context.getSystemService(android.telephony.SmsManager::class.java) else null)
                    ?: android.telephony.SmsManager.getDefault()
                val parts = sms.divideMessage(text)
                if (parts.size > 1) sms.sendMultipartTextMessage(number, null, parts, null, null)
                else sms.sendTextMessage(number, null, text, null, null)
            }
            if (sent.isSuccess) return "SMS sent to ${p.name}: «$text»."
            android.util.Log.w("PhoneComms", "sms failed", sent.exceptionOrNull())
        }
        // No permission (or the phone refused): open the messages app with the text and press Send.
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", text)
        val r = launch(intent, "Opened")
        if (!r.startsWith("Opened")) return r
        if (ScreenActions.pressWhenShown(null, SEND_WORDS, timeoutMs = 4000)) return "SMS sent to ${p.name}: «$text»."
        return "The SMS to ${p.name} is ready on the screen; the user needs to tap Send."
    }

    private suspend fun messengerText(p: Person, m: Messenger, text: String): String {
        val pkg = installed(m) ?: return "${m.label} is not installed on this phone."
        val row = p.rows.firstOrNull { it.mime.contains(m.key) && kindOf(it.mime) == RowKind.MESSAGE }
        val number = p.numbers.firstOrNull()
        val intent = when {
            row != null -> rowIntent(row, pkg)
            number != null -> chatIntent(m, pkg, number, text)
            else -> return "${p.name} has no phone number and no ${m.label} entry in the address book."
        }
        val r = launch(intent, "Opened")
        if (!r.startsWith("Opened")) return r
        if (SofiaAccessibilityService.instance == null) return "Opened the ${m.label} chat with ${p.name}; phone control is off, so the user has to type and send it."
        return when (ScreenActions.typeAndSend(pkg, text, SEND_WORDS)) {
            ScreenActions.Typed.SENT -> "Sent to ${p.name} in ${m.label}: «$text»."
            ScreenActions.Typed.NO_FIELD -> "Opened the ${m.label} chat with ${p.name}, but can't find where to type. Ask the user to type it."
            ScreenActions.Typed.NO_SEND -> "Typed «$text» in the ${m.label} chat with ${p.name}, but can't find Send. Ask the user to tap it."
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun installed(m: Messenger): String? = m.packages.firstOrNull {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    private fun rowIntent(row: MessengerRow, pkg: String) =
        Intent(Intent.ACTION_VIEW).setDataAndType(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, row.id), row.mime)
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun chatIntent(m: Messenger, pkg: String, number: String, text: String? = null): Intent {
        val intl = internationalNumber(number)
        val t = text?.let { Uri.encode(it) }
        val uri = when (m) {
            Messenger.TELEGRAM -> "tg://resolve?phone=$intl" + (t?.let { "&text=$it" } ?: "")
            Messenger.WHATSAPP -> "https://wa.me/$intl" + (t?.let { "?text=$it" } ?: "")
            Messenger.VIBER -> "viber://chat?number=%2B$intl" + (t?.let { "&draft=$it" } ?: "")
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private sealed interface Resolved {
        data class One(val person: Person) : Resolved
        data class Many(val names: List<String>) : Resolved
    }

    private fun resolve(who: String, messenger: Messenger?): Resolved? {
        if (looksLikeNumber(who)) {
            val digits = who.filter { it.isDigit() || it == '+' }
            val known = if (has(Manifest.permission.READ_CONTACTS)) loadPeople().firstOrNull { p ->
                p.numbers.any { internationalNumber(it) == internationalNumber(digits) }
            } else null
            return Resolved.One(known ?: Person(who, listOf(digits), emptyList()))
        }
        if (!has(Manifest.permission.READ_CONTACTS)) return null
        var people = loadPeople()
        // For a messenger, people reachable there come first (a row of that app, or at least a number).
        if (messenger != null) {
            val inApp = people.filter { p -> p.rows.any { it.mime.contains(messenger.key) } }
            people = people.filter { it.numbers.isNotEmpty() || it in inApp }
            val best = pick(who, inApp)
            if (best != null) return best
        } else {
            people = people.filter { it.numbers.isNotEmpty() }
        }
        return pick(who, people)
    }

    private fun pick(who: String, people: List<Person>): Resolved? {
        val scored = people.map { it to ContactMatcher.score(who, it.name) }.filter { it.second >= 50 }
        if (scored.isEmpty()) return null
        val top = scored.maxOf { it.second }
        val best = scored.filter { it.second == top }.map { it.first }
        return if (best.size == 1) Resolved.One(best[0]) else Resolved.Many(best.take(5).map { it.name })
    }

    private fun notFound(who: String) =
        if (!has(Manifest.permission.READ_CONTACTS)) ask(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        else "No contact called \"$who\" in the address book. Ask the user to say the name as it's saved, or a number."

    /** Everyone with a phone number or a messenger row, merged by name (a messenger's copy joins the phone contact). */
    private fun loadPeople(): List<Person> {
        val numbers = LinkedHashMap<String, MutableList<String>>()
        val rows = LinkedHashMap<String, MutableList<MessengerRow>>()
        val phoneMime = ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
        val projection = arrayOf(
            ContactsContract.Data._ID, ContactsContract.Data.DISPLAY_NAME, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1,
        )
        val sel = "${ContactsContract.Data.MIMETYPE} = ? OR " +
            Messenger.values().joinToString(" OR ") { "${ContactsContract.Data.MIMETYPE} LIKE ?" }
        val selArgs = arrayOf(phoneMime) + Messenger.values().map { "%${it.key}%" }
        runCatching {
            context.contentResolver.query(ContactsContract.Data.CONTENT_URI, projection, sel, selArgs, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    val mime = c.getString(2) ?: continue
                    if (mime == phoneMime) {
                        val n = c.getString(3)?.takeIf { it.isNotBlank() } ?: continue
                        val list = numbers.getOrPut(name) { mutableListOf() }
                        if (list.none { internationalNumber(it) == internationalNumber(n) }) list += n
                    } else {
                        rows.getOrPut(name) { mutableListOf() } += MessengerRow(c.getLong(0), mime)
                    }
                }
            }
        }.onFailure { android.util.Log.w("PhoneComms", "contacts", it) }
        return (numbers.keys + rows.keys).distinct().map { Person(it, numbers[it].orEmpty(), rows[it].orEmpty()) }
    }

    companion object {
        const val ASK_PERMISSIONS =
            "No permission for calls/contacts yet. Tell the user: Sofia AI settings → Voice → Calls and contacts → Allow."

        private val CALL_WORDS = listOf("call", "voice call", "audio call", "дзвінок", "подзвонити", "зателефонувати",
            "аудіодзвінок", "голосовий дзвінок", "звонок", "позвонить", "аудиозвонок", "голосовой звонок", "виклик")
        private val VIDEO_CALL_WORDS = listOf("video call", "відеодзвінок", "видеозвонок", "відео дзвінок", "видео звонок")
        private val CONFIRM_CALL_WORDS = listOf("call", "подзвонити", "дзвонити", "позвонить", "зателефонувати", "start call", "почати дзвінок")
        private val SEND_WORDS = listOf("send", "send message", "надіслати", "відправити", "надіслати повідомлення",
            "отправить", "отправить сообщение", "send sms", "надіслати sms", "надіслати смс", "отправить sms")

        /** What a messenger's address-book row does, from its type ("…telegram…android.call.video" → VIDEO). */
        internal fun kindOf(mime: String): RowKind {
            val m = mime.lowercase()
            return when {
                "video" in m -> RowKind.VIDEO
                "viber_out" in m || "out_call" in m -> RowKind.OTHER // Viber Out: paid calls to phones
                "profile" in m || "message" in m || "chat" in m -> RowKind.MESSAGE
                "call" in m -> RowKind.CALL
                else -> RowKind.OTHER
            }
        }

        internal fun looksLikeNumber(s: String) = s.count { it.isDigit() } >= 5 && s.count { it.isLetter() } == 0

        /** "067 123-45-67" / "+380671234567" / "80671234567" → "380671234567" (Ukrainian numbers; others as digits). */
        internal fun internationalNumber(n: String): String {
            val d = n.filter { it.isDigit() }
            return when {
                d.startsWith("380") -> d
                d.length == 11 && d.startsWith("80") -> "3$d"
                d.length == 10 && d.startsWith("0") -> "38$d"
                d.length == 9 && !n.trim().startsWith("+") -> "380$d"
                else -> d
            }
        }

        /** "Сашку в телеграмі" → "Сашку": the voice model sometimes leaves the app in the name. */
        internal fun stripAppWords(who: String): String {
            val cleaned = who.replace(
                Regex("(?iu)(?<!\\p{L})((в|у|через|по|на|in|on|via)\\s+)?(телеграм\\p{L}*|телег\\p{L}*|telegram|тг|вайбер\\p{L}*|вибер\\p{L}*|viber|" +
                    "вотсап\\p{L}*|ватсап\\p{L}*|вацап\\p{L}*|whatsapp|відео\\p{L}*|видео\\p{L}*|video)(?!\\p{L})"), " ",
            ).replace(Regex("\\s+"), " ").trim()
            return cleaned.ifEmpty { who.trim() }
        }
    }
}

/** Matches a spoken name ("мамі", "Олегу", "Сашку", "Oleg") against address-book names. */
object ContactMatcher {
    private val ENDINGS = listOf("ові", "еві", "ою", "ею", "ом", "ем", "ій", "ці", "ку", "у", "ю", "і", "е", "а", "я", "ї", "о")

    private val TRANSLIT = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "h", 'ґ' to "g", 'д' to "d", 'е' to "e", 'є' to "ye", 'ж' to "zh", 'з' to "z",
        'и' to "y", 'і' to "i", 'ї' to "yi", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p",
        'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
        'ь' to "", 'ю' to "yu", 'я' to "ya", 'ы' to "y", 'э' to "e", 'ё' to "yo", 'ъ' to "",
    )

    private fun latin(s: String) = buildString { s.forEach { append(TRANSLIT[it] ?: it.toString()) } }.replace("kh", "h")

    private fun stems(s: String): List<String> {
        val n = AppMatcher.normalize(s)
        val out = mutableListOf(n)
        for (e in ENDINGS) if (n.length > e.length + 2 && n.endsWith(e)) out += n.dropLast(e.length)
        return out.distinct()
    }

    private fun commonPrefix(a: String, b: String): Int {
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return i
    }

    fun score(spoken: String, name: String): Int {
        val words = name.split(Regex("\\s+")).filter { it.isNotBlank() }
        var best = AppMatcher.score(spoken, name)
        val spokenWords = spoken.split(Regex("\\s+")).filter { it.isNotBlank() }
        for (part in (spokenWords + spoken).distinct()) for (stem in stems(part)) {
            for (w in words + name) {
                val wn = AppMatcher.normalize(w)
                if (wn.isEmpty() || stem.length < 2) continue
                val s = when {
                    wn == stem -> 95
                    wn.startsWith(stem) && stem.length >= 3 -> 75
                    stem.startsWith(wn) && wn.length >= 3 -> 70
                    else -> 0
                }
                // Declined / pet forms: "Сашку", "Сашці" ↔ "Саша"; also a name saved in Latin ("Sasha").
                val (a, b) = if (wn.any { it in 'a'..'z' }) latin(stem) to wn else stem to wn
                val cp = commonPrefix(a, b)
                val fuzzy = if (cp >= 3 && cp >= b.length - 2 && cp >= a.length - 2) 65 else 0
                best = maxOf(best, s, fuzzy)
            }
        }
        return best
    }
}
