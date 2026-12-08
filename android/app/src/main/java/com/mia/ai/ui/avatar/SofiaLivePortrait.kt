package com.mia.ai.ui.avatar

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.mia.ai.ai.Mood
import com.mia.ai.ui.theme.LocalMiaPalette
import com.mia.ai.voice.LipFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Which live photo shows Sofia: head and shoulders (the default) or full body. Shared by the app and the live
 * wallpaper. [photo] is the folder under assets/portrait/.
 */
enum class SofiaAvatarMode(
    val id: String,
    @androidx.annotation.StringRes val label: Int,
    val photo: String,
    /** Assets folder that holds the photo's folder. */
    val root: String = "portrait",
) {
    /** The close-up with all 12 real expressions (the same face as the wallpaper and the floating bubble). */
    CLOSEUP("photo_closeup", com.mia.ai.R.string.avatar_mode_closeup, "talk_1", "wallpaper/poses"),
    PORTRAIT("photo", com.mia.ai.R.string.avatar_mode_portrait, "portrait"),
    FULL("photo_full", com.mia.ai.R.string.avatar_mode_full, "full");

    companion object {
        fun fromId(id: String?): SofiaAvatarMode = entries.firstOrNull { it.id == id } ?: CLOSEUP
    }
}

object SofiaAvatarSettings {
    private const val PREFS = "sofia_wardrobe"
    private const val KEY = "avatar_mode_v2"   // v2: the close-up became the default

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context): SofiaAvatarMode = SofiaAvatarMode.fromId(prefs(context).getString(KEY, null))

    fun setMode(context: Context, mode: SofiaAvatarMode) {
        prefs(context).edit().putString(KEY, mode.id).apply()
    }

    fun observe(context: Context, onChange: (SofiaAvatarMode) -> Unit): () -> Unit {
        val p = prefs(context)
        val l = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
            if (key == KEY) onChange(SofiaAvatarMode.fromId(sp.getString(KEY, null)))
        }
        p.registerOnSharedPreferenceChangeListener(l)
        return { p.unregisterOnSharedPreferenceChangeListener(l) }
    }
}

/** Sofia as chosen in Settings → Appearance: the live portrait or the full-body live photo. */
@Composable
fun SofiaAvatar(
    mood: Mood,
    speaking: Boolean,
    lipSync: () -> LipFrame,
    modifier: Modifier = Modifier,
    listening: Boolean = false,
    thinking: Boolean = false,
    onTap: (() -> Unit)? = null,
    glowColor: Color = LocalMiaPalette.current.glow,
) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(SofiaAvatarSettings.mode(context)) }
    DisposableEffect(context) {
        val stop = SofiaAvatarSettings.observe(context) { mode = it }
        onDispose { stop() }
    }
    SofiaLivePortraitView(mode.photo, speaking, lipSync, onTap, modifier, mood, listening, thinking, mode.root)
}

/** Sofia's face in a small circle (chat header): the chosen photo, still, with a soft smile. */
@Composable
fun SofiaFaceIcon(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val mode = remember { SofiaAvatarSettings.mode(context) }
    val portrait by produceState<LivePortrait?>(null, context, mode) {
        value = withContext(Dispatchers.IO) { LivePortrait.load(context, mode.photo, mode.root) }
    }
    val frame = remember { PortraitFrame().apply { smile = 0.4f } }
    val p = portrait
    if (p != null) Canvas(modifier) {
        drawIntoCanvas { c -> p.drawFace(c.nativeCanvas, size.minDimension.toInt(), frame, fill = 0.95f) }
    }
}

/** One pre-rendered patch (tools/portrait/make_live_portrait.py): a crop with a soft alpha edge. */
class PortraitPatch(val bitmap: Bitmap, val x: Float, val y: Float)

/** What the live photo shows in one frame. */
class PortraitFrame {
    var mouth = 0f       // 0 closed .. 1 fully open
    var blink = 0f       // 0 open .. 1 closed
    var wink = 0f        // 0 open .. 1 one eye closed
    var smile = 0f       // 0 .. 1 closed-lip smile
    var swayDeg = 0f     // head/body sway around the neck
    var breath = 0f      // -1..1, a tiny scale pulse
    var parallax = 0f    // -1..1, horizontal shift (wallpaper pages)
    var think = 0f       // 0 .. 1 eyes up (thinking), on photos that have it
    var surprise = 0f    // 0 .. 1 surprised face, on photos that have it
}

