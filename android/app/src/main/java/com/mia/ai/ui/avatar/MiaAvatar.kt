package com.mia.ai.ui.avatar

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import com.mia.ai.ai.Mood
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Mia's animated anime-style avatar, drawn as vector graphics in a 400×500 design space.
 * Animations: blinking, breathing, idle head movement, gaze, lip movement while speaking and
 * facial expressions per [Mood]. New animations can be added by extending the state below.
 */
@Composable
fun MiaAvatar(
    modifier: Modifier = Modifier,
    mood: Mood = Mood.NEUTRAL,
    speaking: Boolean = false,
    listening: Boolean = false,
    showBackground: Boolean = true,
    glowColor: Color = Color(0xFF9B4DFF),
) {
    val paths = remember { AvatarPaths() }

    // --- blinking ---
    val eyeOpen = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(Random.nextLong(2200, 5600))
            eyeOpen.animateTo(0f, tween(70))
            eyeOpen.animateTo(1f, tween(120))
            if (Random.nextFloat() < 0.2f) {
                delay(140)
                eyeOpen.animateTo(0f, tween(70))
                eyeOpen.animateTo(1f, tween(120))
            }
        }
    }

    // --- head tilt & gaze ---
    val tilt = remember { Animatable(0f) }
    val gazeX = remember { Animatable(0f) }
    val gazeY = remember { Animatable(0f) }
    LaunchedEffect(listening, mood) {
        if (listening) {
            launch { gazeX.animateTo(0f, tween(300)) }
            launch { gazeY.animateTo(0f, tween(300)) }
            tilt.animateTo(5f, spring(dampingRatio = 0.6f, stiffness = 60f))
            return@LaunchedEffect
        }
        if (mood == Mood.THINKING) {
            launch { gazeX.animateTo(3f, tween(500)) }
            launch { gazeY.animateTo(-3f, tween(500)) }
            tilt.animateTo(-4f, tween(900, easing = FastOutSlowInEasing))
            return@LaunchedEffect
        }
        while (true) {
            launch { gazeX.animateTo(Random.nextFloat() * 4f - 2f, tween(400)) }
            launch { gazeY.animateTo(Random.nextFloat() * 2.4f - 1f, tween(400)) }
            tilt.animateTo(Random.nextFloat() * 5f - 2.5f, tween(2200, easing = FastOutSlowInEasing))
            delay(Random.nextLong(1500, 4500))
        }
    }

    // --- breathing & talking clock ---
    val infinite = rememberInfiniteTransition(label = "avatar")
    val breath by infinite.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath",
    )
    val clock by infinite.animateFloat(
        initialValue = 0f, targetValue = 1000f,
        animationSpec = infiniteRepeatable(tween(1_000_000, easing = LinearEasing)), label = "clock",
    )
    val t = clock.toDouble()
    val rawMouth = if (speaking) ((0.55 + 0.45 * sin(t * 14.0)) * (0.45 + 0.55 * abs(sin(t * 3.7)))).toFloat() else 0f
    val mouthOpen by animateFloatAsState(rawMouth, tween(60), label = "mouth")

    // --- expression parameters ---
    val blush by animateFloatAsState(
        when (mood) {
            Mood.FLIRTY -> 0.7f; Mood.POUTY -> 0.6f; Mood.HAPPY -> 0.45f; Mood.SAD -> 0.15f
            Mood.SURPRISED -> 0.4f; Mood.THINKING -> 0.25f; Mood.NEUTRAL -> 0.32f
        }, tween(500), label = "blush",
    )
    val browAngle by animateFloatAsState(
        when (mood) { Mood.SAD -> -11f; Mood.POUTY -> 9f; Mood.SURPRISED -> -4f; else -> 0f }, tween(400), label = "browA",
    )
    val browLift by animateFloatAsState(
        when (mood) { Mood.SURPRISED -> -6f; Mood.HAPPY, Mood.FLIRTY -> -1.5f; Mood.SAD -> -2f; else -> 0f }, tween(400), label = "browL",
    )
    val squint by animateFloatAsState(
        when (mood) { Mood.HAPPY -> 0.8f; Mood.FLIRTY -> 0.85f; Mood.POUTY -> 0.82f; Mood.SAD -> 0.88f; else -> 1f }, tween(400), label = "squint",
    )

    Canvas(modifier.aspectRatio(0.8f)) {
        val sc = min(size.width / W, size.height / H)
        val left = (size.width - W * sc) / 2f
        val top = (size.height - H * sc) / 2f
        withTransform({
            translate(left, top)
            scale(sc, sc, pivot = Offset.Zero)
        }) {
            if (showBackground) drawBackground(glowColor, breath)
            val headBob = -1.6f * breath
            val bodyBob = -1.0f * breath
            val open = min(eyeOpen.value, squint)

            // Hair behind the body moves with the head.
            translate(0f, headBob) {
                rotate(tilt.value, pivot = Offset(200f, 300f)) {
                    drawPath(paths.hairBack, Brush.verticalGradient(listOf(HAIR_TOP, HAIR_BOTTOM), 68f, 500f))
                }
            }
            translate(0f, bodyBob) { drawBody(paths) }
            translate(0f, headBob) {
                rotate(tilt.value, pivot = Offset(200f, 300f)) {
                    drawFace(paths)
                    // Left eye, then mirrored right eye (gaze mirrored back so both look the same way).
                    drawEye(paths, open, gazeX.value, gazeY.value, mood == Mood.HAPPY && !speaking)
                    withTransform({ scale(-1f, 1f, pivot = Offset(200f, 0f)) }) {
                        val wink = mood == Mood.FLIRTY && !speaking
                        drawEye(paths, if (wink) 0f else open, -gazeX.value, gazeY.value, mood == Mood.HAPPY && !speaking)
                    }
                    drawBrow(browAngle, browLift)
                    withTransform({ scale(-1f, 1f, pivot = Offset(200f, 0f)) }) {
                        drawBrow(browAngle, browLift + if (mood == Mood.THINKING) -5f else 0f)
                    }
                    drawPath(paths.nose, NOSE, style = Stroke(1.8f, cap = StrokeCap.Round))
                    drawMouth(mood, mouthOpen, speaking)
                    drawBlush(blush)
                    drawHairFront(paths)
                }
            }
        }
    }
}

