package com.pulsepointlabs.sarahmonitor.safety

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.pulsepointlabs.sarahmonitor.core.DiagLog

/**
 * What the safety watch needs from Android, each read fresh, in plain words, with the exact screen that turns it on.
 *
 * 0.76.7: Dec 17 he had to turn "Full screen alerts" back on again and again and had no way to tell which piece was
 * missing. Every item now shows on the Safety page with its own Fix button, and any change is written to the
 * problem log (`safety | needs changed`), so a permission Android takes away (after an update, say) shows up with
 * the time it happened.
 */
object SafetyNeeds {
    enum class Need(val label: String, val why: String) {
        Texting("Send texts", "So your people get the alert"),
        Location("Location", "So the text says where you are"),
        LocationOff("Location with the screen off", "Choose \"Allow all the time\""),
        FullScreen("Full-screen alert", "The check fills the screen, even locked"),
        PopUp("Appear on top", "The check comes up over other apps and on DeX"),
        Notifications("Notifications", "The check's buttons and countdown")
    }

    fun sms(c: Context) = SafetyAlarm.smsAllowed(c)
    fun location(c: Context) = SafetyAlarm.locationAllowed(c)
    fun background(c: Context) = SafetyAlarm.backgroundLocationAllowed(c)
    fun fullScreen(c: Context) = Build.VERSION.SDK_INT < 34 || c.getSystemService(android.app.NotificationManager::class.java)?.canUseFullScreenIntent() == true
    fun popUp(c: Context) = Settings.canDrawOverlays(c)
    fun notifications(c: Context) = androidx.core.app.NotificationManagerCompat.from(c).areNotificationsEnabled()

    /**
     * Android locks texting for apps installed outside the Play Store ("restricted settings") until he allows it once
     * in App info. Asking while it's locked only shows "App was denied access to SMS", so this is checked first.
     */
    fun smsLocked(c: Context): Boolean = !sms(c) && runCatching {
        c.getSystemService(android.app.AppOpsManager::class.java)
            .unsafeCheckOpNoThrow("android:access_restricted_settings", android.os.Process.myUid(), c.packageName) != android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun state(c: Context): Map<Need, Boolean> = runCatching {
        linkedMapOf(
            Need.Texting to sms(c), Need.Location to location(c), Need.LocationOff to background(c),
            Need.FullScreen to fullScreen(c), Need.PopUp to popUp(c), Need.Notifications to notifications(c)
        )
    }.getOrDefault(emptyMap())

    fun missing(c: Context): List<Need> = state(c).filterValues { !it }.keys.toList()

    /** One line for the problem log and the problem report. Pure; unit-tested. */
    fun line(state: Map<Need, Boolean>): String = state.entries.joinToString(" ") { (n, ok) -> "${n.name}=${if (ok) "on" else "OFF"}" }

    /** Writes the needs to the problem log when they differ from the last time they were written ([why] says when). */
    fun logIfChanged(c: Context, why: String) {
        val now = line(state(c))
        val p = c.getSharedPreferences("sarahmonitor_safety_needs", Context.MODE_PRIVATE)
        if (p.getString("last", null) == now) return
        p.edit().putString("last", now).apply()
        DiagLog.add("safety", "needs changed", "when" to why, "now" to now, "watch" to SafetySettings.enabled.value, "people" to SafetySettings.contacts.value.size)
    }

    /** The exact Android screen for one need (runtime ones are asked from the page itself). */
    fun screen(c: Context, n: Need): Intent? {
        val pkg = Uri.fromParts("package", c.packageName, null)
        return when (n) {
            Need.FullScreen -> if (Build.VERSION.SDK_INT >= 34) Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg) else null
            Need.PopUp -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)
            Need.Notifications -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        }
    }
}
