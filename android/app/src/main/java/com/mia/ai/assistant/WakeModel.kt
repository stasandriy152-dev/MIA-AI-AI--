package com.mia.ai.assistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * The offline Ukrainian speech model (Vosk, Apache 2.0, ~73 MB) used only to hear the wake word "Софіє".
 * Downloaded once when the user turns the wake word on, then everything runs on the phone without internet.
 */
object WakeModel {
    private const val URL = "https://alphacephei.com/vosk/models/vosk-model-small-uk-v3-nano.zip"

    fun dir(context: Context) = File(context.filesDir, "vosk-uk")
    private fun marker(context: Context) = File(dir(context), ".ready")

    fun isReady(context: Context) = marker(context).exists()

    /** Downloads and unpacks the model; [onProgress] gets 0..1. */
    suspend fun download(context: Context, http: OkHttpClient, onProgress: (Float) -> Unit) =
        fetch(context, http, URL, dir(context), marker(context), 75_000_000L, onProgress)

    /** Downloads a zipped Vosk model into [target] (top folder stripped) and writes [done] when complete. */
    internal suspend fun fetch(context: Context, http: OkHttpClient, url: String, target: File, done: File, size: Long, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val tmp = File(context.cacheDir, target.name + ".zip")
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("empty response")
            val total = body.contentLength().takeIf { it > 0 } ?: size
            body.byteStream().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress((done.toFloat() / total).coerceIn(0f, 0.95f))
                    }
                }
            }
        }
        target.deleteRecursively()
        target.mkdirs()
        ZipInputStream(tmp.inputStream().buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                // Strip the top folder ("vosk-model-.../am/final.mdl" → "am/final.mdl").
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty() || rel.contains("..")) continue
                val f = File(target, rel)
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
            }
        }
        tmp.delete()
        done.writeText("ok")
        onProgress(1f)
    }

    /** Words the model can recognise (graph/words.txt, "word id" per line), or null if it has no list. */
    fun vocabulary(context: Context): Set<String>? {
        val f = listOf("graph/words.txt", "words.txt").map { File(dir(context), it) }.firstOrNull { it.exists() } ?: return null
        return runCatching { f.useLines { lines -> lines.map { it.substringBefore(' ').trim() }.filter { it.isNotEmpty() }.toHashSet() } }.getOrNull()
    }

    fun delete(context: Context) { dir(context).deleteRecursively() }
}