private const val W = 400f
private const val H = 500f
private val SKIN_TOP = Color(0xFFFDE9DE)
private val SKIN_BOTTOM = Color(0xFFF6D3C2)
private val SKIN_SHADE = Color(0xFFECBFAE)
private val NECK = Color(0xFFF2C9B8)
private val NECK_SHADE = Color(0xFFE6B3A0)
private val HAIR_TOP = Color(0xFF5A3324)
private val HAIR_BOTTOM = Color(0xFF2B160F)
private val HAIR_FRONT_TOP = Color(0xFF6B3D2A)
private val HAIR_FRONT_BOTTOM = Color(0xFF3D2117)
private val HAIR_SHINE = Color(0xFFA0674A)
private val LASH = Color(0xFF24120C)
private val LOWER_LASH = Color(0xFF5A2E20)
private val BROW = Color(0xFF3A1F15)
private val IRIS_LIGHT = Color(0xFFFFD27A)
private val IRIS_MID = Color(0xFFE0902E)
private val IRIS_DARK = Color(0xFF7A3D12)
private val PUPIL = Color(0xFF3D1708)
private val NOSE = Color(0xFFD9A28F)
private val LIPS = Color(0xFFB04A52)
private val MOUTH_IN = Color(0xFF8E2F3E)
private val TONGUE = Color(0xFFE07A8A)
private val BLUSH = Color(0xFFFF7FA8)
private val TOP_PINK = Color(0xFFE9B6D6)
private val JACKET = Color(0xFF1B1326)
private val JACKET_COLLAR = Color(0xFF2C2140)
private val JACKET_SEAM = Color(0xFF3B2A52)
private val NEON_PINK = Color(0xFFFF6FAE)

