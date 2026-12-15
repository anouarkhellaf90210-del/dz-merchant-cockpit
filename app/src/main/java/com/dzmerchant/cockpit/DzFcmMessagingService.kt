package com.dzmerchant.cockpit

import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class DzFcmMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        registerDeviceToken(applicationContext, token, force = true)
    }

    private fun fireDirectFcmUrgentAlert(slug: String, customerName: String, total: String) {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            @Suppress("DEPRECATION")
            val wl = pm?.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "dzmerchant:FcmDirectWakeup"
            )
            wl?.acquire(10_000L)
        } catch (_: Exception) {}

        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager ?: return
            val alertChannelId = "dz_merchant_urgent_order_alerts_v2"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(alertChannelId) == null) {
                    val chan = android.app.NotificationChannel(
                        alertChannelId,
                        "تنبيهات الطلبيات الجديدة الفورية 👑",
                        android.app.NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "إشعارات صوتية وبصرية فورية فوق شاشة القفل عند وصول طلبية جديدة"
                        enableLights(true)
                        enableVibration(true)
                        vibrationPattern = longArrayOf(0, 300, 150, 300, 150, 500)
                        lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    }
                    nm.createNotificationChannel(chan)
                }
            }

            val openIntent = Intent(this, MainActivity::class.java).apply {
                data = android.net.Uri.parse("dzmerchant://cockpit?event=new_order&open=1")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            } else {
                android.app.PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = android.app.PendingIntent.getActivity(this, 50001, openIntent, piFlags)

            val titleText = if (total.isNotBlank()) {
                "🛍️ طلبية جديدة • " + total + " د.ج"
            } else {
                "👑 طلبية جديدة وصلت المتجر الآن!"
            }
            val bodyText = if (customerName.isNotBlank()) {
                "👤 " + customerName + (if (slug.isNotBlank()) " | 🏪 " + slug else "") + " — اضغط لفتح الكبسولة فوراً"
            } else {
                "اضغط هنا لفتح كبسولة التاجر وتأكيد الطلبية فوراً"
            }

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.app.Notification.Builder(this, alertChannelId)
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(this)
                    .setPriority(android.app.Notification.PRIORITY_MAX)
                    .setDefaults(android.app.Notification.DEFAULT_ALL)
            }
            builder.setContentTitle(titleText)
                .setContentText(bodyText)
                .setStyle(android.app.Notification.BigTextStyle().bigText(bodyText))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setFullScreenIntent(pendingIntent, true)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                builder.setCategory(android.app.Notification.CATEGORY_CALL)
                builder.setVisibility(android.app.Notification.VISIBILITY_PUBLIC)
            }
            nm.notify(50001, builder.build())
        } catch (_: Exception) {}
    }

    private fun playFallbackFcmChime() {
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 220, 100, 320), -1))
            } else {
                @Suppress("DEPRECATION")
                vib?.vibrate(400)
            }
            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_NOTIFICATION, 100)
            tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 350)
        } catch (_: Exception) {}
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val slug = message.data["store_slug"] ?: ""
        val customerName = message.data["customer_name"] ?: ""
        val total = message.data["total"] ?: ""

        // Step 1: Fire instant 0ms lockscreen notification + WakeLock BEFORE FGS
        fireDirectFcmUrgentAlert(slug, customerName, total)

        // Step 2: Launch floating capsule service with fallback chime if OS blocks FGS
        try {
            val srvIntent = Intent(this, MerchantCockpitService::class.java).apply {
                if (slug.isNotBlank()) putExtra("store", slug)
                putExtra("expand", true)
                putExtra("force_open", true)
                putExtra("play_chime", true)
                putExtra("fresh", true)
                putExtra("from_fcm", true)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(srvIntent)
            } else {
                startService(srvIntent)
            }
        } catch (_: Exception) {
                try {
                    val fallbackIntent = Intent(this, MainActivity::class.java).apply {
                        data = android.net.Uri.parse("dzmerchant://cockpit?event=new_order&open=1")
                        putExtra("from_fcm", true)
                        putExtra("force_open", true)
                        putExtra("expand", true)
                        putExtra("play_chime", true)
                        putExtra("fresh", true)
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                        )
                    }
                    startActivity(fallbackIntent)
                } catch (_: Exception) {
                    playFallbackFcmChime()
                }
            }
    }

    companion object {
        private const val SYNC_TTL_MS = 24L * 60L * 60L * 1000L

        fun syncCurrentToken(context: Context, force: Boolean = false) {
            try {
                FirebaseMessaging.getInstance().token.addOnSuccessListener { tok ->
                    if (!tok.isNullOrBlank()) registerDeviceToken(context, tok, force = force)
                }
            } catch (_: Exception) {}
        }

        fun registerDeviceToken(context: Context, fcmToken: String, force: Boolean = false) {
            Thread {
                try {
                    val prefs = context.getSharedPreferences("dz_merchant_cockpit_prefs", Context.MODE_PRIVATE)
                    val ownerPin = CockpitApiClient.activeOwnerPin.ifBlank {
                        prefs.getString("owner_master_pin", "")?.trim() ?: ""
                    }
                    val boundSlug = prefs.getString("bound_store_slug", "")?.trim() ?: ""
                    val pairToken = CockpitApiClient.activePairToken.ifBlank {
                        prefs.getString("bound_pair_token", "")?.trim() ?: ""
                    }

                    val isOwner = ownerPin.isNotBlank()
                    val effectiveSlug = if (isOwner) "global" else boundSlug
                    if (!isOwner && (effectiveSlug.isBlank() || pairToken.isBlank())) {
                        return@Thread
                    }

                    val sig = "$fcmToken|$effectiveSlug|${if (isOwner) "owner" else "merchant"}"
                    val lastSig = prefs.getString("fcm_last_synced_sig", "") ?: ""
                    val lastAt = prefs.getLong("fcm_last_synced_at", 0L)
                    if (!force && sig == lastSig && (System.currentTimeMillis() - lastAt) < SYNC_TTL_MS) {
                        return@Thread
                    }

                    fun postFcmToken(useOwner: Boolean, targetSlug: String): Int {
                        val payload = JSONObject().apply {
                            put("device_token", fcmToken)
                            put("role", "merchant")
                            put("store_slug", targetSlug)
                            put("tracking_token", "merchant")
                            if (!useOwner && pairToken.isNotBlank()) {
                                put("pair_token", pairToken)
                            }
                        }
                        val conn = (URL("https://elitemarketdz.top/api/push/fcm-token").openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 5000
                            readTimeout = 5000
                            doOutput = true
                            setRequestProperty("Content-Type", "application/json")
                            setRequestProperty("X-Dz-App-Ver", "2")
                            setRequestProperty("X-Cockpit-Secret", BuildConfig.COCKPIT_APP_SECRET)
                            if (useOwner) {
                                setRequestProperty("X-Owner-Pin", ownerPin)
                            } else if (pairToken.isNotBlank()) {
                                setRequestProperty("X-Store-Pair-Token", pairToken)
                            }
                        }
                        OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }
                        val resCode = conn.responseCode
                        conn.disconnect()
                        return resCode
                    }

                    var code = postFcmToken(useOwner = isOwner, targetSlug = effectiveSlug)
                    if (code !in 200..299 && isOwner && boundSlug.isNotBlank() && boundSlug != "all" && pairToken.isNotBlank()) {
                        // Automatic store pair_token fallback if saved owner_master_pin is rejected (401/403)
                        code = postFcmToken(useOwner = false, targetSlug = boundSlug)
                    }
                    if (code in 200..299) {
                        prefs.edit()
                            .putString("fcm_last_synced_sig", sig)
                            .putLong("fcm_last_synced_at", System.currentTimeMillis())
                            .apply()
                    }
                } catch (_: Exception) {}
            }.start()
        }
    }
}
