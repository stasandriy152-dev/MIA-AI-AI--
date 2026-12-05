package com.mia.ai.phone

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat

/**
 * Calls and SMS by voice. Contacts are read only to find the number of the person the user named;
 * nothing leaves the phone. SMS is never sent silently: the messages app opens with the text and the
 * user taps Send.
 */
class PhoneComms(private val context: Context) {
    private data class Contact(val name: String, val number: String)

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun call(who: String): String {
        if (!has(Manifest.permission.CALL_PHONE)) return ASK_PERMISSIONS
        val target = resolve(who) ?: return notFound(who)
        if (target is Resolved.Many) return "Several contacts match: ${target.names.joinToString(", ")}. Ask the user which one."
        val c = (target as Resolved.One).contact
        val tm = context.getSystemService(TelecomManager::class.java) ?: return "Calls are not available on this device."
        return try {
            tm.placeCall(Uri.fromParts("tel", c.number, null), null)
            "Calling ${c.name}."
        } catch (e: SecurityException) {
            ASK_PERMISSIONS
        }
    }

    fun sms(who: String, text: String, launch: (Intent) -> String): String {
        val target = resolve(who) ?: return notFound(who)
        if (target is Resolved.Many) return "Several contacts match: ${target.names.joinToString(", ")}. Ask the user which one."
        val c = (target as Resolved.One).contact
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(c.number))).putExtra("sms_body", text)
        return launch(intent).replace("Done.", "The message to ${c.name} is ready on the screen; the user needs to tap Send.")
    }

    private sealed interface Resolved {
        data class One(val contact: Contact) : Resolved
        data class Many(val names: List<String>) : Resolved
    }

    private fun resolve(who: String): Resolved? {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 5) return Resolved.One(Contact(who, digits))
        if (!has(Manifest.permission.READ_CONTACTS)) return null
        val contacts = loadContacts()
        val scored = contacts.map { it to ContactMatcher.score(who, it.name) }.filter { it.second >= 50 }
        if (scored.isEmpty()) return null
        val top = scored.maxOf { it.second }
        val best = scored.filter { it.second == top }.map { it.first }.distinctBy { it.name }
        return if (best.size == 1) Resolved.One(best[0]) else Resolved.Many(best.take(5).map { it.name })
    }

    private fun notFound(who: String) =
        if (!has(Manifest.permission.READ_CONTACTS)) ASK_PERMISSIONS
        else "No contact called \"$who\" in the address book. Ask the user to say the name as it's saved, or a number."

    private fun loadContacts(): List<Contact> {
        val out = ArrayList<Contact>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
        )
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                out += Contact(name, number)
            }
        }
        return out
    }

    companion object {
        const val ASK_PERMISSIONS =
            "No permission for calls/contacts yet. Tell the user: Sofia AI settings → Voice → Calls and contacts → Allow."
    }
}

/** Matches a spoken name ("мамі", "Олегу", "Oleg") against address-book names. */
object ContactMatcher {
    private val ENDINGS = listOf("ові", "еві", "ові", "ою", "ею", "ом", "ем", "ій", "ій", "у", "ю", "і", "е", "а", "я", "ї")

    private fun stems(s: String): List<String> {
        val n = AppMatcher.normalize(s)
        val out = mutableListOf(n)
        for (e in ENDINGS) if (n.length > e.length + 2 && n.endsWith(e)) out += n.dropLast(e.length)
        return out.distinct()
    }

    fun score(spoken: String, name: String): Int {
        val words = name.split(Regex("\\s+")).filter { it.isNotBlank() }
        var best = AppMatcher.score(spoken, name)
        for (stem in stems(spoken)) {
            for (w in words + name) {
                val wn = AppMatcher.normalize(w)
                if (wn.isEmpty() || stem.length < 2) continue
                best = maxOf(best, when {
                    wn == stem -> 95
                    wn.startsWith(stem) && stem.length >= 3 -> 75
                    stem.startsWith(wn) && wn.length >= 3 -> 70
                    else -> 0
                })
            }
        }
        return best
    }
}
