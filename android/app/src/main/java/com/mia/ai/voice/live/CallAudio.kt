package com.mia.ai.voice.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Puts the phone into "voice call" audio mode for the live conversation: hardware echo cancellation,
 * audio focus, and Sofia's voice on the loudspeaker (or on headphones / Bluetooth when connected) instead
 * of the quiet earpiece. Everything is restored when the call ends.
 */
class CallAudio(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var previousMode = AudioManager.MODE_NORMAL
    private var focus: AudioFocusRequest? = null
    private var active = false

    fun start() {
        if (active || am == null) return
        active = true
        previousMode = am.mode
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .build()
            .also { runCatching { am.requestAudioFocus(it) } }
        runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
        route()
    }

    /** Headset / Bluetooth if connected, otherwise the loudspeaker. */
    fun route() {
        val m = am ?: return
        if (!active) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = m.availableCommunicationDevices
                val headset = devices.firstOrNull { it.type in HEADSET_TYPES || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
                val target = headset ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (target != null) m.setCommunicationDevice(target)
            } else {
                val headset = m.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSET_TYPES }
                @Suppress("DEPRECATION")
                m.isSpeakerphoneOn = !headset
            }
        }
    }

    fun stop() {
        val m = am ?: return
        if (!active) return
        active = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) m.clearCommunicationDevice()
            else @Suppress("DEPRECATION") { m.isSpeakerphoneOn = false }
        }
        runCatching { m.mode = previousMode }
        focus?.let { runCatching { m.abandonAudioFocusRequest(it) } }
        focus = null
    }

    private companion object {
        val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}
