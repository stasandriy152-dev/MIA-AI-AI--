package com.mia.ai.assistant

import android.content.Context
import okhttp3.OkHttpClient
import java.io.File
import kotlin.math.sqrt

/**
 * "Only my voice": a voiceprint of the owner, so the wake word works only for them.
 *
 * Uses Vosk's offline speaker model (~13 MB, Apache 2.0): for every phrase it gives a 128-number
 * "x-vector" describing the voice. The owner says the name a few times, the vectors are averaged and
 * kept on the phone only. Later a wake word counts only when its vector is close enough to it.
 * A single short word carries little voice information, so this filters most other people but
 * not every one (similar voices, recordings of the owner).
 */
object Voiceprint {
    private const val URL = "https://alphacephei.com/vosk/models/vosk-model-spk-0.4.zip"
    const val SAMPLES = 4

    fun spkDir(context: Context) = File(context.filesDir, "vosk-spk")
    private fun spkMarker(context: Context) = File(spkDir(context), ".ready")
    fun isSpkReady(context: Context) = spkMarker(context).exists()

    suspend fun downloadSpk(context: Context, http: OkHttpClient, onProgress: (Float) -> Unit) =
        WakeModel.fetch(context, http, URL, spkDir(context), spkMarker(context), 14_000_000L, onProgress)

    private fun file(context: Context) = File(context.filesDir, "voiceprint.txt")

    /** The owner's voice: averaged vector and the similarity a wake word needs to reach. */
    class Print(val vector: FloatArray, val threshold: Float)

    fun exists(context: Context) = file(context).exists() && isSpkReady(context)

    fun load(context: Context): Print? = runCatching {
        if (!isSpkReady(context)) return null
        val lines = file(context).takeIf { it.exists() }?.readLines() ?: return null
        Print(lines[1].split(',').map { it.toFloat() }.toFloatArray(), lines[0].toFloat())
    }.getOrNull()

    fun save(context: Context, print: Print) {
        file(context).writeText(print.threshold.toString() + "\n" + print.vector.joinToString(","))
    }

    fun clear(context: Context) { file(context).delete() }

    /** Builds the voiceprint from a few recordings of the name; the bar adapts to how alike they are. */
    fun fromSamples(samples: List<FloatArray>): Print {
        val n = samples.first().size
        val mean = FloatArray(n) { i -> samples.sumOf { it[i].toDouble() }.toFloat() / samples.size }
        val own = samples.map { cosine(it, mean) }
        // A new attempt by the owner is usually a bit less alike than the recordings that formed the mean.
        val threshold = ((own.minOrNull() ?: 0.6f) - 0.12f).coerceIn(0.35f, 0.65f)
        return Print(mean, threshold)
    }

    fun matches(print: Print, vector: FloatArray): Boolean = cosine(print.vector, vector) >= print.threshold

    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0.0 || nb == 0.0) 0f else (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /** How much speech the vector was made from (Vosk "spk_frames", 10 ms each); 0 if none. */
    fun spkFrames(voskJson: String): Int =
        Regex("\"spk_frames\"\\s*:\\s*(\\d+)").find(voskJson)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** The "spk" vector of a Vosk result like {"spk" : [ -0.1, 0.4, ... ], "spk_frames" : 52, "text" : "соню"}. */
    fun parseSpk(voskJson: String): FloatArray? {
        val m = Regex("\"spk\"\\s*:\\s*\\[([^\\]]*)]").find(voskJson) ?: return null
        val v = m.groupValues[1].split(',').mapNotNull { it.trim().toFloatOrNull() }
        return v.takeIf { it.size >= 16 }?.toFloatArray()
    }
}
