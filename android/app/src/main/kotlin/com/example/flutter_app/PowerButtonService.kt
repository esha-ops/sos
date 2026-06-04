package com.example.flutter_app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.NotificationCompat
import io.flutter.plugin.common.EventChannel

class PowerButtonService : Service() {

    private var screenStateReceiver: BroadcastReceiver? = null
    private var lastScreenOffTime: Long = 0
    private val doublePressWindowMs = 2000L

    companion object {
        const val CHANNEL_ID = "sos_power_button_channel"
        const val NOTIFICATION_ID = 1001
        private const val TAG = "PowerButtonService"

        // Flutter's shared_preferences stores keys with "flutter." prefix
        private const val PREFS_NAME = "FlutterSharedPreferences"
        private const val CONTACTS_KEY = "flutter.contacts"

        // EventSink for notifying Flutter UI (best-effort; may be null when screen is off)
        @Volatile
        var eventSink: EventChannel.EventSink? = null

        private val mainHandler = Handler(Looper.getMainLooper())
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        registerScreenReceiver()
        Log.d(TAG, "PowerButtonService started")
    }

    private fun registerScreenReceiver() {
        screenStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    val now = System.currentTimeMillis()
                    val elapsed = now - lastScreenOffTime

                    if (lastScreenOffTime != 0L && elapsed <= doublePressWindowMs) {
                        lastScreenOffTime = 0L
                        Log.d(TAG, "Double power-button press detected!")

                        // 1. Notify Flutter UI if it's active (best-effort)
                        mainHandler.post {
                            eventSink?.success("POWER_BUTTON_DOUBLE_PRESS")
                        }

                        // 2. Always trigger SOS natively — works even when screen is off
                        triggerSOSNative(context ?: applicationContext)
                    } else {
                        lastScreenOffTime = now
                    }
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        registerReceiver(screenStateReceiver, filter)
    }

    /**
     * Fully native SOS: reads contacts from SharedPreferences, gets last known
     * location, and sends SMS directly — no Flutter required.
     */
    private fun triggerSOSNative(context: Context) {
        Thread {
            try {
                val contacts = getEmergencyContacts(context)
                if (contacts.isEmpty()) {
                    Log.w(TAG, "No emergency contacts saved — SOS aborted")
                    return@Thread
                }

                val location = getLastKnownLocation(context)
                val message = if (location != null) {
                    "EMERGENCY! My location: http://maps.google.com/?q=${location.latitude},${location.longitude}"
                } else {
                    "EMERGENCY! SOS triggered. Unable to get location."
                }

                Log.d(TAG, "Sending SOS to ${contacts.size} contact(s): $message")
                sendSMSToAll(contacts, message)

                // Show a notification confirming SOS was sent
                showSOSSentNotification(contacts.size)

            } catch (e: Exception) {
                Log.e(TAG, "SOS native trigger failed: ${e.message}", e)
            }
        }.start()
    }

    /** Reads the list of emergency contacts saved by Flutter's shared_preferences. */
    private fun getEmergencyContacts(context: Context): List<String> {
        val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // Flutter encodes StringList as a JSON array string: ["num1","num2"]
        val raw = prefs.getString(CONTACTS_KEY, null) ?: return emptyList()
        return try {
            // Strip brackets and quotes, split by comma
            raw.trim('[', ']')
                .split(",")
                .map { it.trim().trim('"') }
                .filter { it.isNotBlank() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse contacts: $raw", e)
            emptyList()
        }
    }

    /** Gets the last known GPS or network location — fast, no callback needed. */
    private fun getLastKnownLocation(context: Context): Location? {
        return try {
            val lm = context.getSystemService(LOCATION_SERVICE) as LocationManager
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.FUSED_PROVIDER
            )
            providers.mapNotNull { provider ->
                try { lm.getLastKnownLocation(provider) } catch (_: Exception) { null }
            }.maxByOrNull { it.time } // most recent fix
        } catch (e: Exception) {
            Log.e(TAG, "Location error: ${e.message}")
            null
        }
    }

    /** Sends SMS to all contacts using Android's SmsManager — silent, no UI. */
    private fun sendSMSToAll(contacts: List<String>, message: String) {
        val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }

        for (contact in contacts) {
            try {
                val parts = smsManager.divideMessage(message)
                if (parts.size == 1) {
                    smsManager.sendTextMessage(contact, null, message, null, null)
                } else {
                    smsManager.sendMultipartTextMessage(contact, null, parts, null, null)
                }
                Log.d(TAG, "SMS sent to $contact")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to send SMS to $contact: ${e.message}")
            }
        }
    }

    private fun showSOSSentNotification(count: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("🚨 SOS Sent!")
            .setContentText("Emergency SMS sent to $count contact${if (count == 1) "" else "s"}")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify(NOTIFICATION_ID + 1, notification)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SOS Power Button Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Listens for double power-button press to trigger SOS"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, tapIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SOS Guard Active")
            .setContentText("Double-press power button to send SOS")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        super.onDestroy()
        screenStateReceiver?.let {
            try { unregisterReceiver(it) } catch (_: IllegalArgumentException) {}
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