private class AvatarPaths {
    private fun p(d: String): Path = PathParser().parsePathString(d).toPath()
    val hairBack = p("M200,68 C122,68 90,128 90,200 C90,280 78,360 58,470 L52,500 L348,500 L342,470 C322,360 310,280 310,200 C310,128 278,68 200,68 Z")
    val neck = p("M181,272 L181,326 C190,334 210,334 219,326 L219,272 Z")
    val neckShade = p("M181,280 C190,296 210,296 219,280 L219,296 C210,306 190,306 181,296 Z")
    val top = p("M200,320 C168,320 146,330 118,340 C88,350 74,376 68,420 L60,500 L340,500 L332,420 C326,376 312,350 282,340 C254,330 232,320 200,320 Z")
    val neckline = p("M168,322 C178,346 222,346 232,322 C222,320 210,319 200,319 C190,319 178,320 168,322 Z")
    val jacketL = p("M118,340 C150,328 165,326 170,326 C160,380 158,440 150,500 L60,500 L68,420 C74,376 88,350 118,340 Z")
    val jacketR = p("M282,340 C250,328 235,326 230,326 C240,380 242,440 250,500 L340,500 L332,420 C326,376 312,350 282,340 Z")
    val trim = p("M170,328 C160,380 158,440 150,500 M230,328 C240,380 242,440 250,500")
    val seams = p("M100,360 C110,400 112,450 110,500 M300,360 C290,400 288,450 290,500")
    val collarL = p("M170,326 C158,329 140,335 124,342 C138,352 150,364 160,378 C162,360 165,342 170,326 Z")
    val collarR = p("M230,326 C242,329 260,335 276,342 C262,352 250,364 240,378 C238,360 235,342 230,326 Z")
    val choker = p("M181,312 C192,318 208,318 219,312")
    val heart = p("M200,320 C197,316 192,317 192,321 C192,325 200,330 200,330 C200,330 208,325 208,321 C208,317 203,316 200,320 Z")
    val face = p("M127,160 C127,214 140,250 165,272 C180,285 192,292 200,292 C208,292 220,285 235,272 C260,250 273,214 273,160 C273,104 127,104 127,160 Z")
    val bangs = p("M120,196 C108,132 134,86 200,82 C266,86 292,132 280,196 C274,170 266,150 254,136 C256,156 252,170 244,182 C238,160 228,144 216,134 C218,152 212,166 202,178 C196,156 186,142 174,134 C176,152 170,168 158,180 C156,162 150,150 142,142 C140,162 132,180 120,196 Z")
    val lockL = p("M134,140 C116,196 116,262 120,322 C124,362 112,402 96,440 C126,414 143,372 143,322 C144,268 143,214 149,168 Z")
    val lockR = p("M266,140 C284,196 284,262 280,322 C276,362 288,402 304,440 C274,414 257,372 257,322 C256,268 257,214 251,168 Z")
    val shine1 = p("M150,108 C168,96 188,92 206,93")
    val shine2 = p("M224,95 C236,98 246,103 252,108")
    val sclera = p("M143,206 C146,193 157,188 168,188 C179,188 187,194 189,204 C187,218 179,226 166,226 C154,226 145,218 143,206 Z")
    val eyeShadow = p("M140,186 L195,186 L195,200 C185,194 150,194 140,202 Z")
    val upperLash = p("M138,205 C143,189 158,182 170,183 C183,184 191,191 194,200 L197,198 C196,203 194,205 192,204 C188,195 180,190 168,190 C156,190 147,196 141,208 Z")
    val lowerLash = p("M151,225 C159,229 172,229 181,223")
    val closedEye = p("M141,208 C152,216 178,216 192,205")
    val happyEye = p("M142,212 C150,198 180,196 192,210")
    val nose = p("M201,234 C203,238 203,241 199,242")
}

