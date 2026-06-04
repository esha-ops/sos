package com.example.flutter_app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {

    companion object {
        private const val METHOD_CHANNEL = "com.example.flutter_app/power_button"
        private const val EVENT_CHANNEL  = "com.example.flutter_app/power_button_events"
        private const val SMS_PERMISSION_CODE = 101
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // ── Method Channel ────────────────────────────────────────────────────
        MethodChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            METHOD_CHANNEL
        ).setMethodCallHandler { call, result ->
            when (call.method) {

                "requestSmsPermission" -> {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        // Request SEND_SMS at runtime (required on Android 6+)
                        ActivityCompat.requestPermissions(
                            this,
                            arrayOf(Manifest.permission.SEND_SMS),
                            SMS_PERMISSION_CODE
                        )
                    }
                    result.success(null)
                }

                "startService" -> {
                    startPowerButtonService()
                    result.success(null)
                }

                "stopService" -> {
                    stopService(Intent(this, PowerButtonService::class.java))
                    result.success(null)
                }

                // Used by the manual TRIGGER SOS button in the Flutter UI
                "sendSMS" -> {
                    val phone   = call.argument<String>("phone")   ?: ""
                    val message = call.argument<String>("message") ?: ""
                    try {
                        sendDirectSMS(phone, message)
                        result.success(true)
                    } catch (e: Exception) {
                        result.error("SMS_ERROR", e.message, null)
                    }
                }

                else -> result.notImplemented()
            }
        }

        // ── Event Channel ─────────────────────────────────────────────────────
        // Receives "POWER_BUTTON_DOUBLE_PRESS" events from PowerButtonService
        EventChannel(
            flutterEngine.dartExecutor.binaryMessenger,
            EVENT_CHANNEL
        ).setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                PowerButtonService.eventSink = events
            }
            override fun onCancel(arguments: Any?) {
                PowerButtonService.eventSink = null
            }
        })
    }

    /**
     * Sends an SMS directly using Android SmsManager — no UI, no prompts.
     * Long messages are split into multipart SMS automatically.
     */
    private fun sendDirectSMS(phone: String, message: String) {
        val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        val parts = smsManager.divideMessage(message)
        if (parts.size == 1) {
            smsManager.sendTextMessage(phone, null, message, null, null)
        } else {
            smsManager.sendMultipartTextMessage(phone, null, parts, null, null)
        }
    }

    private fun startPowerButtonService() {
        val intent = Intent(this, PowerButtonService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
