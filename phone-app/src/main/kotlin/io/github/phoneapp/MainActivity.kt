package io.github.phoneapp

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
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * Phone App on the phone: shows the pairing PIN to enter on the glasses, the phone's address, and the two switches
 * it needs: screen capture (Start mirroring) and the input service (Accessibility settings).
 */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var pinView: TextView
    private lateinit var statusView: TextView
    private lateinit var inputView: TextView
    private lateinit var voiceView: TextView
    private lateinit var aiView: TextView
    private lateinit var hubView: TextView
    private lateinit var navView: TextView
    private lateinit var addressView: TextView
    private lateinit var toggle: Button
    private var wrongDevice = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DeviceCheck.isGlasses()) {
            // Installed on the glasses by mistake: say so.
            wrongDevice = true
            DeviceCheck.showWrongDevice(this, "This is the Phone App.",
                "It goes on your Samsung phone. In Android Studio pick \"Phone App\" and your Samsung, then press Run. " +
                "You can uninstall it from the glasses.")
            return
        }
        // The speech recognizer for voice tapping takes a moment to load: start now, not when the glasses connect.
        VoiceCommands.warmUp(applicationContext)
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
        column.addView(text(28f, bold = true, color = Color.BLACK).apply { text = "Phone App" })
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
        voiceView = text(14f)
        column.addView(voiceView)
        column.addView(Button(this).apply {
            text = "New PIN"
            setOnClickListener { newPin(this@MainActivity); refresh() }
        })
        column.addView(text(14f).apply {
            text = "Voice: say \"rubber duck\" and numbers appear on the glasses (say it again to hide them); then say " +
                "a number (\"seven\") to tap it. Also \"swipe left\" / \"right\" / \"up\" / \"down\" (\"next page\"), " +
                "\"long press\" (where you look), \"go back\", \"go home\", \"scroll down\" / \"up\", \"cancel\"."
        })
        // Pocket mode: the phone's screen black and deaf to touches while the glasses use it.
        column.addView(text(20f, bold = true, color = Color.BLACK).apply { text = "Pocket mode" })
        column.addView(text(14f).apply {
            text = "Turns the phone's screen as dark as Android lets an app turn it and makes it deaf to touches and bumps, " +
                "while the glasses keep seeing and working it (needs Phone App input on). Three two-finger taps in a row on the " +
                "screen bring the phone back; the glasses' Display panel has a Pocket switch too, and the word \"pocket\". " +
                "Leave the power button alone: a locked phone pauses what the glasses see."
        })
        // What the dark screen can do, set out plainly so it isn't forgotten.
        column.addView(text(16f, bold = true, color = Color.BLACK).apply { text = "The dark screen is a remote" })
        column.addView(text(14f).apply {
            text = "While the screen is dark, tap it with one finger:\n" +
                "\u2022 Four taps: LOOK & TAP. Look at anything in the glasses and dab the phone to tap it, like a clicker in " +
                "your pocket. Four taps again switch it off.\n" +
                "\u2022 Two taps: TRACKPAD. Slide a finger to move an arrow over the phone's picture, dab to tap there. " +
                "Two taps again switch it off.\n" +
                "\u2022 Three taps with two fingers: bring the phone's screen back.\n" +
                "The phone writes what it switched to, faintly, and the glasses say it on their top bar."
        })
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        column.addView(Switch(this).apply {
            text = "On by itself when the phone goes into a pocket (proximity sensor covered) while the glasses are connected"
            isChecked = prefs.getBoolean("pocket_auto", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("pocket_auto", on).apply() }
        })
        column.addView(Button(this).apply {
            text = "Pocket mode now"
            setOnClickListener {
                val input = InputService.instance
                if (input == null) statusView.text = "Switch on \"Phone App input\" in Accessibility settings first."
                else input.blackout(true)
            }
        })
        // The Hub: phone apps in windows of their own around you in the glasses.
        column.addView(text(20f, bold = true, color = Color.BLACK).apply { text = "Hub (app windows)" })
        column.addView(text(14f).apply {
            text = "In the glasses, the Hub icon opens a list of this phone's apps. Pick one and it opens in a window of its " +
                "own beside the phone's picture, up to three at a time, curved around you. The apps run here on the phone. " +
                "It needs the Shizuku app running (start it again after each restart of the phone)."
        })
        hubView = text(14f)
        column.addView(hubView)
        column.addView(Button(this).apply {
            text = "Allow Phone App in Shizuku"
            setOnClickListener { Hub.askShizuku(); refresh() }
        })
        column.addView(Button(this).apply {
            text = "Choose the Hub's apps"
            setOnClickListener { chooseHubApps() }
        })
        // The Maps arrow: Google Maps' next turn, small in the glasses, while navigating.
        navView = text(14f)
        column.addView(navView)
        column.addView(Button(this).apply {
            text = "Allow the Maps arrow"
            setOnClickListener { runCatching { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
        })
        // A Eye: the glasses' camera names what you look at; lookups need the wearer's own Claude API key.
        column.addView(text(20f, bold = true, color = Color.BLACK).apply { text = "A Eye" })
        column.addView(text(14f).apply {
            text = "In the glasses, the A Eye button (right of the phone's picture) switches it on. The phone names what the " +
                "glasses' camera is looking at. Say \"lock\" (or \"take a picture\", \"this one\") to keep a picture of it, then " +
                "\"product info\" (brand, where it's made, reviews), \"prices\" (local supermarkets) or \"random info\". " +
                "Lookups send the locked picture to Claude (Anthropic) and need your own Claude API key; each one costs a " +
                "little on that key."
        })
        aiView = text(14f)
        column.addView(aiView)
        // The key is typed (or pasted) here, by you, and kept in this app's private storage. It is never shown again.
        val keyBox = EditText(this).apply {
            hint = "Claude API key (sk-ant-…)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        column.addView(keyBox)
        column.addView(Button(this).apply {
            text = "Save key"
            setOnClickListener {
                val typed = keyBox.text.toString().trim()
                if (typed.isNotEmpty()) { AiSettings.setKey(this@MainActivity, typed); keyBox.setText("") }
                refresh()
            }
        })
        val townBox = EditText(this).apply {
            hint = "Your town, for local prices (e.g. Ottawa, Ontario)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine(true)
            setText(AiSettings.town(this@MainActivity))
        }
        column.addView(townBox)
        column.addView(Button(this).apply {
            text = "Save town"
            setOnClickListener { AiSettings.setTown(this@MainActivity, townBox.text.toString()); refresh() }
        })
        column.addView(text(13f).apply {
            text = "Tips: put the glasses on this phone's hotspot (or the same Wi-Fi). When Android asks what to share, " +
                "choose \"Entire screen\". The screen stays on (dimmed) while mirroring; Stop is in the notification."
        })
        setContentView(ScrollView(this).apply { addView(column); setBackgroundColor(Color.WHITE) })

        // Notifications (the mirroring notice). Voice tapping listens to the glasses' microphone, not this phone's.
        // Location: for the price list's distances to nearby stores.
        val wanted = arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        if (wrongDevice) return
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
            else "Input from the glasses: OFF. Switch on \"Phone App input\" in Accessibility settings (Installed apps), " +
                "so taps, scrolls and typing work."
        inputView.setTextColor(if (inputOn) Color.rgb(0, 120, 60) else Color.rgb(180, 60, 0))
        voiceView.text = "Voice commands: " + VoiceCommands.status
        voiceView.setTextColor(if (VoiceCommands.status == VoiceCommands.READY) Color.rgb(0, 120, 60) else Color.rgb(180, 60, 0))
        val key = AiSettings.key(this)
        val town = AiSettings.town(this)
        aiView.text = (if (key.isEmpty()) "A Eye lookups: no API key yet (paste it below)." else "A Eye lookups: key saved (ends in …${key.takeLast(4)}).") +
            "\nLocal prices for: " + (town.ifEmpty { "no town saved (uses your country only)" }) +
            "\nRecognition on the phone: " + AiEye.engine
        aiView.setTextColor(if (key.isEmpty()) Color.rgb(180, 60, 0) else Color.rgb(0, 120, 60))
        val picked = Hub.picked(this).size
        hubView.text = Hub.shizukuStatus() + "\nApps in the Hub: " + if (picked == 0) "all of them (none chosen)" else "$picked chosen"
        hubView.setTextColor(if (Hub.shizukuReady()) Color.rgb(0, 120, 60) else Color.rgb(180, 60, 0))
        val navOk = NavWatcher.allowed(this)
        navView.text = if (navOk) "Maps arrow: allowed. Switch it on in the glasses (the toggles above your view)."
            else "Maps arrow: not allowed yet. Tap the button, then switch Phone App on in the list (it reads only Google Maps' directions)."
        navView.setTextColor(if (navOk) Color.rgb(0, 120, 60) else Color.rgb(180, 60, 0))
    }

    // The Hub's own set of apps: tick the ones wanted there (none ticked: every app is offered).
    private fun chooseHubApps() {
        val apps = Hub.allApps(this)
        val picked = HashSet(Hub.picked(this))
        val names = apps.map { it.label }.toTypedArray()
        val ticks = BooleanArray(apps.size) { apps[it].component.flattenToString() in picked }
        android.app.AlertDialog.Builder(this)
            .setTitle("Apps in the Hub")
            .setMultiChoiceItems(names, ticks) { _, which, on ->
                val key = apps[which].component.flattenToString()
                if (on) picked.add(key) else picked.remove(key)
            }
            .setPositiveButton("Save") { _, _ -> Hub.setPicked(this, picked); refresh() }
            .setNeutralButton("All apps") { _, _ -> Hub.setPicked(this, emptySet()); refresh() }
            .setNegativeButton("Cancel", null)
            .show()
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
        const val PREFS = "xrlink"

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
