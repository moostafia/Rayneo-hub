package io.github.xrlink.phone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * XR Link on the phone: shows the pairing PIN to enter on the glasses, the phone's address, and the two switches
 * it needs: screen capture (Start mirroring) and the input service (Accessibility settings).
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var pinView: TextView
    private lateinit var statusView: TextView
    private lateinit var inputView: TextView
    private lateinit var addressView: TextView
    private lateinit var toggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(20)
        fun text(size: Float, bold: Boolean = false, color: Int = Color.DKGRAY) = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(6), 0, dp(6))
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        column.addView(text(28f, bold = true, color = Color.BLACK).apply { text = "XR Link Phone" })
        column.addView(text(15f).apply {
            text = "Shows this phone's screen in your RayNeo glasses. Your head cursor and temple taps control the phone, " +
                "and the floating keyboard types into it."
        })
        column.addView(text(14f).apply { text = "Pairing PIN (type it on the glasses the first time):" })
        pinView = text(40f, bold = true, color = Color.BLACK).apply { letterSpacing = 0.2f; gravity = Gravity.CENTER }
        column.addView(pinView)
        addressView = text(14f)
        column.addView(addressView)

        toggle = Button(this).apply { setOnClickListener { if (MirrorService.running) stopMirroring() else askToCapture() } }
        column.addView(toggle)
        statusView = text(15f, bold = true)
        column.addView(statusView)

        inputView = text(14f)
        column.addView(inputView)
        column.addView(Button(this).apply {
            text = "Open Accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        column.addView(Button(this).apply {
            text = "New PIN"
            setOnClickListener { newPin(this@MainActivity); refresh() }
        })
        column.addView(text(14f).apply {
            text = "Voice tapping: say \"tap\" and numbers appear on the glasses; then say a number (\"seven\", " +
                "\"number seven\"). \"Cancel\" hides them. Also \"go back\", \"go home\", \"scroll down\" / \"up\"."
        })
        column.addView(text(13f).apply {
            text = "Tips: put the glasses on this phone's hotspot (or the same Wi-Fi). When Android asks what to share, " +
                "choose \"Entire screen\". The screen stays on (dimmed) while mirroring; Stop is in the notification."
        })
        setContentView(ScrollView(this).apply { addView(column); setBackgroundColor(Color.WHITE) })

        // Notifications (the mirroring notice) and the microphone permission speech recognition requires.
        val wanted = arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        main.post(refresher)
    }

    override fun onPause() {
        main.removeCallbacks(refresher)
        super.onPause()
    }

    private val refresher = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 1000) }
    }

    private fun refresh() {
        pinView.text = pin(this)
        addressView.text = "This phone: " + addresses().ifEmpty { listOf("no network") }.joinToString("  ") +
            "  (port ${io.github.xrlink.protocol.Link.PORT})"
        toggle.text = if (MirrorService.running) "Stop mirroring" else "Start mirroring"
        statusView.text = if (MirrorService.running) MirrorService.status else "Mirroring is off"
        val inputOn = InputService.instance != null
        inputView.text = if (inputOn) "Input from the glasses: ON"
            else "Input from the glasses: OFF. Switch on \"XR Link input\" in Accessibility settings (Installed apps), " +
                "so taps, scrolls and typing work."
        inputView.setTextColor(if (inputOn) Color.rgb(0, 120, 60) else Color.rgb(180, 60, 0))
    }

    private fun askToCapture() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    @Deprecated("Activity result API of the platform Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CAPTURE && resultCode == RESULT_OK && data != null) MirrorService.start(this, resultCode, data)
        refresh()
    }

    private fun stopMirroring() { MirrorService.stop(this); refresh() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_CAPTURE = 7
        private const val PREFS = "xrlink"

        /** The pairing PIN: six digits, made once and kept. */
        fun pin(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, MODE_PRIVATE)
            return prefs.getString("pin", null) ?: newPin(context)
        }

        fun newPin(context: Context): String {
            val pin = (SecureRandom().nextInt(900_000) + 100_000).toString()
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("pin", pin).apply()
            return pin
        }

        /** This phone's IPv4 addresses (the hotspot one is usually 192.168.x.1 or 10.x.x.1). */
        fun addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
    }
}