/**
 * The "live photo" Sofia: the reference portrait (assets/portrait/base.jpg) with lip and blink patches drawn on
 * top. Drawing is plain android.graphics, so the same code serves Compose and the live wallpaper.
 */
class LivePortrait private constructor(
    private val base: Bitmap,
    private val mouth: List<PortraitPatch>,
    private val blink: List<PortraitPatch>,
    private val wink: List<PortraitPatch>,
    private val smile: List<PortraitPatch>,
    private val pivotX: Float,
    private val pivotY: Float,
    private val focusX: Float,
    private val focusY: Float,
    private val focusAt: Float,
    /** Where a tap counts as "on her face", in photo pixels (left, top, right, bottom); null if unknown. */
    val face: FloatArray? = null,
    /** Real frames (tools/wallpaper/make_face_pose.py): eyes up while thinking, the whole face surprised. */
    private val think: List<PortraitPatch> = emptyList(),
    private val surprise: List<PortraitPatch> = emptyList(),
) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    val photoWidth: Int get() = base.width
    val photoHeight: Int get() = base.height

    /** Scale and top-left corner of the photo on a [width]x[height] view (before the sway). */
    private fun layout(width: Int, height: Int, f: PortraitFrame, zoom: Float, shiftY: Float): FloatArray {
        val bw = base.width.toFloat(); val bh = base.height.toFloat()
        // Cover the whole area, a little larger so the sway never shows an edge; zoom enlarges it further.
        val scale = max(width / bw, height / bh) * 1.04f * zoom.coerceIn(1f, 2f)
        val sw = bw * scale; val sh = bh * scale
        // Focus point centred horizontally (plus parallax) and at focusAt of the height; never past the edges.
        val slackX = max(0f, sw - width)
        var left = width / 2f - focusX * scale + f.parallax * slackX * 0.35f
        left = left.coerceIn(width - sw, 0f)
        var top = height * (focusAt + shiftY) - focusY * scale
        top = top.coerceIn(height - sh, 0f)
        return floatArrayOf(scale, left, top)
    }

    /** A point of the view in photo pixels (ignores the small sway): for "did the tap hit her face". */
    fun toPhoto(x: Float, y: Float, width: Int, height: Int, f: PortraitFrame, zoom: Float = 1f, shiftY: Float = 0f): Pair<Float, Float> {
        val (scale, left, top) = layout(width, height, f, zoom, shiftY)
        return Pair((x - left) / scale, (y - top) / scale)
    }

    fun draw(canvas: Canvas, width: Int, height: Int, f: PortraitFrame, alpha: Int = 255, zoom: Float = 1f, shiftY: Float = 0f) {
        val (scale, left, top) = layout(width, height, f, zoom, shiftY)
        drawAt(canvas, scale, left, top, f, alpha)
    }

    /**
     * Her face filling a [size]x[size] square (the floating bubble): the face box is centred and [fill] times
     * as wide as the square. Without a face box the upper middle of the photo is used.
     */
    fun drawFace(canvas: Canvas, size: Int, f: PortraitFrame, fill: Float = 1.05f, alpha: Int = 255) {
        val box = face ?: floatArrayOf(base.width * 0.2f, 0f, base.width * 0.8f, base.height * 0.35f)
        val fw = (box[2] - box[0]).coerceAtLeast(1f)
        val scale = size * fill / fw
        val cx = (box[0] + box[2]) / 2f
        val cy = box[1] + (box[3] - box[1]) * 0.55f
        drawAt(canvas, scale, size / 2f - cx * scale, size / 2f - cy * scale, f, alpha)
    }

    private fun drawAt(canvas: Canvas, scale: Float, left: Float, top: Float, f: PortraitFrame, alpha: Int) {
        val bh = base.height.toFloat()
        paint.alpha = alpha.coerceIn(0, 255)

        canvas.save()
        canvas.translate(left, top)
        canvas.scale(scale, scale)
        val s = 1f + 0.006f * f.breath
        canvas.scale(s, s, pivotX, bh)
        canvas.rotate(f.swayDeg, pivotX, pivotY)
        canvas.drawBitmap(base, 0f, 0f, paint)
        // Every expression fades in and out (two neighbouring levels cross-fade), so nothing jumps.
        // Talking mostly uses the small and middle openings; the widest ("А") only on the loudest syllables.
        val mouthV = (Math.pow(f.mouth.coerceIn(0f, 1f).toDouble(), 1.4).toFloat() * mouth.size).coerceIn(0f, mouth.size.toFloat())
        val speak = (mouthV).coerceAtMost(1f)
        val surpriseA = if (surprise.isEmpty()) 0f else f.surprise.coerceIn(0f, 1f) * (1f - speak)
        if (surpriseA < 1f) blend(canvas, smile, f.smile * smile.size, alpha * (1f - surpriseA) * (1f - speak))
        if (surpriseA > 0f) draw(canvas, surprise[0], alpha * surpriseA)
        blend(canvas, mouth, mouthV, alpha.toFloat())
        // eyes (the surprised face has its own wide open eyes)
        val eyesA = alpha * (1f - surpriseA)
        if (think.isNotEmpty() && f.think > 0f) draw(canvas, think[0], eyesA * f.think.coerceIn(0f, 1f))
        blend(canvas, wink, f.wink * wink.size, eyesA)
        blend(canvas, blink, f.blink * blink.size, eyesA)
        canvas.restore()
    }

    private fun draw(canvas: Canvas, p: PortraitPatch, a: Float) {
        if (a < 3f) return
        paint.alpha = a.toInt().coerceIn(0, 255)
        canvas.drawBitmap(p.bitmap, p.x, p.y, paint)
    }

    /** Level [v] (0 .. list.size) of a list of patches: level floor(v) fully, the next one faded by the fraction. */
    private fun blend(canvas: Canvas, list: List<PortraitPatch>, v: Float, a: Float) {
        if (list.isEmpty() || v <= 0f || a < 3f) return
        val i = v.toInt().coerceIn(0, list.size)
        val frac = (v - i).coerceIn(0f, 1f)
        if (i >= 1) draw(canvas, list[i - 1], a)
        if (i < list.size && frac > 0.02f) draw(canvas, list[i], a * frac)
    }

    /**
     * Nothing to free by hand: the pictures go with the garbage collector. Recycling them here crashed the app
     * when a frame was still being drawn with the old photo (screen change, wallpaper switching photos).
     */
    fun release() {}

    companion object {
        fun isBundled(context: Context, photo: String): Boolean =
            runCatching { context.assets.list("portrait/$photo")?.contains("portrait.json") == true }.getOrDefault(false)

        /**
         * Loads one photo and its patches. Slow (decodes ~1-2 MP of images): call it off the main thread.
         * [root] is the assets folder that holds the photo folders (the live wallpaper keeps its poses elsewhere).
         */
        fun load(context: Context, photo: String, root: String = "portrait"): LivePortrait? = runCatching {
            val am = context.assets
            val dir = "$root/$photo"
            val meta = JSONObject(am.open("$dir/portrait.json").bufferedReader().use { it.readText() })
            fun bmp(name: String): Bitmap = am.open("$dir/$name").use { BitmapFactory.decodeStream(it) }
                ?: throw IllegalStateException("$name not decoded")
            fun patches(key: String): List<PortraitPatch> {
                val a = meta.optJSONArray(key) ?: return emptyList()
                return (0 until a.length()).map { i ->
                    val o = a.getJSONObject(i)
                    PortraitPatch(bmp(o.getString("file")), o.getDouble("x").toFloat(), o.getDouble("y").toFloat())
                }
            }
            val pivot = meta.getJSONArray("pivot")
            val focus = meta.getJSONArray("focus")
            val faceBox = meta.optJSONArray("face")?.let { a -> FloatArray(4) { a.getDouble(it).toFloat() } }
            LivePortrait(
                base = bmp("base.jpg"),
                mouth = patches("mouth"),
                blink = patches("blink"),
                wink = patches("wink"),
                smile = patches("smile"),
                pivotX = pivot.getDouble(0).toFloat(),
                pivotY = pivot.getDouble(1).toFloat(),
                focusX = focus.getDouble(0).toFloat(),
                focusY = focus.getDouble(1).toFloat(),
                focusAt = meta.optDouble("focus_at", 0.42).toFloat(),
                face = faceBox,
                think = patches("think"),
                surprise = patches("surprise"),
            )
        }.onFailure { Log.w("SofiaPortrait", "live photo not loaded: ${it.message}") }.getOrNull()
    }
}