private fun DrawScope.drawBackground(glow: Color, breath: Float) {
    drawRect(Brush.radialGradient(listOf(glow.copy(alpha = 0.55f), Color.Transparent), center = Offset(200f, 200f), radius = 300f))
    drawCircle(
        Brush.radialGradient(listOf(Color(0xFFFF6FAE).copy(alpha = 0.18f + 0.06f * breath), Color.Transparent), center = Offset(200f, 190f), radius = 190f),
        radius = 190f, center = Offset(200f, 190f),
    )
}

private fun DrawScope.drawBody(p: AvatarPaths) {
    drawPath(p.neck, NECK)
    drawPath(p.neckShade, NECK_SHADE)
    drawPath(p.top, TOP_PINK)
    drawPath(p.neckline, NECK)
    drawPath(p.jacketL, JACKET)
    drawPath(p.jacketR, JACKET)
    drawPath(p.trim, NEON_PINK, style = Stroke(2f, cap = StrokeCap.Round))
    drawPath(p.seams, JACKET_SEAM, style = Stroke(3f, cap = StrokeCap.Round))
    drawPath(p.collarL, JACKET_COLLAR)
    drawPath(p.collarR, JACKET_COLLAR)
    drawPath(p.choker, JACKET, style = Stroke(6f))
    drawPath(p.heart, NEON_PINK)
}

private fun DrawScope.drawFace(p: AvatarPaths) {
    drawPath(p.face, Brush.verticalGradient(listOf(SKIN_TOP, SKIN_BOTTOM), 110f, 292f))
    // Soft shadow cast by the bangs on the forehead.
    clipPath(p.face) {
        translate(0f, 7f) { drawPath(p.bangs, SKIN_SHADE.copy(alpha = 0.8f)) }
    }
}

private fun DrawScope.drawBlush(alpha: Float) {
    drawOval(BLUSH.copy(alpha = alpha * 0.8f), topLeft = Offset(135f, 236f), size = Size(30f, 12f))
    drawOval(BLUSH.copy(alpha = alpha * 0.8f), topLeft = Offset(235f, 236f), size = Size(30f, 12f))
}

/** Draws the LEFT eye. [open] 0..1, gaze offsets in design units. */
private fun DrawScope.drawEye(p: AvatarPaths, open: Float, gx: Float, gy: Float, happyArc: Boolean) {
    if (happyArc && open > 0.5f) {
        drawPath(p.happyEye, LASH, style = Stroke(4f, cap = StrokeCap.Round))
        return
    }
    if (open < 0.15f) {
        drawPath(p.closedEye, LASH, style = Stroke(3.5f, cap = StrokeCap.Round))
        return
    }
    withTransform({ scale(1f, open, pivot = Offset(166f, 207f)) }) {
        drawPath(p.sclera, Color.White)
        clipPath(p.sclera) {
            val cx = 167f + gx
            val cy = 208f + gy
            drawOval(
                Brush.radialGradient(listOf(IRIS_LIGHT, IRIS_MID, IRIS_DARK), center = Offset(cx, cy + 5f), radius = 18f),
                topLeft = Offset(cx - 13f, cy - 16f), size = Size(26f, 32f),
            )
            drawOval(PUPIL, topLeft = Offset(cx - 6f, cy - 7f), size = Size(12f, 16f))
            drawPath(p.eyeShadow, Color.Black.copy(alpha = 0.18f))
            drawCircle(Color.White, radius = 4.5f, center = Offset(cx - 6f, cy - 7f))
            drawCircle(Color.White.copy(alpha = 0.9f), radius = 2f, center = Offset(cx + 6f, cy + 7f))
        }
        drawPath(p.lowerLash, LOWER_LASH, style = Stroke(1.6f, cap = StrokeCap.Round))
    }
    // Upper lash follows the lid down while blinking.
    translate(0f, (1f - open) * 13f) { drawPath(p.upperLash, LASH) }
}

