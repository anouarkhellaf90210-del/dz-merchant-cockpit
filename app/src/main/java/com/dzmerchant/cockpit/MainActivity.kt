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

        // 1) Read deep-link parameters (store + signed pt OR owner_pin)
        val dlStore = (intent?.data?.getQueryParameter("store") ?: intent?.data?.getQueryParameter("slug") ?: "").trim()
        val dlPt = (intent?.data?.getQueryParameter("pt") ?: intent?.data?.getQueryParameter("pair_token") ?: "").trim()
        val dlOwnerPin = (intent?.data?.getQueryParameter("owner_pin") ?: "").trim()

        if (dlOwnerPin.isNotBlank()) {
            prefs.edit().putString("owner_master_pin", dlOwnerPin).apply()
            pendingOwnerPin = dlOwnerPin
            pendingStore = if (dlStore.isNotBlank()) dlStore else "all"
        } else if (dlStore.isNotBlank() && dlStore != "all" && dlPt.isNotBlank()) {
            prefs.edit()
                .putString("bound_store_slug", dlStore)
                .putString("bound_pair_token", dlPt)
                .remove("owner_master_pin")
                .apply()
            pendingStore = dlStore
            pendingPairToken = dlPt
        } else {
            // 2) Load persisted binding
            pendingOwnerPin = prefs.getString("owner_master_pin", "")?.trim() ?: ""
            pendingStore = prefs.getString("bound_store_slug", "")?.trim() ?: ""
            pendingPairToken = prefs.getString("bound_pair_token", "")?.trim() ?: ""

            // 3) Auto-pair from clipboard if freshly downloaded from Merchant Dashboard
            if (pendingOwnerPin.isBlank() && (pendingStore.isBlank() || pendingPairToken.isBlank())) {
                tryAutoPairFromClipboard(prefs)
            }
        }

        val isBound = pendingOwnerPin.isNotBlank() || (pendingStore.isNotBlank() && pendingStore != "all" && pendingPairToken.isNotBlank())
        val forceOpen = intent?.data?.getQueryParameter("event") == "new_order" ||
            intent?.data?.getQueryParameter("open") == "1" ||
            intent?.action == Intent.ACTION_MAIN

        if (isBound && checkOverlayPermission()) {
            startCockpitService(
                store = if (pendingOwnerPin.isNotBlank()) "all" else pendingStore,
                pairToken = pendingPairToken,
                ownerPin = pendingOwnerPin,
                forceOpen = forceOpen
            )
            finish()
            return
        }

        renderSetupUi(isBound)
    }

    private fun tryAutoPairFromClipboard(prefs: android.content.SharedPreferences): Boolean {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
            parseAndSavePairCode(clipText, prefs)
        } catch (_: Exception) {
            false
        }
    }

    private fun parseAndSavePairCode(rawCode: String, prefs: android.content.SharedPreferences): Boolean {
        val clean = rawCode.trim()
        if (!clean.startsWith("DZMERCHANT|")) return false
        val parts = clean.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        // Supported formats:
        // DZMERCHANT|<slug>|<origin>|<pt>  OR  DZMERCHANT|<slug>|<pt>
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
        return true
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
            textSize = 19f
            setTextColor(0xFFFBBF24.toInt())
            gravity = Gravity.CENTER
            // Secret Owner Multi-Store Mode trigger (5 taps on title)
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
                text = "اربط الكبسولة بمتجرك بضغطة واحدة لتستقبل طلبيات متجرك فقط بخصوصية تامة."
                textSize = 13f
                setTextColor(0xFFA1A1AA.toInt())
                gravity = Gravity.CENTER
                setPadding(0, 24, 0, 32)
            }
            layout.addView(desc)

            val openDashBtn = Button(this).apply {
                text = "فتح لوحة متجري للربط التلقائي 🔗"
                setBackgroundColor(0xFFF59E0B.toInt())
                setTextColor(0xFF000000.toInt())
                setOnClickListener {
                    try {
                        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://elitemarketdz.top/merchant"))
                        startActivity(browserIntent)
                    } catch (_: Exception) {
                        Toast.makeText(this@MainActivity, "افتح elitemarketdz.top/merchant من المتصفح", Toast.LENGTH_LONG).show()
                    }
                }
            }
            layout.addView(openDashBtn)

            val orLabel = TextView(this).apply {
                text = "— أو الصق كود ربط متجرك يدوياً —"
                textSize = 11f
                setTextColor(0xFF71717A.toInt())
                gravity = Gravity.CENTER
                setPadding(0, 36, 0, 14)
            }
            layout.addView(orLabel)

            val codeInput = EditText(this).apply {
                hint = "DZMERCHANT|slug|sp1.xxxx"
                setHintTextColor(0xFF52525B.toInt())
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundColor(0xFF18181B.toInt())
                setPadding(28, 24, 28, 24)
            }
            layout.addView(codeInput)

            val confirmCodeBtn = Button(this).apply {
                text = "تأكيد الربط وتشغيل الكبسولة ✓"
                setBackgroundColor(0xFF10B981.toInt())
                setTextColor(0xFF000000.toInt())
                setOnClickListener {
                    val ok = parseAndSavePairCode(codeInput.text.toString(), prefs)
                    if (ok) {
                        Toast.makeText(this@MainActivity, "✅ تم ربط الكبسولة بمتجرك بنجاح", Toast.LENGTH_SHORT).show()
                        if (checkOverlayPermission()) {
                            startCockpitService(pendingStore, pendingPairToken, "", forceOpen = true)
                            finish()
                        } else {
                            renderSetupUi(true)
                        }
                    } else {
                        Toast.makeText(this@MainActivity, "كود الربط غير صالح — افتح لوحة متجرك واضغط تفعيل الكبسولة", Toast.LENGTH_LONG).show()
                    }
                }
            }
            layout.addView(confirmCodeBtn)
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
                    store = if (pendingOwnerPin.isNotBlank()) "all" else pendingStore,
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
        forceOpen: Boolean = false
    ) {
        val intent = Intent(this, MerchantCockpitService::class.java).apply {
            putExtra("store", store)
            if (pairToken.isNotBlank()) putExtra("pair_token", pairToken)
            if (ownerPin.isNotBlank()) putExtra("owner_pin", ownerPin)
            putExtra("force_open", forceOpen)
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