/**
 * Keeps the photo alive like the first drawn Sofia did: natural (sometimes double) blinks, breathing, a head
 * that drifts to a new slight tilt every few seconds, leans in while listening and the other way while
 * thinking, a soft smile when she is happy or flirty (and a wink now and then when flirty), and lips that
 * follow her voice.
 */
class PortraitAnimator(seed: Long = System.nanoTime()) {
    val frame = PortraitFrame()
    /** How big the sway and breathing are (0 = still photo, 1 = normal, up to 1.5). */
    var intensity = 1f
    /** How fast everything moves (0.5 .. 1.5). */
    var speed = 1f
    /** Whether this photo may blink / smile (a photo with closed eyes or a hidden mouth must not). */
    var canBlink = true
    var canSmile = true
    /** A wink right now (a reaction to a tap), if the photo can blink. */
    fun wink() { if (canBlink && winkT < 0f && blinkT < 0f) winkT = 0f }
    private val rnd = Random(seed)
    private var t = 0f
    private var nextBlink = 1.5f
    private var blinkT = -1f
    private var doubleBlink = false
    private var mouth = 0f
    private var tilt = 0f
    private var tiltVel = 0f
    private var idleTilt = 0f
    private var nextTilt = 2f
    private var smile = 0f
    private var winkT = -1f
    private var nextWink = 6f
    private var lastMood = Mood.NEUTRAL
    private var surpriseLeft = 0f
    private var laughLeft = 0f

