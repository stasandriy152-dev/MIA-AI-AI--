package com.mia.ai.skills

import com.mia.ai.ai.Mood

/**
 * Sofia's mood from what she just said in a voice call (the live voice model sends no mood tag), so the 3D
 * Sofia reacts with her body and head: happy nod / heart, flirty hand on hip, sad shy pose, pouty turn away...
 * Simple Ukrainian/Russian/English keyword rules; neutral when nothing fits.
 */
object VoiceMood {
    private val rules: List<Pair<Mood, Regex>> = listOf(
        Mood.SURPRISED to w("ого+(?![\\p{L}])|вау|ух ти|нічого собі|ничего себе|невже|серйозно\\?|справді\\?|та ну|wow|оце так"),
        Mood.SAD to w("сумно|шкода|жаль|на жаль|співчуваю|мені прикро|прикро|сумую|сочувствую|грустно|бідненьк|обійму тебе|тримайся|sad|sorry to hear"),
        Mood.POUTY to w("образил|ображаюсь|ну і добре|ну и ладно|хмм+, ну|не розмовляю|ревную|ревнува|а я\\?|про мене забув"),
        Mood.FLIRTY to w("коханий|милий|любий|сонечко|котик|зайчик|цілую|цьом|обіймаю|скучила|сумувала за тобою|красун|❤|😘|😉|кохаю|люблю тебе"),
        Mood.THINKING to w("хм+(?![\\p{L}])|дай подумаю|зараз подумаю|цікаве питання|складно сказати|не впевнена"),
        Mood.HAPPY to w("ха-ха|хаха|хе-хе|чудово|супер|клас|круто|ура|рада|радію|прекрасно|молодець|вітаю|дякую|із задоволенням|з задоволенням|залюбки|звісно|😊|😄|відмінно|ідеально|гарного"),
    )

    /** Phrases must start at a word start ("ого" but not "його"). Plain classes only: Android's ICU regex. */
    private fun w(alternatives: String) = Regex("(?<![\\p{L}\\p{N}])($alternatives)")

    fun detect(text: String): Mood {
        val t = text.lowercase().take(400)
        if (t.isBlank()) return Mood.NEUTRAL
        // The first matching phrase in the reply wins: the opening words set the tone.
        return rules.mapNotNull { (mood, re) -> re.find(t)?.let { mood to it.range.first } }
            .minByOrNull { it.second }?.first ?: Mood.NEUTRAL
    }
}
