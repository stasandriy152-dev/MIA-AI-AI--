package com.mia.ai.ui.avatar

import com.mia.ai.voice.LipFrame

import kotlin.math.exp

/**
 * Connects the real speech audio to the mouth.
 *
 * [com.mia.ai.voice.TtsManager] renders every reply to audio, measures its loudness every 20 ms and follows
 * the actual playback position, so [LipFrame] is in sync with what is heard (and drops to silence when the
 * audio stops). This controller decides what the model can show with it:
 *  - [Mode.VISEMES]: Oculus/RPM viseme targets (`viseme_aa`, `viseme_O`, ...) — mouth shapes per sound;
 *  - [Mode.ARKIT]: ARKit mouth targets (`jawOpen`, `mouthFunnel`, `mouthPucker`, ...) — approximated shapes;
 *  - [Mode.JAW]: only `jawOpen`/`mouthOpen` — the mouth opens with loudness (basic volume lip sync);
 *  - [Mode.NONE]: the model has no mouth targets or jaw bone, so the mouth cannot move. The voice level is
 *    still used by the body (speech beats), but nothing pretends to be a moving mouth.
 */
class SofiaLipSyncController(shapes: Set<Shape>) {
    enum class Mode { VISEMES, ARKIT, JAW, NONE }

    val mode: Mode = when {
        shapes.any { it.isViseme && it != Shape.V_SIL } -> Mode.VISEMES
        Shape.MOUTH_FUNNEL in shapes || Shape.MOUTH_PUCKER in shapes -> Mode.ARKIT
        Shape.JAW_OPEN in shapes -> Mode.JAW
        else -> Mode.NONE
    }

    /** Smoothed loudness 0..1 of Sofia's voice, for body motion. */
    var voiceLevel = 0f
        private set

    private var last = LipFrame.SILENT

    /** Feed the current frame from the audio; returns the frame to apply to the face. */
    fun update(dt: Float, frame: LipFrame, speaking: Boolean): LipFrame {
        val f = if (speaking) frame else LipFrame.SILENT
        val k = 1f - exp(-dt.coerceIn(0f, 0.1f) * 16f)
        voiceLevel += (f.level - voiceLevel) * k
        last = f
        return f
    }

    val current: LipFrame get() = last
}