    fun update(
        rawDt: Float,
        lip: LipFrame,
        speaking: Boolean,
        parallax: Float = 0f,
        mood: Mood = Mood.NEUTRAL,
        listening: Boolean = false,
        thinking: Boolean = false,
    ) {
        val dt = rawDt * speed
        t += dt
        // Blink every 2-6 s, ~0.16 s long, sometimes twice in a row.
        if (blinkT < 0f && t >= nextBlink && canBlink && winkT < 0f) { blinkT = 0f }
        if (blinkT >= 0f) {
            blinkT += dt
            val d = BLINK_S
            frame.blink = if (blinkT < d / 2) blinkT / (d / 2) else max(0f, 1f - (blinkT - d / 2) / (d / 2))
            if (blinkT >= d) {
                blinkT = -1f; frame.blink = 0f
                doubleBlink = !doubleBlink && rnd.nextFloat() < 0.15f
                nextBlink = t + if (doubleBlink) 0.12f else 2f + rnd.nextFloat() * 4f
            }
        }
        // Lips: follow the loudness quickly when opening, a bit slower when closing.
        val target = if (speaking) min(1f, lip.level * 1.15f) else 0f
        val k = if (target > mouth) 22f else 12f
        mouth += (target - mouth) * (1f - exp(-dt * k))
        frame.mouth = mouth
        // Head: a new slight idle tilt every 2-5 s, leaning in while listening, the other way while thinking;
        // a soft spring gets there, plus a small irregular sway (livelier while she speaks).
        if (t >= nextTilt) { idleTilt = rnd.nextFloat() * 3f - 1.5f; nextTilt = t + 2f + rnd.nextFloat() * 3f }
        val tiltTarget = when {
            listening -> 3f
            thinking -> -2.5f
            else -> idleTilt
        }
        tiltVel += ((tiltTarget - tilt) * 18f - tiltVel * 7f) * dt
        tilt += tiltVel * dt
        val amp = if (speaking) 0.9f else 0.5f
        frame.swayDeg = intensity * (tilt + amp * (0.6f * sin(t * 0.9f) + 0.4f * sin(t * 0.37f + 1.3f)))
        // Thinking: eyes up (photos with that frame). Surprised: the surprised face for a moment after the mood comes.
        val thinkTarget = if (!speaking && (thinking || mood == Mood.THINKING)) 1f else 0f
        frame.think += (thinkTarget - frame.think) * (1f - exp(-dt * 6f))
        if (mood == Mood.SURPRISED && lastMood != Mood.SURPRISED) surpriseLeft = 2.5f
        // Happy: a big laugh for a moment when the mood comes, then a soft smile (a grin held for long looks unreal).
        if (mood == Mood.HAPPY && lastMood != Mood.HAPPY) laughLeft = 2.5f
        laughLeft = max(0f, laughLeft - dt)
        lastMood = mood
        surpriseLeft = max(0f, surpriseLeft - dt)
        val surpriseTarget = if (surpriseLeft > 0f && !speaking) 1f else 0f
        frame.surprise += (surpriseTarget - frame.surprise) * (1f - exp(-dt * 7f))
        // Smile while she is not talking: wide when happy, light when flirty (on photos with two smiles).
        val smileTarget = when {
            !canSmile || speaking -> 0f
            mood == Mood.HAPPY -> if (laughLeft > 0f) 1f else 0.55f
            mood == Mood.FLIRTY -> 0.55f
            else -> 0f
        }
        smile += (smileTarget - smile) * (1f - exp(-dt * 4f))
        frame.smile = smile
        // A wink every ~6-12 s when flirty (not during a blink or while talking).
        if (canBlink && mood == Mood.FLIRTY && !speaking && winkT < 0f && blinkT < 0f && t >= nextWink) winkT = 0f
        if (winkT >= 0f) {
            winkT += dt
            val hold = 0.35f
            frame.wink = when {
                winkT < 0.1f -> winkT / 0.1f
                winkT < 0.1f + hold -> 1f
                else -> max(0f, 1f - (winkT - 0.1f - hold) / 0.12f)
            }
            if (winkT > 0.1f + hold + 0.12f) { winkT = -1f; frame.wink = 0f; nextWink = t + 6f + rnd.nextFloat() * 6f }
        }
        frame.breath = intensity * sin(t * 1.6f)
        frame.parallax += (parallax - frame.parallax) * (1f - exp(-dt * 6f))
    }

