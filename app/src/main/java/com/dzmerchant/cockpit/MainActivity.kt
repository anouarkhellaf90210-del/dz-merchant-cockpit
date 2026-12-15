package com.dzmerchant.cockpit

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val OVERLAY_REQ_CODE = 5432
    private val RINGTONE_REQ_CODE = 5433
    private var pendingStore: String = ""
    private var pendingPairToken: String = ""
    private var pendingOwnerPin: String = ""
    private var secretTapCount = 0
    private var lastSecretTapMs = 0L
    private var clipboardCheckedOnFocus = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 5433)
                }
            } catch (_: Exception) {}
        }

        if (intent?.action == "ACTION_PICK_RINGTONE") {
            openPhoneRingtonePicker()
            return
        }

        val prefs = getSharedPreferences("dz_merchant_cockpit_prefs", Context.MODE_PRIVATE)
        val dlStore = (intent?.data?.getQueryParameter("store") ?: intent?.data?.getQueryParameter("slug") ?: "").trim()
        val dlPt = (intent?.data?.getQueryParameter("pt") ?: intent?.data?.getQueryParameter("pair_token") ?: "").trim()
        val dlOwnerPin = (intent?.data?.getQueryParameter("owner_pin") ?: "").trim()
        val existingOwnerPin = prefs.getString("owner_master_pin", "")?.trim() ?: ""

        if (dlOwnerPin.isNotBlank()) {
            prefs.edit().putString("owner_master_pin", dlOwnerPin).apply()
            pendingOwnerPin = dlOwnerPin
            pendingStore = if (dlStore.isNotBlank()) dlStore else "all"
        } else if (dlStore.isNotBlank() && dlStore != "all" && dlPt.isNotBlank()) {
            if (existingOwnerPin.isNotBlank()) {
                // SOVEREIGN_OWNER_SHIELD: preserve owner_master_pin AND store pair_token fallback
                prefs.edit()
                    .putString("bound_store_slug", dlStore)
                    .putString("bound_pair_token", dlPt)
                    .apply()
                pendingOwnerPin = existingOwnerPin
                pendingStore = dlStore
                pendingPairToken = dlPt
            } else {
                prefs.edit()
                    .putString("bound_store_slug", dlStore)
                    .putString("bound_pair_token", dlPt)
                    .apply()
                pendingStore = dlStore
                pendingPairToken = dlPt
            }
        } else {
            pendingOwnerPin = prefs.getString("owner_master_pin", "")?.trim() ?: ""
            pendingStore = prefs.getString("bound_store_slug", "")?.trim() ?: ""
            pendingPairToken = prefs.getString("bound_pair_token", "")?.trim() ?: ""
        }

        val isBound = isDeviceBound()
        val isNewOrderEvent = intent?.data?.getQueryParameter("event") == "new_order" ||
            intent?.getBooleanExtra("from_fcm", false) == true
        val forceOpen = isNewOrderEvent ||
            intent?.data?.getQueryParameter("open") == "1" ||
            intent?.getBooleanExtra("force_open", false) == true ||
            intent?.action == Intent.ACTION_MAIN

        if (isBound && checkOverlayPermission()) {
            startCockpitService(
                store = if (pendingOwnerPin.isNotBlank()) pendingStore.ifBlank { "all" } else pendingStore,
                pairToken = pendingPairToken,
                ownerPin = pendingOwnerPin,
                forceOpen = forceOpen,
                expand = isNewOrderEvent || intent?.getBooleanExtra("expand", false) == true,
                playChime = isNewOrderEvent || intent?.getBooleanExtra("play_chime", false) == true,
                fresh = isNewOrderEvent || intent?.getBooleanExtra("fresh", false) == true,
                fromFcm = intent?.getBooleanExtra("from_fcm", false) == true
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && intent?.action == Intent.ACTION_MAIN) {
                try {
                    val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
                        val batIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:" + packageName)
                        }
                        startActivity(batIntent)
                    }
                } catch (_: Exception) {}
            }
            finish()
            if (isNewOrderEvent) {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
            return
        }

        renderSetupUi(isBound)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !clipboardCheckedOnFocus && !isDeviceBound()) {
            clipboardCheckedOnFocus = true
            val prefs = getSharedPreferences("dz_merchant_cockpit_prefs", Context.MODE_PRIVATE)
            if (tryAutoPairFromClipboard(prefs)) {
                Toast.makeText(this, "✅ تم ربط الكبسولة بمتجرك تلقائياً", Toast.LENGTH_SHORT).show()
                if (checkOverlayPermission()) {
                    startCockpitService(pendingStore, pendingPairToken, "", forceOpen = true)
                    finish()
                } else {
                    renderSetupUi(true)
                }
            }
        }
    }

    private fun isDeviceBound(): Boolean {
        return pendingOwnerPin.isNotBlank() ||
            (pendingStore.isNotBlank() && pendingStore != "all" && pendingPairToken.isNotBlank())
    }

    private fun tryAutoPairFromClipboard(prefs: android.content.SharedPreferences): Boolean {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
            if (!clipText.startsWith("DZMERCHANT|")) return false
            val parts = clipText.split("|").map { it.trim() }.filter { it.isNotEmpty() }
            val slug = parts.getOrNull(1) ?: return false
            val pt = when {
                parts.size >= 4 && parts[3].startsWith("sp1.") -> parts[3]
                parts.size >= 3 && parts[2].startsWith("sp1.") -> parts[2]
                else -> ""
            }
            if (slug.isBlank() || slug == "all" || pt.isBlank()) return false
            prefs.edit()
                .putString("bound_store_slug", slug)
                .putString("bound_pair_token", pt)
                .remove("owner_master_pin")
                .apply()
            pendingStore = slug
            pendingPairToken = pt
            pendingOwnerPin = ""
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun renderSetupUi(isBound: Boolean) {
        val prefs = getSharedPreferences("dz_merchant_cockpit_prefs", Context.MODE_PRIVATE)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(56, 56, 56, 56)
            setBackgroundColor(0xFF09090B.toInt())
        }

        val title = TextView(this).apply {
            text = "كبسولة القيادة الفورية للتاجر 👑"
            textSize = 20f
            setTextColor(0xFFFBBF24.toInt())
            gravity = Gravity.CENTER
            setOnClickListener {
                val now = System.currentTimeMillis()
                if (now - lastSecretTapMs > 2500L) secretTapCount = 0
                lastSecretTapMs = now
                secretTapCount++
                if (secretTapCount >= 5) {
                    secretTapCount = 0
                    showSecretOwnerPinDialog(prefs)
                }
            }
        }
        layout.addView(title)

        if (!isBound) {
            val desc = TextView(this).apply {
                text = "سجّل الدخول ببيانات متجرك مرة واحدة فقط لتصلك طلبيات متجرك فوراً بخصوصية تامة."
                textSize = 13f
                setTextColor(0xFFA1A1AA.toInt())
                gravity = Gravity.CENTER
                setPadding(0, 20, 0, 32)
            }
            layout.addView(desc)

            val emailInput = EditText(this).apply {
                hint = "البريد الإلكتروني أو اسم رابط المتجر"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                setHintTextColor(0xFF71717A.toInt())
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundColor(0xFF18181B.toInt())
                setPadding(30, 26, 30, 26)
            }
            layout.addView(emailInput)

            val spacer1 = TextView(this).apply { text = ""; textSize = 6f }
            layout.addView(spacer1)

            val passInput = EditText(this).apply {
                hint = "كلمة مرور المتجر"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setHintTextColor(0xFF71717A.toInt())
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundColor(0xFF18181B.toInt())
                setPadding(30, 26, 30, 26)
            }
            layout.addView(passInput)

            val spacer2 = TextView(this).apply { text = ""; textSize = 10f }
            layout.addView(spacer2)

            val loginBtn = Button(this).apply {
                text = "دخول وتشغيل كبسولة متجري 👑"
                setBackgroundColor(0xFFF59E0B.toInt())
                setTextColor(0xFF000000.toInt())
                setOnClickListener {
                    val em = emailInput.text.toString().trim()
                    val pw = passInput.text.toString().trim()
                    if (em.isBlank() || pw.isBlank()) {
                        Toast.makeText(this@MainActivity, "يرجى إدخال البريد الإلكتروني وكلمة المرور", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    isEnabled = false
                    text = "جارٍ التحقق من متجرك..."
                    Thread {
                        val res = CockpitApiClient.mobileLogin(em, pw)
                        runOnUiThread {
                            isEnabled = true
                            text = "دخول وتشغيل كبسولة متجري 👑"
                            if (res != null) {
                                val (slug, pt) = res
                                prefs.edit()
                                    .putString("bound_store_slug", slug)
                                    .putString("bound_pair_token", pt)
                                    .remove("owner_master_pin")
                                    .apply()
                                pendingStore = slug
                                pendingPairToken = pt
                                pendingOwnerPin = ""
                                Toast.makeText(this@MainActivity, "✅ تم ربط كبسولة متجرك بنجاح", Toast.LENGTH_SHORT).show()
                                if (checkOverlayPermission()) {
                                    startCockpitService(slug, pt, "", forceOpen = true)
                                    finish()
                                } else {
                                    renderSetupUi(true)
                                }
                            } else {
                                val errMsg = CockpitApiClient.lastLoginError.ifBlank { "بيانات الدخول غير صحيحة" }
                                Toast.makeText(this@MainActivity, errMsg, Toast.LENGTH_LONG).show()
                            }
                        }
                    }.start()
                }
            }
            layout.addView(loginBtn)
        } else {
            val desc = TextView(this).apply {
                text = "يرجى منح إذن «الظهور فوق التطبيقات» لتتمكن كبسولة متجرك من الطفو واستقبال الطلبات الحية فوق شاشتك."
                textSize = 13f
                setTextColor(0xFFA1A1AA.toInt())
                gravity = Gravity.CENTER
                setPadding(0, 30, 0, 50)
            }
            val btn = Button(this).apply {
                text = "منح الإذن وتشغيل كبسولة التاجر 👑"
                setBackgroundColor(0xFFF59E0B.toInt())
                setTextColor(0xFF000000.toInt())
                setOnClickListener { requestOverlayPermission() }
            }
            layout.addView(desc)
            layout.addView(btn)
        }

        setContentView(layout)
    }

    private fun showSecretOwnerPinDialog(prefs: android.content.SharedPreferences) {
        val pinInput = EditText(this).apply {
            hint = "رمز المالك السري (Owner PIN)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("وضع المالك السيادي 🔐")
            .setMessage("أدخل رمز المالك لتفعيل متابعة جميع متاجر المنصة على هذا الهاتف فقط:")
            .setView(pinInput)
            .setPositiveButton("تفعيل") { _, _ ->
                val pin = pinInput.text.toString().trim()
                if (pin.length >= 4) {
                    prefs.edit().putString("owner_master_pin", pin).apply()
                    pendingOwnerPin = pin
                    pendingStore = "all"
                    Toast.makeText(this, "👑 تم تفعيل وضع المالك السيادي", Toast.LENGTH_SHORT).show()
                    if (checkOverlayPermission()) {
                        startCockpitService("all", "", pin, forceOpen = true)
                        finish()
                    } else {
                        renderSetupUi(true)
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun openPhoneRingtonePicker() {
        try {
            val prefs = getSharedPreferences("dz_merchant_cockpit_prefs", Context.MODE_PRIVATE)
            val currentUri = prefs.getString("custom_ringtone_uri", null)
            val pickerIntent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
                putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "اختر نغمة رنين الطلبات للكبسولة")
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                if (!currentUri.isNullOrBlank()) {
                    putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(currentUri))
                }
            }
            startActivityForResult(pickerIntent, RINGTONE_REQ_CODE)
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر فتح منتقي النغمات", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun checkOverlayPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, OVERLAY_REQ_CODE)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == OVERLAY_REQ_CODE) {
            if (checkOverlayPermission()) {
                startCockpitService(
                    store = if (pendingOwnerPin.isNotBlank()) pendingStore.ifBlank { "all" } else pendingStore,
                    pairToken = pendingPairToken,
                    ownerPin = pendingOwnerPin,
                    forceOpen = true
                )
                finish()
            } else {
                Toast.makeText(this, "يلزم تفعيل الإذن لتشغيل كبسولة التاجر", Toast.LENGTH_SHORT).show()
            }
        } else if (requestCode == RINGTONE_REQ_CODE) {
            if (resultCode == Activity.RESULT_OK) {
                val uri: Uri? = data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                if (uri != null) {
                    val title = try {
                        RingtoneManager.getRingtone(this, uri)?.getTitle(this) ?: "نغمة الهاتف"
                    } catch (_: Exception) {
                        "نغمة الهاتف"
                    }
                    getSharedPreferences("dz_merchant_cockpit_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putString("ringtone_mode", "custom_uri")
                        .putString("custom_ringtone_uri", uri.toString())
                        .putString("custom_ringtone_title", title)
                        .apply()

                    Toast.makeText(this, "🎵 تم اعتماد النغمة: $title", Toast.LENGTH_SHORT).show()
                    val svcIntent = Intent(this, MerchantCockpitService::class.java).apply {
                        putExtra("force_open", true)
                        putExtra("play_chime", true)
                    }
                    startService(svcIntent)
                }
            }
            finish()
        }
    }

    private fun startCockpitService(
        store: String,
        pairToken: String = "",
        ownerPin: String = "",
        forceOpen: Boolean = false,
        expand: Boolean = false,
        playChime: Boolean = false,
        fresh: Boolean = false,
        fromFcm: Boolean = false
    ) {
        val intent = Intent(this, MerchantCockpitService::class.java).apply {
            putExtra("store", store)
            if (pairToken.isNotBlank()) putExtra("pair_token", pairToken)
            if (ownerPin.isNotBlank()) putExtra("owner_pin", ownerPin)
            putExtra("force_open", forceOpen)
            if (expand) putExtra("expand", true)
            if (playChime) putExtra("play_chime", true)
            if (fresh) putExtra("fresh", true)
            if (fromFcm) putExtra("from_fcm", true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                startForegroundService(intent)
            } catch (_: Exception) {
                startService(intent)
            }
        } else {
            startService(intent)
        }
    }
}
