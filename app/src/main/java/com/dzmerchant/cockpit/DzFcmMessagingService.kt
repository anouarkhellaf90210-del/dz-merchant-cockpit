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

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        try {
            val slug = message.data["store_slug"] ?: ""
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
        } catch (_: Exception) {}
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

                    val payload = JSONObject().apply {
                        put("device_token", fcmToken)
                        put("role", "merchant")
                        put("store_slug", effectiveSlug)
                        put("tracking_token", "merchant")
                        if (!isOwner && pairToken.isNotBlank()) {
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
                        if (isOwner) {
                            setRequestProperty("X-Owner-Pin", ownerPin)
                        } else if (pairToken.isNotBlank()) {
                            setRequestProperty("X-Store-Pair-Token", pairToken)
                        }
                    }
                    OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }
                    val code = conn.responseCode
                    conn.disconnect()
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