    private companion object { const val BLINK_S = 0.16f }
}

/** Compose view of the live photo. Tap calls [onTap]. */
@Composable
fun SofiaLivePortraitView(
    photo: String,
    speaking: Boolean,
    lipSync: () -> LipFrame,
    onTap: (() -> Unit)?,
    modifier: Modifier = Modifier,
    mood: Mood = Mood.NEUTRAL,
    listening: Boolean = false,
    thinking: Boolean = false,
    root: String = "portrait",
) {
    val context = LocalContext.current
    val portrait by produceState<LivePortrait?>(null, context, photo, root) {
        value = withContext(Dispatchers.IO) { LivePortrait.load(context, photo, root) }
    }
    // Capture the loaded value: reading the state inside onDispose would free the *new* photo (crash).
    val loaded = portrait
    DisposableEffect(loaded) { onDispose { loaded?.release() } }
    val animator = remember { PortraitAnimator() }
    var tick by remember { mutableLongStateOf(0L) }
    val currentSpeaking by rememberUpdatedState(speaking)
    val currentLip by rememberUpdatedState(lipSync)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentMood by rememberUpdatedState(mood)
    val currentListening by rememberUpdatedState(listening)
    val currentThinking by rememberUpdatedState(thinking)

    LaunchedEffect(portrait) {
        if (portrait == null) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 1f / 60f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                animator.update(dt, currentLip(), currentSpeaking, 0f, currentMood, currentListening, currentThinking)
                tick = now
            }
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(Unit) { detectTapGestures { currentOnTap?.invoke() } },
        contentAlignment = Alignment.Center,
    ) {
        val p = portrait
        if (p != null) {
            Canvas(Modifier.fillMaxSize()) {
                if (tick < 0L) return@Canvas // reading the tick redraws every frame
                drawIntoCanvas { c -> p.draw(c.nativeCanvas, size.width.toInt(), size.height.toInt(), animator.frame) }
            }
        }
    }
}
