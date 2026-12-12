package com.pulsepointlabs.sarahmonitor.session

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Which microphone voice notes use. With a Bluetooth headset that has a mic (e.g. bone-conduction headphones),
 * Android keeps recording from the phone's own mic unless the headset's call (SCO) link is switched on; this does
 * that for the length of the note and switches it back afterwards. The catch: while the call link is on, the
 * headset drops to call-quality audio for everything (music, Sarah's voice). So the phone's mic is the default
 * for anything long-running, and it's asked for explicitly so a headset mic is never picked up by accident.
 */
object MicRoute {
    /** [external]: a plugged-in mic (USB or wired), e.g. a lav taped to his chest. */
    data class Route(val input: AudioDeviceInfo?, val label: String, val headset: Boolean, val external: Boolean = false)

    private val headsetTypes = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 26 /* TYPE_BLE_HEADSET */)

    /** USB and wired mics: USB device, USB headset, USB accessory, wired headset, line in. */
    val externalTypes = setOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL)

    /**
     * Which mic every listener uses (0.45.0), one setting for all of them. Automatic: a plugged-in USB or wired mic
     * when there is one, else as before (phone mic, or the headset where that's switched on).
     */
    enum class Choice(val label: String, val detail: String) {
        Auto("Automatic", "A plugged-in mic when there is one, else the phone"),
        External("USB / wired mic", "Like a lav on your chest; the phone mic if it's unplugged"),
        Phone("Phone mic", "Always the phone's own mic"),
        Headset("Bluetooth headset", "Headset audio drops to call quality while it listens")
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("sarahmonitor_mic", Context.MODE_PRIVATE)
    val choice = kotlinx.coroutines.flow.MutableStateFlow(Choice.Auto)
    @Volatile private var loaded = false
    fun load(c: Context) {
        if (loaded) return
        loaded = true
        choice.value = runCatching { Choice.valueOf(prefs(c).getString("mic", Choice.Auto.name)!!) }.getOrDefault(Choice.Auto)
    }
    fun setChoice(c: Context, v: Choice) {
        com.pulsepointlabs.sarahmonitor.core.DiagLog.add("mic", "choice", "to" to v.label)
        choice.value = v; prefs(c).edit().putString("mic", v.name).apply()
        // 0.70.4: leaving the headset hangs up its call link right away (music stayed call-quality until a force stop).
        if (v != Choice.Headset) endCallLink(c)
    }

    /** Headset routes open right now; the call link ends when the last one closes. */
    private var headsetOpen = 0

    /** Hangs up the headset's call (SCO) link this app asked for, so music and her voice are full quality again. */
    @Synchronized
    fun endCallLink(c: Context) {
        headsetOpen = 0
        if (Build.VERSION.SDK_INT >= 31) runCatching { c.getSystemService(AudioManager::class.java)?.clearCommunicationDevice() }
    }

    /** The plugged-in mic right now, if any. */
    fun externalMic(c: Context): AudioDeviceInfo? = runCatching {
        c.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull { it.type in externalTypes }
    }.getOrNull()

    /** Plain name for a device ("Samson Go Mic", else what kind it is). */
    fun name(d: AudioDeviceInfo): String = d.productName?.toString()?.takeIf { it.isNotBlank() && !it.equals(android.os.Build.MODEL, true) } ?: when (d.type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired mic"
        else -> "USB mic"
    }

    /** What's heard through, in words, for the settings page. */
    fun describe(c: Context): String {
        load(c)
        val ext = externalMic(c)
        return when (choice.value) {
            Choice.Auto, Choice.External -> ext?.let { "Using ${name(it)}" } ?: if (choice.value == Choice.External) "No USB or wired mic plugged in: using the phone mic" else "Using the phone mic (nothing plugged in)"
            Choice.Phone -> "Using the phone mic"
            Choice.Headset -> "Using the Bluetooth headset mic when it's connected (music is call quality while she listens)"
        }
    }

    // While any mic is open, other apps' media is paused (YouTube, music…): otherwise the speaker is transcribed
    // along with you. Taken once for all open mics and given back when the last one closes. Sarah's own voice
    // and beeps still play (they take short focus of their own and hand it back to this).
    private val openRoutes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Route, Boolean>())
    private var hush: AudioFocusRequest? = null

    @Synchronized
    private fun hold(context: Context, route: Route) {
        if (com.pulsepointlabs.sarahmonitor.audio.OtherAudio.now(context) != null) return // never grab focus from a call or voice chat
        if (!openRoutes.add(route) || openRoutes.size > 1 || Build.VERSION.SDK_INT < 26) return
        val am = context.getSystemService(AudioManager::class.java) ?: return
        hush = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }
            .build().also { runCatching { am.requestAudioFocus(it) } }
    }

    @Synchronized
    private fun letGo(context: Context, route: Route?) {
        if (route == null || !openRoutes.remove(route) || openRoutes.isNotEmpty()) return
        hush?.let { h -> runCatching { context.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(h) } }
        hush = null
    }

    /** [holdMedia]: pause other apps' media while this mic is open (dictation yes; always-on wake listening no). */
    fun open(context: Context, useHeadset: Boolean = VoiceSettings.preferHeadsetMic(context), holdMedia: Boolean = true): Route =
        pick(context, useHeadset).also {
            if (holdMedia) hold(context, it)
            com.pulsepointlabs.sarahmonitor.core.DiagLog.add("mic", "opened", "route" to it.label, "headsetCallLink" to it.headset, "pausesMedia" to holdMedia)
        }

    private fun pick(context: Context, asked: Boolean): Route {
        load(context)
        val am = context.getSystemService(AudioManager::class.java) ?: return Route(null, "Phone mic", false)
        val c = choice.value
        if (c == Choice.Auto || c == Choice.External) externalMic(context)?.let { return Route(it, name(it), false, external = true) }
        // 0.70.4: the headset only when "Bluetooth headset" is picked here. Automatic used to take it too when the
        // hands-free headset switch was on, so music went call-quality while the page said "using the phone mic".
        val useHeadset = c == Choice.Headset
        if (useHeadset && Build.VERSION.SDK_INT >= 31) {
            val comm = runCatching { am.availableCommunicationDevices.firstOrNull { it.type in headsetTypes } }.getOrNull()
            if (comm != null && runCatching { am.setCommunicationDevice(comm) }.getOrDefault(false)) {
                synchronized(this) { headsetOpen++ }
                val input = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == comm.type }
                return Route(input, "Headset mic · ${comm.productName}", true)
            }
        }
        // Not the headset: make sure no call link of ours is left on from before.
        if (synchronized(this) { headsetOpen == 0 } && Build.VERSION.SDK_INT >= 31) runCatching { am.clearCommunicationDevice() }
        val builtIn = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } }.getOrNull()
        return Route(builtIn, "Phone mic", false)
    }

    fun close(context: Context, route: Route?) {
        letGo(context, route)
        if (route?.headset != true || Build.VERSION.SDK_INT < 31) return
        // Only when no other headset route is still open (a restart opened the new one before the old one closed).
        val last = synchronized(this) { headsetOpen = (headsetOpen - 1).coerceAtLeast(0); headsetOpen == 0 }
        if (last) runCatching { context.getSystemService(AudioManager::class.java)?.clearCommunicationDevice() }
    }
}