private fun DrawScope.drawBrow(angle: Float, lift: Float) {
    translate(0f, lift) {
        rotate(angle, pivot = Offset(146f, 178f)) {
            val brow = Path().apply { moveTo(146f, 178f); cubicTo(156f, 171f, 170f, 171f, 182f, 175f) }
            drawPath(brow, BROW, style = Stroke(3.2f, cap = StrokeCap.Round))
        }
    }
}

private fun DrawScope.drawMouth(mood: Mood, open: Float, speaking: Boolean) {
    val line = Stroke(2.4f, cap = StrokeCap.Round)
    if (speaking) {
        val h = 3f + open * 12f
        val mouth = Path().apply {
            moveTo(190f, 260f)
            cubicTo(195f, 258.5f, 205f, 258.5f, 210f, 260f)
            cubicTo(208f, 260f + h, 192f, 260f + h, 190f, 260f)
            close()
        }
        drawPath(mouth, MOUTH_IN)
        if (h > 7f) {
            clipPath(mouth) {
                drawOval(TONGUE, topLeft = Offset(193f, 258f + h * 0.55f), size = Size(14f, h * 0.6f))
                drawRect(Color.White, topLeft = Offset(190f, 258f), size = Size(20f, 2.6f))
            }
        }
        drawPath(mouth, LIPS, style = Stroke(1.2f))
        return
    }
    when (mood) {
        Mood.HAPPY -> {
            val m = Path().apply { moveTo(187f, 259f); cubicTo(194f, 263f, 206f, 263f, 213f, 259f); cubicTo(210f, 270f, 190f, 270f, 187f, 259f); close() }
            drawPath(m, LIPS)
            val teeth = Path().apply { moveTo(190f, 260.5f); cubicTo(196f, 263f, 204f, 263f, 210f, 260.5f); lineTo(209f, 262.5f); cubicTo(203f, 264f, 197f, 264f, 191f, 262.5f); close() }
            drawPath(teeth, Color.White)
        }
        Mood.FLIRTY -> {
            val m = Path().apply { moveTo(189f, 262f); cubicTo(196f, 266f, 205f, 265f, 212f, 257f) }
            drawPath(m, LIPS, style = line)
        }
        Mood.SAD -> {
            val m = Path().apply { moveTo(191f, 266f); cubicTo(196f, 262f, 204f, 262f, 209f, 266f) }
            drawPath(m, LIPS, style = line)
        }
        Mood.SURPRISED -> drawOval(MOUTH_IN, topLeft = Offset(195f, 258f), size = Size(10f, 13f))
        Mood.THINKING -> {
            val m = Path().apply { moveTo(193f, 264f); cubicTo(197f, 263f, 203f, 263.5f, 207f, 262f) }
            drawPath(m, LIPS, style = line)
        }
        Mood.POUTY -> {
            val m = Path().apply {
                moveTo(193f, 265f); cubicTo(195f, 261.5f, 199f, 262.5f, 200f, 264f)
                cubicTo(201f, 262.5f, 205f, 261.5f, 207f, 265f)
            }
            drawPath(m, LIPS, style = line)
        }
        Mood.NEUTRAL -> {
            val m = Path().apply { moveTo(189f, 261f); cubicTo(195f, 265f, 205f, 265f, 211f, 261f) }
            drawPath(m, LIPS, style = line)
        }
    }
}

private fun DrawScope.drawHairFront(p: AvatarPaths) {
    val brush = Brush.verticalGradient(listOf(HAIR_FRONT_TOP, HAIR_FRONT_BOTTOM), 82f, 440f)
    drawPath(p.lockL, brush)
    drawPath(p.lockR, brush)
    drawPath(p.bangs, Brush.verticalGradient(listOf(HAIR_FRONT_TOP, HAIR_FRONT_BOTTOM), 82f, 200f))
    drawPath(p.shine1, HAIR_SHINE.copy(alpha = 0.55f), style = Stroke(5f, cap = StrokeCap.Round))
    drawPath(p.shine2, HAIR_SHINE.copy(alpha = 0.4f), style = Stroke(3f, cap = StrokeCap.Round))
}
