package io.github.glassesapp

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import io.github.alexskuznetsov.xrspatial.Vector3
import io.github.alexskuznetsov.xrspatial.scene.BubbleGaze
import io.github.alexskuznetsov.xrspatial.scene.BubbleLock
import io.github.alexskuznetsov.xrspatial.scene.OnBubble
import io.github.alexskuznetsov.xrspatial.scene.Placement
import io.github.alexskuznetsov.xrspatial.scene.PointerHit
import io.github.alexskuznetsov.xrspatial.scene.PointerStyle
import io.github.alexskuznetsov.xrspatial.scene.SpatialHost
import io.github.alexskuznetsov.xrspatial.scene.SpatialPanel
import io.github.alexskuznetsov.xrspatial.scene.SpatialPointer
import io.github.alexskuznetsov.xrspatial.scene.SpatialScene
import io.github.alexskuznetsov.xrspatial.scene.SpatialSurface
import io.github.xrlink.protocol.AiLink
import io.github.xrlink.protocol.AiWords
import io.github.xrlink.protocol.HubLink
import io.github.xrlink.protocol.HubWords
import io.github.xrlink.protocol.ShopLink
import io.github.xrlink.protocol.Link
import io.github.xrlink.protocol.VideoFrame
import io.github.xrlink.protocol.ViewLink
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Glasses App: your phone's screen floating in front of you, streamed from the Phone App on the phone.
 *
 * - The dot in the middle of your view is the cursor; tap the temple to tap the phone where it points.
 * - Slide along the temple to scroll what the dot is on (towards the eye scrolls down); two fingers: recenter.
 * - Six quick taps on the temple always free the view from 3D lock and bring it back in front of you (the way out
 *   if "3D lock" left the view stuck off to one side).
 * - Back / Home / Apps above the screen; the keyboard button below its lower-left corner; typing goes into the
 *   phone's focused text box, and the strip above the keyboard shows what it holds.
 * - First time: type the 6-digit PIN shown in Phone App on the phone, then Enter.
 * - A Eye (the button at the top right of the screen): the glasses' camera looks where you look and the phone
 *   names what it sees; "lock" keeps a picture of it, "product info" / "prices" look it up, "random info" tells
 *   you things about whatever you rest your eyes on. Its buttons take a temple tap, a pinch, or their name said
 *   while you look at them.
 */
class LinkActivity : Activity() {
    private val scene = SpatialScene()
    private val pointer = SpatialPointer(PointerStyle.Dot(sizeDegrees = 0.45f, color = Color.argb(110, 255, 255, 255)))
    private val main = Handler(Looper.getMainLooper())

    private lateinit var host: SpatialHost
    private lateinit var link: PhoneLinkClient
    private val decoder = VideoDecoder { link.requestKeyFrame() }

    private var screen: SpatialSurface? = null  // the phone's screen; replaced when its shape changes
    private var marksView: MarksView? = null     // voice tapping's numbers, drawn just in front of the screen
    private var marksPanel: SpatialPanel? = null
    private var currentMarks: List<MarksView.Mark> = emptyList()
    private val mic = MicStreamer { pcm -> link.audio(pcm) }
    private var micWanted = true
    private var connected = false
    private var screenW = 0.6f
    private var screenH = 1.2f
    private lateinit var toolbar: PhoneToolbar
    private lateinit var toolbarPanel: SpatialPanel
    private lateinit var keyboard: KeyboardView
    private lateinit var keyboardPanel: SpatialPanel
    private lateinit var keyboardButton: KeyboardButtonView
    private lateinit var keyboardButtonPanel: SpatialPanel
    private lateinit var preview: TypingPreview
    private lateinit var previewPanel: SpatialPanel
    // The big "Connect to your phone" card with the PIN boxes and number pad, until the picture arrives.
    private lateinit var connectView: ConnectView
    private lateinit var connectPanel: SpatialPanel
    private var connectShown = true

    /*
     * The bubble. Everything is on a sphere around your head (DISTANCE away), each panel facing you square on, so
     * what is put to your right is as easy to read as what is in front. It goes where you go.
     *
     * The panels are in two groups, each with a seat on the bubble: the phone (its screen, buttons and keyboard)
     * and A Eye (its button and camera panel). Each has a Move button: tap it and that group rides on your cursor,
     * the button staying under it, until the next tap puts it down wherever you are looking: beside you, down by
     * your knees, above your head. Within a group the panels keep their arrangement, wrapped round the bubble.
     */
    private class Seat {
        var yaw = 0f      // degrees to the right of the bubble's front
        var pitch = 0f    // degrees above the horizon
        var originX = 0f  // the point of the group's own layout (metres right / up of its middle) that sits on the seat:
        var originY = 0f  // the Move button's place, once the group has been carried by it
    }
    private val phoneSeat = Seat()
    private val eyeSeat = Seat()
    private var carried: Seat? = null  // the group riding on the cursor
    private var seated = false         // the seats' heights have been set from where you were looking at the start
    private var seatTicks = 0
    // The three app icons: each above its window, each the handle that opens and closes it and moves it (see
    // AppIcon). The phone's: the screen and everything around it fold up into it (the phone then sends no
    // pictures), and open back out of it.
    private lateinit var phoneIcon: AppIcon
    private lateinit var phoneIconPanel: SpatialPanel
    private lateinit var eyeIcon: AppIcon
    private lateinit var eyeIconPanel: SpatialPanel
    private lateinit var displayIcon: AppIcon
    private lateinit var displayIconPanel: SpatialPanel
    private var screenOpen = true
    // The Display panel: the dials that sharpen the picture (Enhancer draws through them), and its little button.
    private lateinit var enhancer: Enhancer
    private lateinit var steady: Steady
    private lateinit var leveler: Leveler
    private var clickMode = false  // pocket mode's look-and-tap: a dab on the dark phone taps where the head cursor is
    private lateinit var displaySettings: DisplaySettings
    private lateinit var displayView: DisplayPanel
    private lateinit var displayPanel: SpatialPanel
    private var displayOpen = false
    /** The Display panel's own place on the bubble: left of the phone's, in the row of icons, until it is moved. */
    private val displaySeat = Seat()
    // The Performance Explorer: its own window (instruments, files, cleanup, profile, tracking), opened from the
    // Menu, with an icon of its own left of the Menu's while it is open. See PerfPanel.
    private lateinit var perfIcon: AppIcon
    private lateinit var perfIconPanel: SpatialPanel
    private lateinit var perfView: PerfPanel
    private lateinit var perfPanel: SpatialPanel
    private lateinit var perfSampler: PerfSampler
    private lateinit var perfFiles: FileBrowser
    private lateinit var perfCleanup: Cleanup
    private var perfOpen = false    // the window
    private var perfShown = false   // the icon (the Menu's Explorer switch)
    private val perfSeat = Seat()
    // The app launcher: its own icon in the row, opening a grid of the glasses' apps (RayNeo's and sideloaded).
    // See AppList / LauncherView. Parallel to the Explorer.
    private lateinit var appList: AppList
    private lateinit var appsIcon: AppIcon
    private lateinit var appsIconPanel: SpatialPanel
    private lateinit var appsView: LauncherView
    private lateinit var appsPanel: SpatialPanel
    private var appsOpen = false
    private var appsShown = false
    private val appsSeat = Seat()
    // The Hub: the phone's apps in windows of their own, in a row under its icon (see HubDesk). Its launcher lists
    // the phone's apps; the phone sends the list when the Hub is first opened.
    private lateinit var hubList: AppList
    private lateinit var hubIcon: AppIcon
    private lateinit var hubIconPanel: SpatialPanel
    private lateinit var hubView: LauncherView
    private lateinit var hubPanel: SpatialPanel
    private lateinit var hubDesk: HubDesk
    private var hubOpen = false        // the launcher (the list of the phone's apps)
    private var hubAsked = false       // the phone has been asked for its apps on this connection
    private var hubRedraw = false      // icons are arriving: one redraw is on its way
    private val hubEntries = HashMap<String, AppList.Entry>()
    private val hubSeat = Seat()
    // The two bars that fence in the head-turning space (see BarView): apart, turning past one draws the whole
    // view along; close together they are off.
    // A second pair, lying flat, does the same for looking up and down: past the top or bottom one, the view
    // comes up or down with you.
    private class Bar(val seat: Seat, val key: String, val flat: Boolean) { lateinit var view: BarView; lateinit var panel: SpatialPanel }
    private val bars = listOf(Bar(Seat(), "bar_a", false), Bar(Seat(), "bar_b", false), Bar(Seat(), "bar_c", true), Bar(Seat(), "bar_d", true))
    private val sideBars get() = bars.subList(0, 2)
    private val flatBars get() = bars.subList(2, 4)
    private var barsOn = false        // the side pair is apart (working)
    private var flatBarsOn = false    // the top and bottom pair is
    private var barsPulledAt = 0L     // when the view was last drawn along past a bar
    private var barsMoved = false     // drawn along since the seats were last saved
    private var scrollWindow: HubDesk.Window? = null
    // "Check the price": the list of nearby stores and online shops (see PriceListView), shown in front of you.
    private lateinit var priceView: PriceListView
    private lateinit var pricePanel: SpatialPanel
    private var priceShown = false
    private var priceFor = -1            // the question the list on show answers
    // The toggles at the top: Walking mode and Maps arrow (see TogglesView), on a seat of their own.
    private lateinit var togglesView: TogglesView
    private lateinit var togglesPanel: SpatialPanel
    private val togglesSeat = Seat()
    private var togglePress = TogglesView.NONE   // the switch under the cursor at a single tap (acted on once it isn't a double)
    private var walkingOn = false
    private var arrowOn = false
    private lateinit var walker: WalkDetector
    private val walkYaw = HashMap<Seat, Float>()  // while walking: how far each group is pushed aside (degrees)
    // The Maps arrow: Google Maps' next turn, small under the cursor while navigating.
    private lateinit var navView: NavCardView
    private lateinit var navPanel: SpatialPanel
    private var navShown = false  // the Hub window a temple slide is scrolling (null: the phone's screen)
    // An app from the launcher in its own floating window: a private screen of this app's that the app is put on
    // (by the adb-rights helper, see ShellBridge), shown under the Apps icon with a bar of its own.
    private val shell = ShellBridge()
    private val topKeeper by lazy { TopKeeper(this) }
    private var appDisplay: android.hardware.display.VirtualDisplay? = null
    private var appSurface: io.github.alexskuznetsov.xrspatial.scene.SpatialSurface? = null
    private lateinit var appBar: AppBarView
    private lateinit var appBarPanel: SpatialPanel
    private var appWindow: AppList.Entry? = null
    private var perfAnimateLeft = 0

    // The CPU widgets on the bubble: usage and speed, each open or minimised to a label, each with its own seat
    // (tap one to switch, tap twice or say "move" to carry it). The Explorer's Widgets button puts them out or away.
    private inner class WidgetSlot(val key: String, val full: CpuWidget, val mini: CpuWidget, val seat: Seat) {
        val fullPanel = SpatialPanel(full, CpuWidget.W / UI_PPM, pixelsPerMeter = UI_PPM)
        val miniPanel = SpatialPanel(mini, CpuWidget.W / UI_PPM, pixelsPerMeter = UI_PPM)
        var minimised = false
        var shown: SpatialPanel? = null  // the panel in the scene now, or null
        val panel: SpatialPanel get() = if (minimised) miniPanel else fullPanel
        val view: CpuWidget get() = if (minimised) mini else full
        fun owns(node: Any?) = node === fullPanel || node === miniPanel
    }
    private lateinit var cpuMeter: CpuMeter
    private val cpuWidgets = ArrayList<WidgetSlot>()
    private var widgetsOn = false
    private var storageAsked = false
    // Pocket mode's arrow over the phone's picture: the dark phone is a trackpad (see ArrowView).
    private lateinit var arrowView: ArrowView
    private lateinit var arrowPanel: SpatialPanel
    private var arrowShown = false
    private var arrowU = 0.5f
    private var arrowV = 0.5f
    // The hand's bones (the Display panel's switch): head-locked at the bottom of the view.
    private lateinit var handView: HandView
    private lateinit var handPanel: SpatialPanel
    private var bonesShown = false
    private val prefs by lazy { getSharedPreferences("view", MODE_PRIVATE) }

    // Pinch to tap: the glasses' camera watches your hand; a pinch taps where the cursor is.
    private lateinit var pinch: PinchTracker
    private var handOn = true
    private var handSeen = false
    private var pinchFlashUntil = 0L
    private var resumed = false
    /*
     * Wi-Fi power saving is the enemy of a video stream: a receiver that is mostly listening lets its radio doze
     * between beacons, and the picture then comes through at a few hundred kilobits a second however good the
     * signal. This lock (low-latency mode, which Android applies to the app in the foreground) keeps the radio
     * awake while the app is up.
     */
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    private var cameraRetries = 0

    // A Eye. The header (the A Eye button and the words to say) is always there; the camera panel under it and
    // the caption under the cursor only while A Eye is on; the answer card while there is an answer to read.
    private lateinit var aiHeader: AiHeader
    private lateinit var aiHeaderPanel: SpatialPanel
    private lateinit var aiView: AiPanel
    private lateinit var aiPanel: SpatialPanel
    private lateinit var aiCard: AiCard
    private lateinit var aiCardPanel: SpatialPanel
    private lateinit var aiCaption: AiCaption
    private lateinit var aiCaptionPanel: SpatialPanel
    private var aiOn = false
    private var cardShown = false
    private var cardShows = 0
    private var liveLabel = ""           // what the phone makes of the camera's picture
    private var liveSure = 0f
    private var lockedAt = 0L            // when the picture the phone holds was locked (0: none)
    private var lockAsked = 0L           // waiting for the camera's picture since then (0: not waiting)
    private var pendingAsk = 0           // the question to ask once that picture is in
    private var asking = false           // a question is with the phone
    private var askingKind = 0           // ...and which (AiLink.KIND_), for "stop" and "again"
    private var lastAsk = 0              // the last question asked (product info, prices or random info), for "again"
    private var askId = 0                // its number: an answer with another number is to a question given up on
    private var askedAt = 0L
    private var askNote = ""
    private var askDetail = ""           // what the phone says it is doing about it
    private var note = ""                // a passing line for the caption
    private var noteUntil = 0L
    private var fact = ""                // random info, under the caption's first line
    private var factUntil = 0L
    private var captionTick = 0
    // Random information mode: something to say whenever the wearer rests their eyes on something new.
    private var randomOn = false
    private var lastLook: IntArray? = null    // the camera's last picture, very small
    private var stillSince = 0L               // the view has not changed much since then
    private var toldLook: IntArray? = null    // what the view was when the last fact was asked for
    private var toldAt = 0L
    private var toldJpeg: ByteArray? = null   // the picture that fact was asked about, for "again" (another fact about the same)
    private val toldFacts = ArrayList<String>()  // the facts told about that view, so the next is a different one
    private var lookPixels = IntArray(0)
    private var lookCount = 0
    // Sniffing mode: rest your eyes on an item for ~3 s and it looks up the local price by itself (the price engine
    // on the phone). Uses the same "holding still on a new view" test as random info.
    private var sniffOn = false
    private var sniffLastLook: IntArray? = null
    private var sniffStillSince = 0L
    private var sniffDoneLook: IntArray? = null   // the view the last price was looked up for (so it doesn't repeat)
    private var sniffDoneAt = 0L
    // Reading answers aloud (sniffing-mode price cards).
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var cardScrolling = false
    private var cardScrollX = 0f
    private var cardScrollDrawn = 0L


    // Keyboard: typing goes to the phone, or into the PIN while pairing.
    private var keyboardOpen = false
    private var openedByField = false
    private var enteringPin = false
    private val pinDraft = StringBuilder()

    // Touchpad gesture being tracked.
    private var downX = 0f
    private var downTime = 0L
    private var downHit: PointerHit? = null
    private var maxPointers = 0
    private var scrolling = false
    private var scrollU = 0f
    private var scrollV = 0f
    private var scrollOriginX = 0f
    private var lastMoveSent = 0L

    private var cursorLevel = 0f
    private var cursorStep = -1
    private var wrongDevice = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (DeviceCheck.isPhone(this)) {
            // Installed on the phone by mistake: say so instead of showing a black screen.
            wrongDevice = true
            DeviceCheck.showWrongDevice(this, "This is the Glasses App.",
                "It only works on the RayNeo glasses. In Android Studio pick \"Glasses App\" and \"RayNeo ARGF20\", " +
                "then press Run. You can uninstall it from this phone.")
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)

        // The Display panel's choices come first: every panel's writing takes its face and size.
        displaySettings = DisplaySettings(prefs)
        steady = Steady(scene.renderer)   // the scene draws from a smoothed head pose...
        leveler = Leveler(this)           // ...kept level by the glasses' gravity sensor
        steady.leveler = leveler
        enhancer = Enhancer(steady)       // ...and what it draws is sharpened on its way to the display
        displaySettings.apply(this, enhancer)
        steady.enabled = displaySettings.steady
        applyWorldLock(say = false)

        toolbar = PhoneToolbar(this,
            onBack = { link.global(Link.GLOBAL_BACK) },
            onHome = { link.global(Link.GLOBAL_HOME) },
            onApps = { link.global(Link.GLOBAL_RECENTS) },
            onMic = { micWanted = !micWanted; updateMic() },
            onHand = { handOn = !handOn; prefs.edit().putBoolean("hand", handOn).apply(); cameraRetries = 0; updateHand() },
            onDof = { displaySettings.sixDof = !displaySettings.sixDof; displaySettings.save(); applySixDof(say = true) })
        toolbar.fonts()
        toolbarPanel = scene.add(SpatialPanel(toolbar.view, TOOLBAR_WIDTH, pixelsPerMeter = UI_PPM))
        toolbar.showStatus("Starting…")
        applySixDof(say = false)  // needs the toolbar and its panel: the button shows the choice

        keyboardButton = KeyboardButtonView(this, px(BUTTON_WIDTH), px(BUTTON_HEIGHT))
        keyboardButtonPanel = scene.add(SpatialPanel(keyboardButton, BUTTON_WIDTH, pixelsPerMeter = UI_PPM))

        keyboard = KeyboardView(this, px(KEYBOARD_WIDTH))
        keyboard.listener = object : KeyboardView.Listener {
            override fun onText(text: String) = typed(text)
            override fun onBackspace() = backspace()
            override fun onEnter() = enter()
            override fun onHide() = setKeyboard(false)
        }
        keyboardPanel = scene.add(SpatialPanel(keyboard, KEYBOARD_WIDTH, pixelsPerMeter = UI_PPM))
        preview = TypingPreview(this)
        preview.fonts()
        previewPanel = scene.add(SpatialPanel(preview.view, PREVIEW_WIDTH, pixelsPerMeter = UI_PPM))

        handOn = prefs.getBoolean("hand", true)
        pinch = PinchTracker(this, pinchListener)

        // The three icons, always in the scene.
        phoneIcon = AppIcon(this, AppIcon.PHONE, ICON_PX)
        phoneIconPanel = scene.add(SpatialPanel(phoneIcon, ICON_PX / UI_PPM, pixelsPerMeter = UI_PPM))
        eyeIcon = AppIcon(this, AppIcon.EYE, ICON_PX)
        eyeIconPanel = scene.add(SpatialPanel(eyeIcon, ICON_PX / UI_PPM, pixelsPerMeter = UI_PPM))
        displayIcon = AppIcon(this, AppIcon.DISPLAY, ICON_PX)
        displayIconPanel = scene.add(SpatialPanel(displayIcon, ICON_PX / UI_PPM, pixelsPerMeter = UI_PPM))
        screenOpen = prefs.getBoolean("screen_open", true)
        phoneIcon.open = screenOpen
        displayView = DisplayPanel(this, displaySettings)
        displayPanel = SpatialPanel(displayView, displayView.widthPx / UI_PPM, pixelsPerMeter = UI_PPM)  // in the scene while open
        perfIcon = AppIcon(this, AppIcon.EXPLORER, ICON_PX)
        perfIconPanel = SpatialPanel(perfIcon, ICON_PX / UI_PPM, pixelsPerMeter = UI_PPM)  // in the scene while the Explorer is open
        perfSampler = PerfSampler(this)
        perfFiles = FileBrowser(this)
        perfCleanup = Cleanup(this)
        perfView = PerfPanel(this, perfSampler, perfFiles, perfCleanup)
        perfPanel = SpatialPanel(perfView, perfView.widthPx / UI_PPM, pixelsPerMeter = UI_PPM)
        perfView.listener = perfListener
        perfFiles.onChanged = { if (perfOpen) perfPanel.update() }
        appList = AppList(this)
        appsIcon = AppIcon(this, AppIcon.APPS, ICON_PX)
        appsIconPanel = SpatialPanel(appsIcon, ICON_PX / UI_PPM, pixelsPerMeter = UI_PPM)  // in the scene while the launcher's icon is shown
        appsView = LauncherView(this, appList)
        appsPanel = SpatialPanel(appsView, appsView.widthPx / UI_PPM, pixelsPerMeter = UI_PPM)
        appsView.listener = appsListener
        appList.onChanged = { if (appsOpen) appsPanel.update() }
        appBar = AppBarView(this, px(APP_WIN_WIDTH))
        appBarPanel = SpatialPanel(appBar, APP_WIN_WIDTH, pixelsPerMeter = UI_PPM)
        hubList = AppList(this)
        hubList.remoteRefresh = {
            if (connected) { hubAsked = true; link.hubHello() }
            else { hubList.clearRemote(); hubView.emptyNote = "Not connected to the phone" }
        }
        hubIcon = AppIcon(this, AppIcon.HUB, ICON_PX)
        hubIconPanel = scene.add(SpatialPanel(hubIcon, ICON_PX / UI_PPM, pixelsPerMeter = UI_PPM))
        hubView = LauncherView(this, hubList, title = "Phone apps", remote = true)
        hubPanel = SpatialPanel(hubView, hubView.widthPx / UI_PPM, pixelsPerMeter = UI_PPM)  // in the scene while open
        hubView.listener = hubListener
        hubList.onChanged = { if (hubOpen) hubPanel.update() }
        shell.start(this)
        // A new reading redraws the pages that show readings; the dashboard a few more times while a needle moves.
        perfSampler.onSample = {
            if (perfOpen && perfView.page != PerfPanel.PAGE_FILES && perfView.page != PerfPanel.PAGE_PROFILE) {
                perfPanel.update()
                main.removeCallbacks(perfAnimate)
                perfAnimateLeft = if (perfView.page == PerfPanel.PAGE_DASHBOARD && perfView.animate && perfView.needlesMoving) 8 else 0
                if (perfAnimateLeft > 0) main.postDelayed(perfAnimate, 100)
            }
        }
        applyProfile()
        cpuMeter = CpuMeter { for (w in cpuWidgets) if (w.shown != null) w.shown?.update() }
        for (kind in listOf(CpuWidget.USAGE, CpuWidget.SPEED)) {
            val key = if (kind == CpuWidget.USAGE) "w_cpu_use" else "w_cpu_speed"
            val w = WidgetSlot(key, CpuWidget(this, kind, false, cpuMeter), CpuWidget(this, kind, true, cpuMeter), Seat())
            w.minimised = prefs.getBoolean(key + "_min", false)
            w.seat.yaw = prefs.getFloat(key + "_yaw", WIDGET_YAW)  // measured from the phone's seat, like the others
            w.seat.pitch = prefs.getFloat(key + "_pitch", if (kind == CpuWidget.USAGE) 0f else -WIDGET_STACK)
            cpuWidgets.add(w)
        }
        widgetsOn = prefs.getBoolean("widgets_on", true)
        arrowView = ArrowView(this, ARROW_PX)
        arrowPanel = SpatialPanel(arrowView, ARROW_PX / UI_PPM, pixelsPerMeter = UI_PPM)  // in the scene in pocket mode
        handView = HandView(this, HAND_WIDTH_PX)
        // Head-locked in the middle of the view, and put far back: the cursor takes the nearest thing under it, so
        // this never gets in the way of the keyboard or anything else (it looks the same size from further off).
        val handFar = HAND_DISTANCE / HAND_LOOKS_FROM
        handPanel = SpatialPanel(handView, HAND_LOOKS_M * handFar, Placement.HeadLocked(HAND_DISTANCE, Vector3(0f, HAND_Y * handFar, 0f)),
            HAND_WIDTH_PX / (HAND_LOOKS_M * handFar))  // likewise
        applyBones()
        // Where the Display panel and A Eye were last put, measured from the phone's place: in a row with it,
        // left and right, until they are moved.
        if (prefs.getInt("seats_v", 0) < 2) {  // the apps' places from before the row of icons: start from the row
            prefs.edit().remove("display_yaw").remove("display_pitch").remove("a_eye_yaw").remove("a_eye_pitch").putInt("seats_v", 2).apply()
        }
        displaySeat.yaw = prefs.getFloat("display_yaw", -APP_SPREAD)
        displaySeat.pitch = prefs.getFloat("display_pitch", 0f)
        eyeSeat.yaw = prefs.getFloat("a_eye_yaw", APP_SPREAD)
        eyeSeat.pitch = prefs.getFloat("a_eye_pitch", 0f)
        perfSeat.yaw = prefs.getFloat("perf_yaw", -2 * APP_SPREAD)
        perfSeat.pitch = prefs.getFloat("perf_pitch", 0f)
        appsSeat.yaw = prefs.getFloat("apps_yaw", -3 * APP_SPREAD)
        appsSeat.pitch = prefs.getFloat("apps_pitch", 0f)
        hubSeat.yaw = prefs.getFloat("hub_yaw", HUB_YAW)
        hubSeat.pitch = prefs.getFloat("hub_pitch", 0f)
        togglesSeat.yaw = prefs.getFloat("toggles_yaw", 0f)
        togglesSeat.pitch = prefs.getFloat("toggles_pitch", TOGGLES_PITCH)
        // The bars: side by side above the phone's icon (off) until they are put somewhere.
        // The top and bottom pair starts beside them, level with each other (off as well).
        val startYaw = floatArrayOf(-3f, 3f, -15f, -9f)
        for ((i, b) in bars.withIndex()) {
            b.view = BarView(this, b.flat)
            b.panel = scene.add(SpatialPanel(b.view, b.view.widthPx / UI_PPM, pixelsPerMeter = UI_PPM))
            b.seat.yaw = prefs.getFloat(b.key + "_yaw", startYaw[i])
            b.seat.pitch = prefs.getFloat(b.key + "_pitch", BAR_PITCH)
        }
        updateBars()
        aiHeader = AiHeader(this, AI_WIDTH_PX, AI_HEADER_PX)
        aiHeaderPanel = SpatialPanel(aiHeader, AI_WIDTH_PX / UI_PPM, pixelsPerMeter = UI_PPM)  // in the scene while A Eye is on
        // These three join the scene when there is something to show (see setAi and showCard).
        aiView = AiPanel(this, AI_WIDTH_PX, AI_PANEL_PX)
        aiPanel = SpatialPanel(aiView, AI_WIDTH_PX / UI_PPM, pixelsPerMeter = UI_PPM)
        aiCaption = AiCaption(this, AI_CAPTION_W_PX, AI_CAPTION_H_PX)
        aiCaptionPanel = SpatialPanel(aiCaption, AI_CAPTION_W_PX / UI_PPM,
            Placement.FollowGaze(AI_CAPTION_DISTANCE, Vector3(0f, AI_CAPTION_Y, 0f), null), UI_PPM)
        tts = TextToSpeech(this) { status -> ttsReady = status == TextToSpeech.SUCCESS; if (ttsReady) runCatching { tts?.language = java.util.Locale.getDefault() } }
        aiCard = AiCard(this, AI_CARD_W_PX, AI_CARD_H_PX)
        aiCardPanel = GazePanel(aiCard, AI_CARD_W_PX / UI_PPM, Placement.InFrontOfUser(AI_CARD_DISTANCE), UI_PPM)

        connectView = ConnectView(this, CONNECT_WIDTH_PX, CONNECT_HEIGHT_PX)
        connectView.listener = { key -> pinKey(key) }
        connectPanel = scene.add(SpatialPanel(connectView, CONNECT_WIDTH_PX / UI_PPM, pixelsPerMeter = UI_PPM))

        link = PhoneLinkClient(this, object : PhoneLinkClient.Listener {
            override fun onStatus(text: String) {
                toolbar.showStatus(text); toolbarPanel.update()
                Log.i(TAG, "status: $text")
                if (!enteringPin || text.startsWith("Wrong")) {
                    connectView.problem = text.startsWith("Wrong")
                    connectView.message = text
                    connectPanel.update()
                }
            }
            override fun onConnected(connected: Boolean) {
                this@LinkActivity.connected = connected
                Log.i(TAG, "connected: $connected")
                // The phone starts every connection knowing nothing of A Eye: tell it, and lock again before asking.
                if (asking && aiOn) say("Lost the phone while it was looking: ask again")
                lockedAt = 0L; lockAsked = 0L; pendingAsk = 0; asking = false; askId++
                showAsking()
                aiView.lockedPicture = null
                if (connected) link.aiMode(aiOn)
                if (connected && !screenOpen) link.videoPause(true)  // the phone starts each connection sending pictures
                if (connected) link.videoDetail(displaySettings.detailSide)  // and at its normal size
                if (connected) link.blackoutAuto(displaySettings.pocketAuto)
                if (!connected) { displayView.pocketOn = false; if (displayOpen) displayPanel.update() }
                // The Hub starts each connection afresh: its windows were the last connection's, and the phone is
                // asked for its apps again when the Hub is next opened.
                hubAsked = false
                if (connected && arrowOn) link.navWatch(true)  // the Maps arrow, asked for afresh on each connection
                if (!connected) { showNav(false, "", "", null); closePrices() }
                if (!connected) {
                    hubDesk.closeAll(tellPhone = false)
                    hubList.clearRemote()
                    hubView.emptyNote = "Not connected to the phone"
                    hubIcon.open = hubOpen
                    hubIconPanel.update()
                } else if (hubOpen) hubList.refresh()
                phoneIcon.connected = connected
                phoneIconPanel.update()
                if (connected) {
                    connectView.title = "Connected"
                    connectView.message = "Waiting for your phone's picture… (tap Start mirroring on the phone)"
                    connectView.problem = false
                    connectPanel.update()
                } else {
                    showMarks(emptyList())
                    connectView.title = "Connect to your phone"
                    showConnect(true)
                }
                updateMic()
            }
            override fun onMarks(marks: List<MarksView.Mark>) = showMarks(marks)
            override fun onVoice(numberMode: Boolean, heard: String) {
                toolbar.showStatus(when {
                    heard.startsWith("heard: ") -> "🎤 heard “${heard.removePrefix("heard: ")}”"
                    heard.startsWith("voice: ") -> "🎤 " + heard.removePrefix("voice: ")
                    heard.isNotBlank() -> "“$heard”"
                    numberMode -> "Say a number, \"swipe left\", \"long press\", or \"rubber duck\" to hide"
                    else -> "Connected · say \"rubber duck\" for numbers"
                })
                toolbarPanel.update()
            }
            override fun onPinNeeded() = askForPin()
            override fun onInfo(title: String, text: String) = showNotice(title, text)
            override fun onAction(action: Int) = voiceAction(action)
            override fun onVideoSize(width: Int, height: Int) {
                fitScreen(width, height); decoder.setSize(width, height)
                showConnect(false)  // the phone's picture is coming: the card makes way
                // Once more next loop, when every panel has certainly been measured, so the screen lands at the
                // right height rather than half a screen high.
                main.post { if (!wrongDevice) layoutPanels() }
            }
            override fun onFrame(frame: VideoFrame) = decoder.feed(frame)
            override fun onField(editable: Boolean, caret: Int, text: String) = phoneField(editable, caret, text)
            override fun onAiLabel(text: String, sure: Float) = aiLabel(text, sure)
            override fun onAiStatus(text: String) { if (asking) askDetail = text else say(text) }
            override fun onAiResult(kind: Int, id: Int, ok: Boolean, title: String, text: String) = aiResult(kind, id, ok, title, text)
            override fun onAiSaid(word: String) = aiSaid(word)
            override fun onTrackpad(what: Int, dx: Float, dy: Float) = trackpad(what, dx, dy)
            override fun onVideoStill() { videoStillAt = SystemClock.uptimeMillis() }
            override fun onHubState(state: Int, note: String) = hubState(state, note)
            override fun onHubApps(apps: List<Pair<String, String>>) = hubApps(apps)
            override fun onHubIcon(app: String, icon: Bitmap) = hubIconArrived(app, icon)
            override fun onHubOpened(window: Int, ok: Boolean, width: Int, height: Int, note: String) {
                hubDesk.onOpened(window, ok, width, height, note)
                hubIcon.open = hubOpen || !hubDesk.isEmpty; hubIconPanel.update()
            }
            override fun onHubFrame(window: Int, frame: VideoFrame) = hubDesk.onFrame(window, frame)
            override fun onShopList(id: Int, item: String, place: String, page: Int, rows: List<ShopLink.Row>) = showPrices(id, item, place, page, rows)
            override fun onNav(active: Boolean, distance: String, instruction: String, arrow: Bitmap?) = showNav(active, distance, instruction, arrow)
            override fun onHubClosed(window: Int, why: String) {
                hubDesk.onClosed(window, why)
                hubIcon.open = hubOpen || !hubDesk.isEmpty; hubIconPanel.update()
            }
            override fun onBlackout(on: Boolean, note: String) {
                displayView.pocketOn = on
                displayView.pocketNote = note
                if (displayOpen) displayPanel.update()
                if (on && !arrowShown) { arrowU = 0.5f; arrowV = 0.5f }
                showArrow(on)
                if (note.isNotEmpty()) say(note) else status(if (on) "Pocket mode: the phone is dark and deaf to touches (three two-finger taps bring it back)" else "Pocket mode off")
                Log.i(TAG, "pocket mode " + (if (on) "on" else "off") + if (note.isEmpty()) "" else ": $note")
            }
        })

        hubDesk = HubDesk(this, scene, link,
            at = { x, y, z -> at(x, y, z, hubSeat) },
            onBubble = { yaw, pitch, x, y, z -> OnBubble(DISTANCE, yaw, pitch, x, y, z) },
            carriedAt = { x, y, z -> OnBubble(DISTANCE, across = x, up = y, lift = z, carried = true) },
            shelf = { i, n -> shelfAt(i, n) },
            gaze = { if (BubbleGaze.ready) BubbleGaze.yawDegrees to BubbleGaze.pitchDegrees else null },
            rowSeat = { (hubSeat.yaw + (walkYaw[hubSeat] ?: 0f)) to hubSeat.pitch },
            snap = { yaw, pitch -> turned(phoneSeat.yaw + snapped(turned(yaw - phoneSeat.yaw))) to
                (phoneSeat.pitch + snapped(pitch - phoneSeat.pitch)).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH) },
            distance = DISTANCE,
            say = { status(it) })
        priceView = PriceListView(this)
        pricePanel = GazePanel(priceView, PriceListView.W / UI_PPM, Placement.InFrontOfUser(AI_CARD_DISTANCE), UI_PPM)
        togglesView = TogglesView(this)
        togglesPanel = scene.add(SpatialPanel(togglesView, TogglesView.W / UI_PPM, pixelsPerMeter = UI_PPM))
        walkingOn = prefs.getBoolean("walking_mode", false)
        arrowOn = prefs.getBoolean("maps_arrow", false)
        togglesView.walking = walkingOn
        togglesView.arrow = arrowOn
        walker = WalkDetector(this) { walking -> onWalking(walking) }
        if (walkingOn) walker.start()
        navView = NavCardView(this)
        navPanel = SpatialPanel(navView, NavCardView.W / UI_PPM, pixelsPerMeter = UI_PPM)  // in the scene while navigating
        fitScreen(720, 1560)  // a phone's shape until the real one arrives
        setKeyboard(false)
        applyExplorer(say = false)  // the Explorer's icon in the row, if its switch is on (every panel exists by now)
        applyLauncher(say = false)
        applyWidgets(say = false)
        scene.pointer = pointer
        host = SpatialHost.attach(this, scene)
        installEnhancer()
        // The microphone for voice tapping, the camera for pinch to tap.
        val wanted = arrayOf(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.CAMERA)
            .filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
        toolbar.showMic(false)
    }

    override fun onResume() {
        super.onResume()
        if (::leveler.isInitialized) leveler.start()
        if (wrongDevice) return
        resumed = true
        cameraRetries = 0
        runCatching {
            val wifi = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
            wifiLock = wifi.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "XrPhone:link").also {
                it.setReferenceCounted(false)
                it.acquire()
            }
        }.onFailure { Log.w(TAG, "wifi lock: $it") }
        // The bubble's front is wherever you are facing now, with the phone's screen on it: A Eye's group keeps
        // its place beside it, and both take their height from where you look (see the tick).
        if (carried != null) dropMove()
        eyeSeat.yaw = turned(eyeSeat.yaw - phoneSeat.yaw)
        eyeSeat.pitch -= phoneSeat.pitch
        displaySeat.yaw = turned(displaySeat.yaw - phoneSeat.yaw)
        displaySeat.pitch -= phoneSeat.pitch
        perfSeat.yaw = turned(perfSeat.yaw - phoneSeat.yaw)
        perfSeat.pitch -= phoneSeat.pitch
        appsSeat.yaw = turned(appsSeat.yaw - phoneSeat.yaw)
        appsSeat.pitch -= phoneSeat.pitch
        hubSeat.yaw = turned(hubSeat.yaw - phoneSeat.yaw)
        hubSeat.pitch -= phoneSeat.pitch
        togglesSeat.yaw = turned(togglesSeat.yaw - phoneSeat.yaw)
        togglesSeat.pitch -= phoneSeat.pitch
        for (b in bars) { b.seat.yaw = turned(b.seat.yaw - phoneSeat.yaw); b.seat.pitch -= phoneSeat.pitch }
        for (w in cpuWidgets) { w.seat.yaw = turned(w.seat.yaw - phoneSeat.yaw); w.seat.pitch -= phoneSeat.pitch }
        phoneSeat.yaw = 0f
        phoneSeat.pitch = 0f
        phoneSeat.originX = 0f
        phoneSeat.originY = 0f
        seated = false
        seatTicks = 0
        layoutPanels()
        scene.recenter()
        link.start()
        main.post(tick)
        main.postDelayed(stats, 3000)
        if (prefs.getBoolean("boost", false)) main.postDelayed({ setBoost(true, say = false) }, 4000)  // once frames are being drawn
        if (widgetsOn) cpuMeter.start()
        updateHand()
    }

    override fun onPause() {
        if (::leveler.isInitialized) leveler.stop()
        if (wrongDevice) { super.onPause(); return }
        main.removeCallbacks(tick)
        main.removeCallbacks(stats)
        main.removeCallbacks(retryCamera)
        resumed = false
        runCatching { wifiLock?.release() }
        wifiLock = null
        pinch.stop()
        mic.stop()
        link.stop()
        cpuMeter.stop()
        super.onPause()
    }

    override fun onDestroy() {
        closeAppWindow(); shell.stop()
        boostScalesWere?.let { was -> runCatching { listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale").forEachIndexed { k, name -> android.provider.Settings.Global.putFloat(contentResolver, name, was[k]) } } }
        if (::perfSampler.isInitialized) perfSampler.stop()
        if (::cpuMeter.isInitialized) cpuMeter.stop()
        runCatching { tts?.stop(); tts?.shutdown() }
        if (wrongDevice) { super.onDestroy(); return }
        decoder.quit()
        hubDesk.closeAll(tellPhone = false)
        walker.stop()
        super.onDestroy()
    }

    // ---- layout ----

    /** Sizes the screen panel to the phone's picture (portrait or landscape) and lays everything out around it. */
    private fun fitScreen(width: Int, height: Int) {
        val aspect = height.toFloat() / width
        val w = min(MAX_SCREEN_WIDTH, MAX_SCREEN_HEIGHT / aspect)
        val h = w * aspect
        // Even when the real picture is the same shape as the placeholder, lay everything out again: the first
        // layout ran before the panels had been measured, which left the screen sitting half a screen too high
        // until something (opening a menu) forced a redraw. Re-placing here with the measured panels fixes it.
        if (screen != null && abs(w - screenW) < 0.005f && abs(h - screenH) < 0.005f) { layoutPanels(); return }
        screenW = w
        screenH = h
        screen?.let { scene.remove(it) }
        decoder.setSurface(null)
        // Pixels of the panel's surface: the video's own size (the decoder fills it exactly).
        // Only the current screen may hand the decoder its surface. The replaced one reports "surface gone" a moment
        // after the new one arrives (when the display drops it); letting that through left the decoder with no
        // surface at all: frames came in but nothing ever showed until the app was left and reopened.
        lateinit var node: SpatialSurface
        node = SpatialSurface(width, height, w, at(0f, 0f)) { s: Surface? ->
            if (screen === node) decoder.setSurface(s) else Log.i(TAG, "ignored a surface change from a replaced screen")
        }
        screen = scene.add(node)
        // A dark violet border round the picture: a frame a touch bigger than the screen, just behind it.
        framePanel?.let { scene.remove(it) }
        val fw = w + 2 * FRAME_BORDER; val fh = h + 2 * FRAME_BORDER
        framePanel = scene.add(SpatialPanel(FrameView(this, px(fw), px(fh), FRAME_BORDER * UI_PPM), fw, at(0f, 0f, z = -0.004f), pixelsPerMeter = UI_PPM))
        // The numbers sit a few millimetres in front of the screen, same size, hidden until "rubber duck".
        marksPanel?.let { scene.remove(it) }
        val mv = MarksView(this, MARKS_WIDTH_PX, (MARKS_WIDTH_PX * aspect).roundToInt()).also { it.marks = currentMarks }
        marksView = mv
        marksPanel = scene.add(SpatialPanel(mv, w, at(0f, 0f, z = 0.004f), pixelsPerMeter = MARKS_WIDTH_PX / w)).also {
            it.opacity = if (currentMarks.isEmpty()) HIDDEN else 1f
        }

        layoutPanels()
        applyScreenOpen()
        Log.i(TAG, "phone screen ${width}x$height shown ${"%.2f".format(w)} x ${"%.2f".format(h)} m")
    }

    /** Puts every panel in its place in its group; called again when a Move button picks a group up or puts it down. */
    private fun layoutPanels() {
        val w = screenW
        val h = screenH
        screen?.placement = at(0f, 0f)
        framePanel?.placement = at(0f, 0f, z = -0.004f)
        marksPanel?.placement = at(0f, 0f, z = 0.004f)
        connectPanel.placement = at(0f, 0f, z = 0.02f)  // just in front of the (still black) screen
        // Each app's icon sits on its seat, its window hanging underneath. The phone's layout is measured from
        // the screen's middle, so its seat's origin is where the icon is (above the toolbar); A Eye's and the
        // Display panel's are measured from the icon.
        phoneSeat.originX = 0f; phoneSeat.originY = phoneIconY()
        eyeSeat.originX = 0f; eyeSeat.originY = 0f
        displaySeat.originX = 0f; displaySeat.originY = 0f
        phoneIconPanel.placement = at(0f, phoneIconY())
        layoutArrow()
        displayIconPanel.placement = at(0f, 0f, seat = displaySeat)
        displayPanel.placement = at(0f, -(ICON_PX / UI_PPM / 2 + GAP + displayPanel.heightMeters / 2), seat = displaySeat)
        perfSeat.originX = 0f; perfSeat.originY = 0f
        perfIconPanel.placement = at(0f, 0f, seat = perfSeat)
        perfPanel.placement = at(0f, -(ICON_PX / UI_PPM / 2 + GAP + perfPanel.heightMeters / 2), seat = perfSeat)
        appsSeat.originX = 0f; appsSeat.originY = 0f
        appsIconPanel.placement = at(0f, 0f, seat = appsSeat)
        appsPanel.placement = at(0f, -(ICON_PX / UI_PPM / 2 + GAP + appsPanel.heightMeters / 2), seat = appsSeat)
        val barH = AppBarView.H / UI_PPM
        appBarPanel.placement = at(0f, -(ICON_PX / UI_PPM / 2 + GAP + barH / 2), seat = appsSeat)
        appSurface?.let { it.placement = at(0f, -(ICON_PX / UI_PPM / 2 + GAP + barH + GAP / 2 + it.heightMeters / 2), seat = appsSeat) }
        // The Hub: its icon on its seat, the row of windows under it, and the list of the phone's apps (while
        // open) a little nearer than the windows, so it is in front of them.
        hubSeat.originX = 0f; hubSeat.originY = 0f
        hubIconPanel.placement = at(0f, 0f, seat = hubSeat)
        hubPanel.placement = at(0f, -(ICON_PX / UI_PPM / 2 + GAP + hubPanel.heightMeters / 2), z = 0.06f, seat = hubSeat)
        if (::hubDesk.isInitialized) hubDesk.layout()
        for (b in bars) { b.seat.originX = 0f; b.seat.originY = 0f; b.panel.placement = at(0f, 0f, z = 0.02f, seat = b.seat) }
        togglesSeat.originX = 0f; togglesSeat.originY = 0f
        if (::togglesPanel.isInitialized) togglesPanel.placement = at(0f, 0f, z = 0.02f, seat = togglesSeat)
        for (w in cpuWidgets) {  // each widget sits on its seat by its middle, open or minimised
            w.seat.originX = 0f; w.seat.originY = 0f
            w.fullPanel.placement = at(0f, 0f, seat = w.seat)
            w.miniPanel.placement = at(0f, 0f, seat = w.seat)
        }
        eyeIconPanel.placement = at(0f, 0f, seat = eyeSeat)
        val headerY = -(ICON_PX / UI_PPM / 2 + GAP + AI_HEADER_PX / UI_PPM / 2)
        aiHeaderPanel.placement = at(0f, headerY, seat = eyeSeat)
        aiPanel.placement = at(0f, headerY - (AI_HEADER_PX / UI_PPM / 2 + GAP + AI_PANEL_PX / UI_PPM / 2), seat = eyeSeat)
        toolbarPanel.placement = at(0f, h / 2 + GAP + toolbarPanel.heightMeters / 2)
        keyboardButtonPanel.placement = at(-w / 2 + BUTTON_WIDTH / 2, -h / 2 - GAP - BUTTON_HEIGHT / 2)
        val keyboardY = -h / 2 - KEYBOARD_DROP - keyboardPanel.heightMeters / 2
        // The keyboard under the screen faces you like everything on the bubble (it used to need tilting back to do that).
        keyboardPanel.placement = at(0f, keyboardY)
        previewPanel.placement = at(0f, keyboardY + keyboardPanel.heightMeters / 2 + GAP + previewPanel.heightMeters / 2)
    }

    // The phone's icon: above the toolbar, in the middle (measured from the screen's middle).
    private fun phoneIconY() = screenH / 2 + 2 * GAP + toolbarPanel.heightMeters + GAP + ICON_PX / UI_PPM / 2

    private fun seatName(seat: Seat) = when { seat === eyeSeat -> "A Eye"; seat === displaySeat -> "the Menu"; seat === perfSeat -> "the Explorer"; seat === appsSeat -> "the launcher"; seat === hubSeat -> "the Hub"; seat === togglesSeat -> "the toggles"; bars.any { it.seat === seat } -> "a bar"
        else -> cpuWidgets.firstOrNull { it.seat === seat }?.let { "the ${it.full.title} widget" } ?: "the phone" }
    private fun iconOf(seat: Seat) = when { seat === eyeSeat -> eyeIcon; seat === displaySeat -> displayIcon; seat === perfSeat -> perfIcon; seat === appsSeat -> appsIcon; seat === hubSeat -> hubIcon; else -> phoneIcon }
    private fun seatOf(node: Any?): Seat? = when (node) { phoneIconPanel -> phoneSeat; eyeIconPanel -> eyeSeat; displayIconPanel -> displaySeat; perfIconPanel -> perfSeat; appsIconPanel -> appsSeat; hubIconPanel -> hubSeat
        togglesPanel -> togglesSeat
        bars[0].panel -> bars[0].seat; bars[1].panel -> bars[1].seat; bars[2].panel -> bars[2].seat; bars[3].panel -> bars[3].seat
        else -> cpuWidgets.firstOrNull { it.shown != null && it.owns(node) }?.seat }
    private fun widgetOf(node: Any?): WidgetSlot? = if (node == null) null else cpuWidgets.firstOrNull { it.shown != null && it.owns(node) }

    private fun updateIcons() {
        phoneIcon.carried = carried === phoneSeat
        eyeIcon.carried = carried === eyeSeat
        displayIcon.carried = carried === displaySeat
        perfIcon.carried = carried === perfSeat
        appsIcon.carried = carried === appsSeat
        hubIcon.carried = carried === hubSeat
        if (::togglesPanel.isInitialized) { togglesView.carried = carried === togglesSeat; togglesPanel.update() }
        updateBars()
        phoneIconPanel.update(); eyeIconPanel.update(); displayIconPanel.update(); hubIconPanel.update()
        if (perfShown) perfIconPanel.update()
        if (appsShown) appsIconPanel.update()
        for (w in cpuWidgets) { w.full.carried = carried === w.seat; w.mini.carried = carried === w.seat; w.shown?.update() }
    }

    // Pick an app up by its icon (two-finger tap on it, or "move"): it rides with your gaze, the icon staying
    // under the cursor and the window hanging from it, until the next tap puts it down.
    private fun startMove(seat: Seat) {
        carried = seat
        layoutPanels()
        updateIcons()
        status("Moving ${seatName(seat)} · look where you want it, then tap to drop")
        Log.i(TAG, "bubble: carrying " + seatName(seat))
    }

    // Put it down where it is now: its seat on the bubble is where you are looking.
    private fun dropMove() {
        val seat = carried ?: return
        carried = null
        if (BubbleGaze.ready) {
            // Onto the nearest spot of the bubble's (unseen) grid, so things dropped near each other line up in
            // rows and columns. The grid is counted from the phone's seat; the phone itself hops whole steps from
            // where it was, which keeps it on the same grid as everything else.
            val fromYaw = if (seat === phoneSeat) seat.yaw else phoneSeat.yaw
            val fromPitch = if (seat === phoneSeat) seat.pitch else phoneSeat.pitch
            seat.yaw = turned(fromYaw + snapped(turned(BubbleGaze.yawDegrees - fromYaw)))
            seat.pitch = (fromPitch + snapped(BubbleGaze.pitchDegrees - fromPitch)).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
        }
        layoutPanels()
        updateIcons()
        saveSeats()
        status("Placed")
        Log.i(TAG, "bubble: put " + seatName(seat) + " down ${seat.yaw.roundToInt()} degrees to the right, ${seat.pitch.roundToInt()} up")
    }

    // Two fingers on the temple: the phone's screen comes to where you are looking, and A Eye's group comes round with it.
    private fun recenterView() {
        carried = null
        if (BubbleGaze.ready) {
            val yaw = BubbleGaze.yawDegrees
            val pitch = (BubbleGaze.pitchDegrees + APP_PITCH).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            eyeSeat.yaw = turned(eyeSeat.yaw + yaw - phoneSeat.yaw)
            eyeSeat.pitch = (eyeSeat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            displaySeat.yaw = turned(displaySeat.yaw + yaw - phoneSeat.yaw)
            displaySeat.pitch = (displaySeat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            perfSeat.yaw = turned(perfSeat.yaw + yaw - phoneSeat.yaw)
            perfSeat.pitch = (perfSeat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            appsSeat.yaw = turned(appsSeat.yaw + yaw - phoneSeat.yaw)
            appsSeat.pitch = (appsSeat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            hubSeat.yaw = turned(hubSeat.yaw + yaw - phoneSeat.yaw)
            hubSeat.pitch = (hubSeat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            for (b in bars) {
                b.seat.yaw = turned(b.seat.yaw + yaw - phoneSeat.yaw)
                b.seat.pitch = (b.seat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            }
            togglesSeat.yaw = turned(togglesSeat.yaw + yaw - phoneSeat.yaw)
            togglesSeat.pitch = (togglesSeat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            hubDesk.shift(turned(yaw - phoneSeat.yaw), pitch - phoneSeat.pitch)
            for (w in cpuWidgets) {
                w.seat.yaw = turned(w.seat.yaw + yaw - phoneSeat.yaw)
                w.seat.pitch = (w.seat.pitch + pitch - phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
            }
            phoneSeat.yaw = yaw
            phoneSeat.pitch = pitch
        }
        phoneSeat.originX = 0f
        phoneSeat.originY = 0f
        layoutPanels()
        updateIcons()
        saveSeats()
    }

    /**
     * Calibrate (four taps on the temple, or the Menu's button): every app back into one row in front of the
     * wearer, a little above eye level, each far enough from its neighbours for their windows to clear one
     * another: Explorer, Menu, Phone, A Eye, left to right.
     */
    private fun calibrate() {
        fun half(meters: Float) = Math.toDegrees(Math.atan((meters / 2f / DISTANCE).toDouble())).toFloat()
        val phone = half(maxOf(TOOLBAR_WIDTH, KEYBOARD_WIDTH))
        val eye = half(AI_WIDTH_PX / UI_PPM)
        val menu = half(displayView.widthPx / UI_PPM)
        val explorer = half(perfView.widthPx / UI_PPM)
        val apps = half(appsView.widthPx / UI_PPM)
        val gap = 3f
        carried = null
        for (s in listOf(phoneSeat, eyeSeat, displaySeat, perfSeat, appsSeat, hubSeat, togglesSeat)) { s.originX = 0f; s.originY = 0f }
        togglesSeat.yaw = phoneSeat.yaw; togglesSeat.pitch = phoneSeat.pitch + TOGGLES_PITCH   // the toggles above the phone
        eyeSeat.yaw = turned(phoneSeat.yaw + (phone + gap + eye)); eyeSeat.pitch = phoneSeat.pitch          // to the right
        displaySeat.yaw = turned(phoneSeat.yaw - (phone + gap + menu)); displaySeat.pitch = phoneSeat.pitch  // to the left
        perfSeat.yaw = turned(displaySeat.yaw - (menu + gap + explorer)); perfSeat.pitch = phoneSeat.pitch   // left of the Menu
        appsSeat.yaw = turned(perfSeat.yaw - (explorer + gap + apps)); appsSeat.pitch = phoneSeat.pitch        // far left, left of the Explorer
        // The Hub: right of A Eye, with room for its first window.
        val hub = half(maxOf(hubView.widthPx / UI_PPM, HubDesk.TALL_WIDTH))
        hubSeat.yaw = turned(eyeSeat.yaw + (eye + gap + hub)); hubSeat.pitch = phoneSeat.pitch
        // The widgets: a column right of the Hub, usage on top.
        val widget = half(CpuWidget.W / UI_PPM)
        for (w in cpuWidgets) {
            w.seat.originX = 0f; w.seat.originY = 0f
            w.seat.yaw = turned(hubSeat.yaw + (hub + gap + widget))
            w.seat.pitch = phoneSeat.pitch - (if (w.full.kind == CpuWidget.USAGE) 0f else WIDGET_STACK)
        }
        recenterView()  // the whole row to where the wearer is looking, APP_PITCH above eye level
        status("Calibrated: your apps are in a row in front of you")
        Log.i(TAG, "calibrate: explorer %.0f, menu %.0f, a eye %.0f degrees from the phone".format(perfSeat.yaw - phoneSeat.yaw, displaySeat.yaw - phoneSeat.yaw, eyeSeat.yaw - phoneSeat.yaw))
    }

    // A Eye's seat is remembered as it lies from the phone's (the phone's own is wherever you face when the app opens).
    private fun saveSeats() {
        prefs.edit().putFloat("a_eye_yaw", turned(eyeSeat.yaw - phoneSeat.yaw)).putFloat("a_eye_pitch", eyeSeat.pitch - phoneSeat.pitch)
            .putFloat("display_yaw", turned(displaySeat.yaw - phoneSeat.yaw)).putFloat("display_pitch", displaySeat.pitch - phoneSeat.pitch)
            .putFloat("perf_yaw", turned(perfSeat.yaw - phoneSeat.yaw)).putFloat("perf_pitch", perfSeat.pitch - phoneSeat.pitch)
            .putFloat("apps_yaw", turned(appsSeat.yaw - phoneSeat.yaw)).putFloat("apps_pitch", appsSeat.pitch - phoneSeat.pitch)
            .putFloat("hub_yaw", turned(hubSeat.yaw - phoneSeat.yaw)).putFloat("hub_pitch", hubSeat.pitch - phoneSeat.pitch).apply()
        val e = prefs.edit()
        for (b in bars) e.putFloat(b.key + "_yaw", turned(b.seat.yaw - phoneSeat.yaw)).putFloat(b.key + "_pitch", b.seat.pitch - phoneSeat.pitch)
        e.putFloat("toggles_yaw", turned(togglesSeat.yaw - phoneSeat.yaw)).putFloat("toggles_pitch", togglesSeat.pitch - phoneSeat.pitch)
        for (w in cpuWidgets) e.putFloat(w.key + "_yaw", turned(w.seat.yaw - phoneSeat.yaw)).putFloat(w.key + "_pitch", w.seat.pitch - phoneSeat.pitch)
        e.apply()
    }

    // An angle brought into -180..180 degrees.
    /** [degrees] to the nearest step of the grid things are dropped onto. */
    private fun snapped(degrees: Float) = (degrees / GRID_DEGREES).roundToInt() * GRID_DEGREES

    private fun turned(degrees: Float): Float {
        var d = degrees % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    // The place on the bubble of the point ([x], [y]) (metres right / up of the middle) of [seat]'s group, [z] metres nearer you.
    private fun at(x: Float, y: Float, z: Float = 0f, seat: Seat = phoneSeat): Placement =
        if (carried === seat) OnBubble(DISTANCE, across = x - seat.originX, up = y - seat.originY, lift = z, carried = true)
        else OnBubble(DISTANCE, seat.yaw + (walkYaw[seat] ?: 0f), seat.pitch, x - seat.originX, y - seat.originY, z)

    // The tab shelf: minimised Hub windows in a row, low under the phone's place (or just above the bottom bar).
    private fun shelfAt(i: Int, n: Int): Placement {
        val low = if (flatBarsOn) minOf(bars[2].seat.pitch, bars[3].seat.pitch) + SHELF_ABOVE_BAR else phoneSeat.pitch - SHELF_DROP
        val step = TabView.W / UI_PPM + 0.03f
        return OnBubble(DISTANCE, phoneSeat.yaw, low.coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH), (i - (n - 1) / 2f) * step, 0f, 0.02f)
    }

    private fun px(meters: Float) = (meters * UI_PPM).roundToInt()

    // Every 3 s while connected, for the log: how the video keeps up. And if no picture has been shown for a
    // while, say why on the top bar (so it can be read out and fixed).
    private var lastShown = 0L
    private var noPictureSince = 0L
    private var noPictureCard = false
    private var videoStillAt = 0L
    private var trackpadOn = true  // the dark phone's trackpad, as the phone last said (a double tap on it switches it)  // when the phone last said its screen is standing still (so no pictures is no fault)
    private var trackedShown = false
    private val stats = object : Runnable {
        override fun run() {
            Log.i(TAG, "tracking (3 s): position ${if (steady.positionTracked) "tracked" else "NOT tracked"}, head %.2f m from the start (farthest %.2f), still jitter %.3f deg%s, level %s %.1f deg"
                .format(steady.movedMeters, steady.farthestMeters, steady.stillJitterDegrees, if (steady.enabled) " (smoothed)" else " (raw)", leveler.state, leveler.degrees))
            if (steady.positionTracked != trackedShown) { trackedShown = steady.positionTracked; toolbar.showDof(displaySettings.sixDof, trackedShown); toolbarPanel.update() }
            if (connected && !screenOpen) {
                // Folded up: the phone sends nothing and nothing is shown, and that is as it should be. Nothing
                // to log or complain about; the count starts afresh when the screen is opened.
                noPictureSince = 0L
                lastShown = decoder.framesShown
                if (noPictureCard) clearNoPictureCard()
            } else if (connected) {
                Log.i(TAG, "video (3 s): ${decoder.takeStats()}")
                val shown = decoder.framesShown
                // The phone saying "my screen is standing still" within the last few seconds counts as a picture:
                // the one already showing is the current one.
                val still = shown > 0 && SystemClock.uptimeMillis() - videoStillAt < 4000
                if (shown != lastShown || still) {
                    lastShown = shown; noPictureSince = 0L
                    if (noPictureCard) clearNoPictureCard()  // the picture is back
                }
                else {
                    val now = SystemClock.uptimeMillis()
                    if (noPictureSince == 0L) noPictureSince = now
                    else if (now - noPictureSince >= 3000) {
                        val got = decoder.framesReceived
                        val why = when {
                            got == 0L -> "No picture: the phone sends no video. On the phone, Stop and Start mirroring."
                            !decoder.hasSurface -> "No picture: the glasses' display isn't ready yet (got $got frames). " +
                                "Close Glasses App and open it again."
                            !decoder.running -> "No picture: got $got frames, waiting for a full picture"
                            else -> "No picture: got $got frames, the decoder shows none"
                        }
                        Log.w(TAG, why)
                        // On the big card in the middle (where the picture should be), not the top bar, so it
                        // can't be missed or overwritten by other messages.
                        if (!enteringPin) {
                            connectView.title = "No picture yet"
                            connectView.message = why.removePrefix("No picture: ")
                            connectView.hint = "If this stays, on the phone tap Stop, then Start mirroring."
                            connectView.problem = true
                            noPictureCard = true
                            showConnect(true)
                        }
                    }
                }
            } else noPictureSince = 0L
            main.postDelayed(this, 3000)
        }
    }

    private fun clearNoPictureCard() {
        noPictureCard = false
        connectView.hint = ConnectView.DEFAULT_HINT
        connectView.problem = false
        connectView.title = "Connect to your phone"
        showConnect(false)
    }

    // ---- cursor and keyboard hover (60 times a second) ----

    private val tick = object : Runnable {
        override fun run() {
            val hit = pointer.hit
            val node = hit?.node
            // Is the cursor going anywhere? It has, if it is on another panel or a few pixels from where it last counted as moving.
            val nowMs = SystemClock.uptimeMillis()
            if (node !== tickNode || (hit != null && (abs(hit.pixelX - tickX) > 2f || abs(hit.pixelY - tickY) > 2f))) {
                tickNode = node; tickX = hit?.pixelX ?: 0f; tickY = hit?.pixelY ?: 0f; tickMovedAt = nowMs
            }
            val target = when {
                hit == null -> 0
                node === screen || node === marksPanel || node === arrowPanel -> 1  // somewhere on the phone: the phone knows what is tappable, the glasses do not
                node === keyboardPanel -> if (keyboardOpen) keyboard.proximity(hit.pixelX, hit.pixelY, KEY_SNAP_PX, NEAR_PX) else 0
                node === toolbarPanel -> clickProximity(toolbar.view, hit.pixelX, hit.pixelY, NEAR_PX)
                node === keyboardButtonPanel -> 2
                node === connectPanel -> if (connectView.keyAt(hit.pixelX, hit.pixelY) != null) 2 else 0
                node === phoneIconPanel || node === eyeIconPanel || node === displayIconPanel || node === perfIconPanel || node === appsIconPanel -> 2
                node === displayPanel -> if (displayView.buttonAt(hit.pixelX, hit.pixelY, 3f) != DisplayButtons.NONE) 2 else 0
                node === perfPanel -> if (perfView.buttonAt(hit.pixelX, hit.pixelY, 3f) != PerfPanel.NONE) 2 else 0
                node === appsPanel -> if (appsView.buttonAt(hit.pixelX, hit.pixelY, 3f) != LauncherView.NONE) 2 else 0
                node === appBarPanel -> if (appBar.buttonAt(hit.pixelX, hit.pixelY, 3f) != AppBarView.NONE) 2 else 0
                node === hubIconPanel -> 2
                node === togglesPanel -> if (togglesView.switchAt(hit.pixelX, hit.pixelY) != TogglesView.NONE) 2 else 0
                node === pricePanel -> if (priceView.rowAt(hit.pixelX, hit.pixelY) >= 0 || priceView.buttonAt(hit.pixelX, hit.pixelY) != PriceListView.NONE) 2 else 0
                bars.any { it.panel === node } -> 2
                node === hubPanel -> if (hubView.buttonAt(hit.pixelX, hit.pixelY, 3f) != LauncherView.NONE) 2 else 0
                hubDesk.owns(node) -> hubDesk.target(hit)
                widgetOf(node) != null -> 2
                node === aiHeaderPanel || node === aiPanel || node === aiCardPanel -> if (aiButtonAt(hit, 3f) != AiButtons.NONE) 2 else 0
                else -> 0
            }
            // A Eye's buttons light up under the cursor.
            val aiHover = aiButtonAt(hit, 3f)
            val headerHover = aiHover == AiButtons.A_EYE
            if (headerHover != aiHeader.hover) { aiHeader.hover = headerHover; aiHeaderPanel.update() }
            val panelHover = if (node === aiPanel) aiHover else AiButtons.NONE
            if (panelHover != aiView.hover) { aiView.hover = panelHover; aiPanel.update() }
            val cardHover = if (node === aiCardPanel) aiHover else AiButtons.NONE
            if (cardHover != aiCard.hover) { aiCard.hover = cardHover; aiCardPanel.update() }
            if (aiOn && nowMs - captionAt >= 250) { captionAt = nowMs; aiCaptionRefresh() }  // four times a second
            if ((node === phoneIconPanel) != phoneIcon.hover) { phoneIcon.hover = node === phoneIconPanel; phoneIconPanel.update() }
            if ((node === eyeIconPanel) != eyeIcon.hover) { eyeIcon.hover = node === eyeIconPanel; eyeIconPanel.update() }
            if ((node === displayIconPanel) != displayIcon.hover) { displayIcon.hover = node === displayIconPanel; displayIconPanel.update() }
            val displayHover = if (node === displayPanel) displayView.buttonAt(hit!!.pixelX, hit.pixelY, 3f) else DisplayButtons.NONE
            if (displayHover != displayView.hover) { displayView.hover = displayHover; if (displayOpen) displayPanel.update() }
            if ((node === perfIconPanel) != perfIcon.hover) { perfIcon.hover = node === perfIconPanel; if (perfShown) perfIconPanel.update() }
            val perfHover = if (node === perfPanel) perfView.buttonAt(hit!!.pixelX, hit.pixelY, 3f) else PerfPanel.NONE
            if (perfHover != perfView.hover) { perfView.hover = perfHover; if (perfOpen) perfPanel.update() }
            if ((node === appsIconPanel) != appsIcon.hover) { appsIcon.hover = node === appsIconPanel; if (appsShown) appsIconPanel.update() }
            val appsHover = if (node === appsPanel) appsView.buttonAt(hit!!.pixelX, hit.pixelY, 3f) else LauncherView.NONE
            if (appsHover != appsView.hover) { appsView.hover = appsHover; if (appsOpen) appsPanel.update() }
            if ((node === hubIconPanel) != hubIcon.hover) { hubIcon.hover = node === hubIconPanel; hubIconPanel.update() }
            val hubHover = if (node === hubPanel) hubView.buttonAt(hit!!.pixelX, hit.pixelY, 3f) else LauncherView.NONE
            if (hubHover != hubView.hover) { hubView.hover = hubHover; if (hubOpen) hubPanel.update() }
            hubDesk.hover(hit)
            val toggleHover = if (node === togglesPanel) togglesView.switchAt(hit!!.pixelX, hit.pixelY) else TogglesView.NONE
            if (toggleHover != togglesView.hover) { togglesView.hover = toggleHover; togglesPanel.update() }
            if (priceShown) {
                val onList = node === pricePanel
                val row = if (onList) priceView.rowAt(hit!!.pixelX, hit.pixelY) else -1
                val button = if (onList) priceView.buttonAt(hit!!.pixelX, hit.pixelY) else PriceListView.NONE
                // The row stays lit when the cursor leaves the list, so "maps" still knows which one you meant.
                if ((onList && row != priceView.hoverRow && row >= 0) || button != priceView.hoverButton) {
                    if (onList && row >= 0) priceView.hoverRow = row
                    priceView.hoverButton = button
                    pricePanel.update()
                }
            }
            for (b in bars) if ((node === b.panel) != b.view.hover) { b.view.hover = node === b.panel; b.panel.update() }
            val barHover = if (node === appBarPanel) appBar.buttonAt(hit!!.pixelX, hit.pixelY, 3f) else AppBarView.NONE
            if (barHover != appBar.hover) { appBar.hover = barHover; if (appWindow != null) appBarPanel.update() }
            for (w in cpuWidgets) {
                val on = w.shown != null && w.owns(node)
                if (on != w.view.hover) { w.view.hover = on; w.shown?.update() }
            }
            installEnhancer()  // the session puts the scene's own renderer back whenever it (re)starts
            // Once the bubble has its front (a moment after the app comes up): the groups go level with where you
            // are looking, as the flat layout used to.
            if (!seated && ++seatTicks > 30 && BubbleGaze.ready) {
                seated = true
                phoneSeat.pitch = (BubbleGaze.pitchDegrees + APP_PITCH).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)  // the icons a little above eye level
                eyeSeat.pitch = (eyeSeat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                displaySeat.pitch = (displaySeat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                perfSeat.pitch = (perfSeat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                appsSeat.pitch = (appsSeat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                hubSeat.pitch = (hubSeat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                for (b in bars) b.seat.pitch = (b.seat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                togglesSeat.pitch = (togglesSeat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                for (w in cpuWidgets) w.seat.pitch = (w.seat.pitch + phoneSeat.pitch).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
                if (carried == null) layoutPanels()
            }
            if (faceLockOn && carried == null) faceLockFollow()  // keep the phone screen in front of your face
            if (carried == null && seated) barsFollow()          // past a bar, the whole view comes along
            val pinHover = if (node === connectPanel) connectView.keyAt(hit!!.pixelX, hit.pixelY) else null
            if (pinHover != connectView.hover) { connectView.hover = pinHover; connectPanel.update() }
            val hover = if (keyboardOpen && node === keyboardPanel) keyboard.keyAt(hit!!.pixelX, hit.pixelY, KEY_SNAP_PX) else null
            if (keyboard.setHover(hover)) keyboardPanel.update()
            cursorLevel += (target - cursorLevel) * 0.22f
            val step = (cursorLevel / 2f * 20f).roundToInt().coerceIn(0, 20)
            val flashing = SystemClock.uptimeMillis() < pinchFlashUntil
            val styleKey = step + (if (handSeen) 100 else 0) + (if (flashing) 1000 else 0)
            if (styleKey != cursorStep) {
                cursorStep = styleKey
                val s = step / 20f
                // Always a solid white dot with a coloured ring, so it shows on white pages and dark ones alike
                // (black can't be used: on the glasses black is see-through). The ring is orange normally, green
                // while your hand is in view (a pinch will tap here), and cyan and bigger on something you can tap.
                // A pinch flashes it large.
                val ring = when {
                    flashing -> 0xFF00E676.toInt()
                    s > 0.5f -> 0xFF00E5FF.toInt()
                    handSeen -> 0xFF00E676.toInt()
                    else -> 0xFFFF9100.toInt()
                }
                pointer.style = PointerStyle.Dot(
                    sizeDegrees = if (flashing) 1.3f else 0.45f + 0.4f * s,
                    color = Color.WHITE,
                    ringColor = ring,
                    ringDegrees = 0.14f + 0.08f * s,
                )
            }
            // Sixty times a second while the cursor moves, something is carried or the dot is changing; fifteen
            // while everything is still (a move is still noticed within a fifteenth of a second).
            val busy = nowMs - tickMovedAt < 500 || carried != null || flashing || abs(target - cursorLevel) > 0.02f || !seated || faceLockOn || nowMs - barsPulledAt < 500
            main.postDelayed(this, if (busy) 16 else 66)
        }
    }
    private var framePanel: SpatialPanel? = null
    // A double tap on an icon picks it up, but only once it is clear the taps aren't the start of four (calibrate):
    // otherwise the window would be carried off for a moment and put back.
    private var moveSeat: Seat? = null
    private val pendingMove = Runnable { moveSeat?.let { moveSeat = null; startMove(it) } }
    private var quickTaps = 0
    private var lastQuickTap = 0L
    // Six quick taps anywhere on the temple always free the view from 3D lock and bring it back in front of you.
    // Counted on every single-finger tap, whatever the cursor is on, so it still works when 3D lock has welded
    // the view off to one side and nothing else can be reached.
    private var escapeTaps = 0
    private var lastEscapeTap = 0L
    private var tickNode: Any? = null
    private var tickX = 0f
    private var tickY = 0f
    private var tickMovedAt = 0L
    private var captionAt = 0L

    // ---- temple touchpad ----

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (wrongDevice) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downTime = event.eventTime; maxPointers = 1; scrolling = false; cardScrolling = false; downHit = pointer.hit
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, event.pointerCount)
                if (scrolling) { dragEnd(scrollU, scrollV); scrolling = false }
            }
            MotionEvent.ACTION_MOVE -> if (maxPointers == 1) {
                // A slide that starts with the cursor on A Eye's answer card scrolls the card, not the phone.
                if (!scrolling && !cardScrolling && abs(event.x - downX) > SCROLL_START_PX) {
                    if (cardShown && downHit?.node === aiCardPanel) { cardScrolling = true; cardScrollX = event.x } else startScroll(event.x)
                }
                if (cardScrolling) {
                    aiCard.scrollBy((event.x - cardScrollX) * AI_CARD_SCROLL_GAIN)
                    cardScrollX = event.x
                    if (event.eventTime - cardScrollDrawn >= 30) { cardScrollDrawn = event.eventTime; aiCardPanel.update() }
                }
                if (scrolling && event.eventTime - lastMoveSent >= 12) {
                    lastMoveSent = event.eventTime
                    dragMove(scrollU, fingerV(event.x))
                }
            }
            MotionEvent.ACTION_UP -> {
                if (cardScrolling) { cardScrolling = false; aiCardPanel.update() }
                else if (scrolling) { dragEnd(scrollU, fingerV(event.x)); scrolling = false }
                else when {
                    maxPointers >= 2 -> twoFingerTap()
                    abs(event.x - downX) < TAP_PX && event.eventTime - downTime < TAP_MS -> {
                        // Count every single-finger tap towards the six-tap escape first, whatever it lands on, so it
                        // works even when 3D lock has welded the view off to one side and nothing can be reached.
                        escapeTaps = if (event.eventTime - lastEscapeTap < ESCAPE_TAP_MS) escapeTaps + 1 else 1
                        lastEscapeTap = event.eventTime
                        if (escapeTaps >= 6) {
                            escapeTaps = 0; quickTaps = 0
                            main.removeCallbacks(iconOpen); main.removeCallbacks(pendingMove); moveSeat = null; iconTapNode = null
                            Log.i(TAG, "six taps: free the 3D lock")
                            freeFrom3dLock()
                        }
                        // A tap aimed at a floating app window goes straight to that window. The four-quick-taps
                        // calibrate and the double-tap pick-up are for the glasses' own panels; running them here
                        // ate every third tap and recentred the view on the fourth while navigating inside an app.
                        else if (downHit?.node === appSurface || downHit?.node === appBarPanel || hubDesk.owns(downHit?.node)) { quickTaps = 0; tap() }
                        else {
                            // Four quick taps in a row calibrate (the fourth does that instead of tapping).
                            quickTaps = if (event.eventTime - lastQuickTap < QUAD_TAP_MS) quickTaps + 1 else 1
                            lastQuickTap = event.eventTime
                            when {
                                quickTaps >= 4 -> { quickTaps = 0; main.removeCallbacks(iconOpen); main.removeCallbacks(pendingMove); moveSeat = null; iconTapNode = null; Log.i(TAG, "four taps: calibrate"); calibrate() }
                                // The third of a quick run does nothing itself (it is on its way to four); it calls off a pick-up the first two asked for.
                                quickTaps == 3 -> { main.removeCallbacks(pendingMove); moveSeat = null; main.removeCallbacks(iconOpen); iconTapNode = null }
                                else -> tap()
                            }
                        }
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> { cardScrolling = false; if (scrolling) { dragEnd(scrollU, scrollV); scrolling = false } }
        }
        return true
    }

    // A finger goes down on the phone where the dot is (or mid-screen) and follows the finger on the temple.
    private fun startScroll(touchX: Float) {
        // With the cursor in one of the Hub's windows, the slide scrolls that window; anywhere else, the phone.
        scrollWindow = hubDesk.surfaceOf(pointer.hit?.node)
        val hit = pointer.hit?.takeIf { it.node === screen || it.node === marksPanel || scrollWindow != null }
        scrollU = hit?.u ?: 0.5f
        scrollV = hit?.v ?: 0.5f
        scrollOriginX = touchX
        scrolling = true
        val w = scrollWindow
        if (w != null) hubDesk.drag(w, HubLink.DRAG_START, scrollU, scrollV) else link.dragStart(scrollU, scrollV)
    }

    private fun dragMove(u: Float, v: Float) { val w = scrollWindow; if (w != null) hubDesk.drag(w, HubLink.DRAG_MOVE, u, v) else link.dragMove(u, v) }
    private fun dragEnd(u: Float, v: Float) { val w = scrollWindow; if (w != null) hubDesk.drag(w, HubLink.DRAG_END, u, v) else link.dragEnd(u, v); scrollWindow = null }

    // Towards the eye (x grows) moves the finger up the phone, so the page scrolls down.
    private fun fingerV(touchX: Float) =
        (scrollV - (touchX - scrollOriginX) / TOUCHPAD_LENGTH * SCROLL_GAIN).coerceIn(0.01f, 0.99f)

    // Two fingers on the temple: on an app's icon, the app is picked up (or put down); anywhere else, the whole
    // view comes round to where you are looking.
    private fun twoFingerTap() {
        Log.i(TAG, "two-finger tap")
        if (carried != null) { dropMove(); return }
        val seat = seatOf((downHit ?: pointer.hit)?.node)
        if (seat != null) startMove(seat) else recenterView()
    }

    // A tap on an app's icon opens or closes its window; two quick taps pick it up to move. So a single tap
    // waits a moment for a second before it acts.
    private var iconTapNode: Any? = null
    private var iconTapAt = 0L
    private val iconOpen = Runnable {
        val node = iconTapNode ?: return@Runnable
        iconTapNode = null
        when (node) {
            phoneIconPanel -> pressPhoneIcon()
            eyeIconPanel -> aiPress(AiButtons.A_EYE)
            displayIconPanel -> pressDisplayIcon()
            perfIconPanel -> { perfIcon.flash = true; perfIconPanel.update(); main.postDelayed({ perfIcon.flash = false; if (perfShown) perfIconPanel.update() }, 160); setPerfOpen(!perfOpen) }
            appsIconPanel -> { appsIcon.flash = true; appsIconPanel.update(); main.postDelayed({ appsIcon.flash = false; if (appsShown) appsIconPanel.update() }, 160); setAppsOpen(!appsOpen) }
            bars[0].panel, bars[1].panel -> status(if (barsOn) "Bars on: turn past one and the view comes with you · two taps on a bar pick it up"
                else "Bars off (they are close together): two taps on one pick it up, then put it where your turning space should end")
            bars[2].panel, bars[3].panel -> status(if (flatBarsOn) "Top and bottom bars on: look past one and the view comes with you · two taps pick one up"
                else "Top and bottom bars off (they are level): two taps on one pick it up, then put it as high or as low as you want to look")
            hubIconPanel -> { hubIcon.flash = true; hubIconPanel.update(); main.postDelayed({ hubIcon.flash = false; hubIconPanel.update() }, 160); setHubOpen(!hubOpen) }
            togglesPanel -> pressToggle(togglePress)
            else -> widgetOf(node)?.let { toggleWidget(it) }
        }
    }

    private fun iconTap(node: Any?) {
        val now = SystemClock.uptimeMillis()
        if (iconTapNode === node && now - iconTapAt < DOUBLE_TAP_MS) {
            main.removeCallbacks(iconOpen)
            iconTapNode = null
            Log.i(TAG, "double tap on an icon: pick it up")
            moveSeat = seatOf(node)
            main.removeCallbacks(pendingMove)
            main.postDelayed(pendingMove, QUAD_TAP_MS)
            return
        }
        iconTapNode = node
        iconTapAt = now
        main.removeCallbacks(iconOpen)
        main.postDelayed(iconOpen, DOUBLE_TAP_MS)
    }

    private fun tap() {
        if (carried != null) { Log.i(TAG, "tap: put the view down (it was being moved)"); dropMove(); return }  // while carrying a group, any tap puts it down
        if (hubDesk.carrying) { hubDesk.drop(); return }  // and a Hub window the same
        val hit = downHit ?: pointer.hit ?: run { Log.i(TAG, "tap: the cursor is on nothing"); return }
        // A CPU widget: one tap switches it open / minimised, two pick it up (as the app icons).
        widgetOf(hit.node)?.let { w ->
            Log.i(TAG, "tap on the ${w.full.title} widget (" + (if (w.minimised) "minimised" else "open") + ")")
            iconTap(hit.node)
            return
        }
        if (hit.node === pricePanel) { priceTap(hit); return }
        // One of the Hub's windows (or its bar): the tap goes to that window on the phone.
        if (hubDesk.tap(hit)) { hubIcon.open = hubOpen || !hubDesk.isEmpty; hubIconPanel.update(); return }
        // Every tap goes to the log with what the cursor was on: the way to find a tap that "does nothing".
        val on = when (hit.node) {
            screen -> "the phone screen"
            marksPanel -> "the phone screen (through the numbers layer)"
            phoneIconPanel -> "the Phone icon"
            eyeIconPanel -> "the A Eye icon"
            displayIconPanel -> "the Menu icon"
            perfIconPanel -> "the Explorer icon"
            hubIconPanel -> "the Hub icon"
            togglesPanel -> "the toggles"
            bars[0].panel, bars[1].panel, bars[2].panel, bars[3].panel -> "a bar"
            hubPanel -> "the Hub's list of phone apps"
            perfPanel -> "the Explorer" + perfView.buttonAt(hit.pixelX, hit.pixelY, 3f).let { if (it == PerfPanel.NONE) ", between its buttons: ignored" else "'s button $it" }
            arrowPanel -> "the pocket-mode arrow (the screen under its point)"
            displayPanel -> "the Menu" + if (displayView.buttonAt(hit.pixelX, hit.pixelY, 3f) == DisplayButtons.NONE) ", between its buttons: ignored" else "'s button ${displayView.buttonAt(hit.pixelX, hit.pixelY, 3f)}"
            connectPanel -> "the connect card"
            keyboardPanel -> if (keyboardOpen) "the keyboard" else "the hidden keyboard: ignored"
            keyboardButtonPanel -> "the keyboard button"
            toolbarPanel -> "the toolbar"
            previewPanel -> "the typing strip: ignored"
            aiHeaderPanel, aiPanel, aiCardPanel -> when (aiButtonAt(hit, 3f)) {
                AiButtons.NONE -> "an A Eye panel, between its buttons: ignored"
                else -> "A Eye's button ${aiButtonAt(hit, 3f)}"
            }
            aiCaptionPanel -> "A Eye's caption: ignored"
            else -> "something else: ignored"
        }
        Log.i(TAG, "tap on $on, ${(hit.u * 100).roundToInt()}% across, ${(hit.v * 100).roundToInt()}% down")
        when (hit.node) {
            phoneIconPanel, eyeIconPanel, displayIconPanel, perfIconPanel, appsIconPanel, hubIconPanel, bars[0].panel, bars[1].panel, bars[2].panel, bars[3].panel -> iconTap(hit.node)
            togglesPanel -> { togglePress = togglesView.switchAt(hit.pixelX, hit.pixelY); iconTap(hit.node) }
            hubPanel -> hubPress(hubView.buttonAt(hit.pixelX, hit.pixelY, 3f))
            displayPanel -> displayPress(displayView.buttonAt(hit.pixelX, hit.pixelY, 3f))
            perfPanel -> perfPress(perfView.buttonAt(hit.pixelX, hit.pixelY, 3f))
            appsPanel -> appsPress(appsView.buttonAt(hit.pixelX, hit.pixelY, 3f))
            appBarPanel -> appBarPress(appBar.buttonAt(hit.pixelX, hit.pixelY, 3f))
            appSurface -> appDisplay?.display?.displayId?.let { d ->
                if (!shell.send("input -d $d tap ${(hit.u * APP_WIN_W).roundToInt()} ${(hit.v * APP_WIN_H).roundToInt()}")) status("The helper has stopped: run app_windows_on.bat again")
                else if (topKeeper.refused) status("Run app_windows_on.bat once more: it gives the permission that keeps this window open")
            }
            connectPanel -> connectView.keyAt(hit.pixelX, hit.pixelY)?.let { key ->
                connectView.flash = key
                pinKey(key)
                main.postDelayed({ connectView.flash = null; connectPanel.update() }, 160)
            }
            screen, marksPanel -> { hubDesk.dropFocus(); link.tap(hit.u, hit.v) }  // typing goes to the phone's own screen again
            arrowPanel -> arrowTap()
            keyboardPanel -> if (keyboardOpen) {
                keyboard.keyAt(hit.pixelX, hit.pixelY, KEY_SNAP_PX)?.let {
                    keyboard.press(it)
                    keyboard.flash(it)
                    main.postDelayed({ keyboard.flash(null); keyboardPanel.update() }, 160)
                }
                keyboardPanel.update()
            }
            keyboardButtonPanel -> setKeyboard(!keyboardOpen)
            toolbarPanel -> toolbarPanel.performClickAt(hit)
            aiHeaderPanel, aiPanel, aiCardPanel -> aiButtonAt(hit, 3f).let { if (it != AiButtons.NONE) aiPress(it) }
        }
    }

    // Buttons on the glasses must not type: only the floating keyboard does.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = if (wrongDevice) super.dispatchKeyEvent(event) else when (event.keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> super.dispatchKeyEvent(event)
        else -> {
            // The temple's other gestures come as keys (which ones, the log says). Back, on an app's icon,
            // picks the app up like two fingers would.
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                Log.i(TAG, "key ${event.keyCode} from the temple" + (if (pointer.hit != null) " (cursor on ${pointer.hit?.node?.javaClass?.simpleName})" else ""))
                if (event.keyCode == KeyEvent.KEYCODE_BACK && (carried != null || seatOf(pointer.hit?.node) != null)) twoFingerTap()
            }
            true
        }
    }

    // ---- voice tapping ----

    private fun showMarks(marks: List<MarksView.Mark>) {
        currentMarks = marks
        val mv = marksView ?: return
        mv.marks = marks
        marksPanel?.let { it.opacity = if (marks.isEmpty()) HIDDEN else 1f; it.update() }
    }

    // The microphone streams to the phone while connected and switched on (the toolbar's Mic button).
    private fun updateMic() {
        val on = micWanted && connected && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (on) mic.start() else mic.stop()
        toolbar.showMic(on)
        toolbarPanel.update()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (wrongDevice) return
        updateMic()
        updateHand()
        if (requestCode == STORAGE_REQUEST && perfOpen) { perfFiles.refresh(); perfPanel.update() }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == DELETE_REQUEST) {
            status(if (resultCode == RESULT_OK) "Deleted" else "Not deleted")
            if (perfOpen) { perfFiles.refresh(); perfPanel.update() }
        }
    }

    // ---- voice actions at the cursor: "long press" ----

    private fun voiceAction(action: Int) {
        when (action) {
            Link.ACTION_LONG_PRESS -> longPress()
        }
    }

    private fun screenHit(hit: PointerHit?) = hit?.takeIf { it.node === screen || it.node === marksPanel }

    private fun status(text: String) { toolbar.showStatus(text); toolbarPanel.update() }

    // "Long press": the finger presses where you look for a second.
    private fun longPress() {
        val hit = screenHit(pointer.hit) ?: run { status("Look at the phone screen, then say \"long press\""); return }
        val u = hit.u; val v = hit.v
        link.dragStart(u, v)
        main.postDelayed({ link.dragEnd(u, v) }, LONG_PRESS_MS)
        status("Long press")
    }

    // ---- pinch to tap ----

    // The camera runs for the hand (pinch to tap), for A Eye, or for both; off when neither wants it.
    private fun updateHand() {
        val allowed = checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val forHand = handOn && allowed
        val forEye = aiOn && allowed
        main.removeCallbacks(retryCamera)
        when {
            !forHand && !forEye -> if (pinch.isRunning) pinch.stop()
            !pinch.isRunning -> pinch.start(forHand, forEye)
            pinch.hand != forHand || pinch.eye != forEye -> {
                // A Eye wants bigger pictures than the hand tracker: the camera is closed, and opened again the
                // new way as soon as it has closed.
                pinch.stop()
                pinch.start(forHand, forEye)
            }
        }
        if (!forHand) handSeen = false
        toolbar.showHand(handOn, handSeen)
        toolbarPanel.update()
        if (bonesShown) { handView.note = if (forHand) "" else if (!allowed) "No camera permission" else "Hand tracking is off (the ✋ on the top bar)"; handPanel.update() }
    }

    private val retryCamera = Runnable { if (resumed) updateHand() }

    private val pinchListener = object : PinchTracker.Listener {
        override fun onHand(visible: Boolean) {
            handSeen = visible
            toolbar.showHand(handOn, visible)
            toolbarPanel.update()
        }

        // The pinch acts where the cursor is when the fingers close.
        // Live on the top bar while your hand is in view, so you can see how close a pinch is.
        override fun onGap(gap: Float) {
            if (!handSeen) return
            val pinched = gap < PinchTracker.PINCH_CLOSE
            toolbar.showStatus(if (pinched) "✋ pinched" else "✋ fingertips ${"%.2f".format(gap)} (pinch < ${PinchTracker.PINCH_CLOSE})")
            toolbarPanel.update()
        }

        // The tap happens the moment the fingertips touch, where the cursor is then (no waiting for the fingers
        // to open again, and no dragging: moving the hand while pinched does nothing).
        override fun onPinchStart() {
            pinchFlashUntil = SystemClock.uptimeMillis() + 250  // the cursor flashes: the pinch was seen
            val hit = pointer.hit
            Log.i(TAG, "pinch tap on ${hit?.node?.javaClass?.simpleName ?: "nothing"}")
            downHit = hit
            tap()
        }

        override fun onPinchMove(dy: Float) = Unit
        override fun onPinchEnd() = Unit

        override fun onHandBones(picture: Bitmap, points: FloatArray?, gap: Float, pinched: Boolean, turn: Int) {
            if (!bonesShown) return
            handView.note = ""
            handView.show(picture, points, gap, pinched, turn)
            handPanel.update()
        }

        // The camera wouldn't open, or stopped by itself: a few more tries, then say so.
        override fun onCameraLost() {
            handSeen = false
            toolbar.showHand(handOn, false)
            toolbarPanel.update()
            lockAsked = 0L
            pendingAsk = 0
            val again = resumed && cameraRetries < 3
            if (again) { cameraRetries++; main.removeCallbacks(retryCamera); main.postDelayed(retryCamera, 1500) }
            if (bonesShown) { handView.note = if (again) "The camera stopped. Trying again…" else "No camera"; handPanel.update() }
            if (aiOn) {
                aiView.picture = null
                aiView.note = if (again) "The camera stopped. Trying again…" else "No camera. Switch A Eye off and on."
                aiPanel.update()
                if (!again) say("The camera isn't available")
            }
        }

        override fun onEyeFrame(picture: Bitmap, jpeg: ByteArray) = aiFrame(picture, jpeg)
        override fun onEyeShot(picture: Bitmap?, pictures: List<ByteArray>) = aiShot(picture, pictures)
    }

    // ---- the Display panel ----

    /**
     * Keeps [enhancer] between the session and the scene: the session starts with the scene's own renderer (and
     * again whenever it restarts, on focus or a new surface), so this runs with every tick. Setting it is a
     * single field write, read by the drawing thread at its next frame.
     */
    private fun installEnhancer() {
        val session = host.session
        if (session.renderer !== enhancer) session.renderer = enhancer
    }

    private fun pressDisplayIcon() {
        displayIcon.flash = true
        displayIconPanel.update()
        main.postDelayed({ displayIcon.flash = false; displayIconPanel.update() }, 160)
        setDisplayOpen(!displayOpen)
    }

    private fun setDisplayOpen(open: Boolean) {
        if (open == displayOpen) return
        displayOpen = open
        displayIcon.open = open
        displayIconPanel.update()
        if (open) {
            displayView.hover = DisplayButtons.NONE
            displayView.note = displayNote()
            readGlasses()
            layoutPanels()
            scene.add(displayPanel)
            displayPanel.update()
            status("Menu open (under its icon)")
        } else scene.remove(displayPanel)
        Log.i(TAG, "menu " + if (open) "opened" else "closed")
    }

    // ---- the Performance Explorer ----

    private fun setPerfOpen(open: Boolean) {
        if (open == perfOpen) return
        perfOpen = open
        perfIcon.open = open
        if (open) {
            perfView.hover = PerfPanel.NONE
            perfView.opened()
            layoutPanels()
            scene.add(perfPanel)
            perfIconPanel.update(); perfPanel.update()
            perfSampler.start(profileInterval())
            status("Performance Explorer open (under its icon)")
        } else {
            main.removeCallbacks(perfAnimate)
            perfSampler.stop()
            scene.remove(perfPanel)
            perfIconPanel.update()
            status("Performance Explorer closed")
        }
        Log.i(TAG, "performance explorer " + if (open) "opened" else "closed")
    }

    /** The Menu's Explorer switch: its icon in the row of apps (on), or nothing of it at all (off). */
    private fun applyExplorer(say: Boolean) {
        val on = displaySettings.explorer
        if (on == perfShown) return
        perfShown = on
        if (on) {
            layoutPanels()
            scene.add(perfIconPanel)
            perfIconPanel.update()
            if (say) status("Explorer app on: its icon is left of the Menu's; tap it to open")
        } else {
            setPerfOpen(false)
            if (carried === perfSeat) { carried = null; layoutPanels(); updateIcons() }
            scene.remove(perfIconPanel)
            if (say) status("Explorer app off")
        }
        Log.i(TAG, "performance explorer app " + if (on) "on (icon in the row)" else "off")
    }

    // ---- the app launcher ----

    private fun setAppsOpen(open: Boolean) {
        if (open == appsOpen) return
        appsOpen = open
        appsIcon.open = open
        if (open) {
            closeAppWindow()  // the grid takes the window's place
            shell.ping()      // so we know, by the time an app is picked, whether the helper is there
            appsView.hover = LauncherView.NONE
            appsView.opened()
            layoutPanels()
            scene.add(appsPanel)
            appsIconPanel.update(); appsPanel.update()
            status("App launcher open (under its icon)")
        } else {
            scene.remove(appsPanel)
            appsIconPanel.update()
            status("App launcher closed")
        }
        Log.i(TAG, "app launcher " + if (open) "opened" else "closed")
    }

    /** The Menu's Apps switch: the launcher's icon in the row (on), or nothing of it at all (off). */
    private fun applyLauncher(say: Boolean) {
        val on = displaySettings.launcher
        if (on == appsShown) return
        appsShown = on
        if (on) {
            layoutPanels()
            scene.add(appsIconPanel)
            appsIconPanel.update()
            if (say) status("Launcher on: its icon is far left; tap it to open the glasses' apps")
        } else {
            setAppsOpen(false)
            if (carried === appsSeat) { carried = null; layoutPanels(); updateIcons() }
            scene.remove(appsIconPanel)
            if (say) status("Launcher off")
        }
        Log.i(TAG, "app launcher " + if (on) "on (icon in the row)" else "off")
    }

    private fun appsPress(id: Int) {
        if (id == LauncherView.NONE) return
        appsView.flash = id
        appsPanel.update()
        main.postDelayed({ appsView.flash = LauncherView.NONE; if (appsOpen) appsPanel.update() }, 160)
        appsView.press(id)
        if (appsOpen) appsPanel.update()
    }

    private val appsListener = object : LauncherView.Listener {
        override fun close() = setAppsOpen(false)
        override fun refresh() { appList.refresh(); status("Reading the apps again") }
        override fun uninstall(entry: AppList.Entry) {
            runCatching {
                startActivity(android.content.Intent(android.content.Intent.ACTION_DELETE, android.net.Uri.parse("package:" + entry.component.packageName))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                appsView.uninstallMode = false
                status("Android asks whether to remove ${entry.label} (on the glasses' 2D screen); press ⟳ here afterwards")
            }.onFailure { status("Couldn't ask to remove ${entry.label}: $it") }
        }
        override fun launch(entry: AppList.Entry) {
            if (openAppWindow(entry)) return
            if (appList.launch(entry.component)) {
                setAppsOpen(false)
                status("No helper heard, so ${entry.label} opened full-screen. For a floating window, run app_windows_on.bat once after each restart of the glasses")
            } else status("Couldn't open ${entry.label}")
        }
    }


    // ---- the Hub: the phone's apps in windows of their own ----

    private fun setHubOpen(open: Boolean) {
        if (open == hubOpen) return
        hubOpen = open
        hubIcon.open = open || !hubDesk.isEmpty
        if (open) {
            hubView.hover = LauncherView.NONE
            if (!connected) { hubList.clearRemote(); hubView.emptyNote = "Not connected to the phone" }
            else if (!hubAsked || hubList.entries.isEmpty()) { hubView.emptyNote = ""; hubList.refresh() }
            hubView.opened()
            layoutPanels()
            scene.add(hubPanel)
            hubPanel.update()
            status(if (connected) "Hub: pick one of your phone's apps to open it in a window" else "Hub: connect to the phone first")
        } else {
            scene.remove(hubPanel)
        }
        hubIconPanel.update()
        Log.i(TAG, "hub: list of phone apps " + if (open) "opened" else "closed")
    }

    private fun hubPress(id: Int) {
        if (id == LauncherView.NONE) return
        hubView.flash = id
        hubPanel.update()
        main.postDelayed({ hubView.flash = LauncherView.NONE; if (hubOpen) hubPanel.update() }, 160)
        hubView.press(id)
        if (hubOpen) hubPanel.update()
    }

    private val hubListener = object : LauncherView.Listener {
        override fun close() = setHubOpen(false)
        override fun refresh() = Unit
        override fun uninstall(entry: AppList.Entry) = Unit
        override fun launch(entry: AppList.Entry) {
            if (!connected) { status("Hub: connect to the phone first"); return }
            setHubOpen(false)
            hubDesk.open(entry.component.flattenToString(), entry.label)
            hubIcon.open = true
            hubIconPanel.update()
            status("Opening ${entry.label} in a window…")
        }
    }

    // Whether the phone can run app windows; when it can't, what to do about it, shown big (it is a thing to do on the phone).
    private fun hubState(state: Int, note: String) {
        Log.i(TAG, "hub: the phone says " + when (state) { HubLink.READY -> "ready"; HubLink.NO_SHIZUKU -> "Shizuku isn't running"; HubLink.NOT_ALLOWED -> "not allowed in Shizuku yet"; else -> "failed" } + if (note.isEmpty()) "" else ": $note")
        if (state == HubLink.READY) { hubView.emptyNote = ""; return }
        hubAsked = false
        hubList.clearRemote()
        hubView.emptyNote = when (state) { HubLink.NO_SHIZUKU -> "Start Shizuku on the phone, then ⟳"; HubLink.NOT_ALLOWED -> "Allow Phone App in Shizuku, then ⟳"; else -> "The phone couldn't start it: ⟳ to try again" }
        if (hubOpen) hubPanel.update()
        showNotice(if (state == HubLink.NOT_ALLOWED) "Allow it on the phone" else "App windows need Shizuku", note)
    }

    private fun hubApps(apps: List<Pair<String, String>>) {
        val entries = apps.mapNotNull { (app, label) ->
            val component = android.content.ComponentName.unflattenFromString(app) ?: return@mapNotNull null
            (hubEntries[app]?.takeIf { it.label == label } ?: AppList.Entry(label, component, rayneo = true)).also { hubEntries[app] = it }
        }
        hubList.setRemote(entries)
        hubView.emptyNote = if (entries.isEmpty()) "The phone has no apps to offer" else ""
        if (hubOpen) hubPanel.update()
        Log.i(TAG, "hub: the phone offers ${entries.size} apps")
    }

    // Icons arrive one after another: the list is redrawn a few times a second while they do, not once for each.
    private fun hubIconArrived(app: String, icon: Bitmap) {
        hubEntries[app]?.icon = icon
        if (!hubOpen || hubRedraw) return
        hubRedraw = true
        main.postDelayed({ hubRedraw = false; if (hubOpen) hubPanel.update() }, 250)
    }

    // ---- an app in a floating window ----

    /** Opens [entry] in a floating window under the Apps icon; false when the helper isn't there to do it (the caller opens it full-screen). */
    private fun openAppWindow(entry: AppList.Entry): Boolean {
        if (!shell.connected) { Log.i(TAG, "app windows: no helper connected; ${entry.label} opens full-screen"); return false }
        closeAppWindow()
        setAppsOpen(false)
        appWindow = entry
        appBar.title = entry.label
        lateinit var node: io.github.alexskuznetsov.xrspatial.scene.SpatialSurface
        node = io.github.alexskuznetsov.xrspatial.scene.SpatialSurface(APP_WIN_W, APP_WIN_H, APP_WIN_WIDTH, at(0f, 0f, seat = appsSeat)) { s: Surface? ->
            if (appSurface !== node) return@SpatialSurface
            if (s == null) { appDisplay?.surface = null; return@SpatialSurface }
            main.post {
                if (appSurface !== node) return@post
                val d = appDisplay
                if (d != null) { d.surface = s; return@post }
                runCatching {
                    val made = getSystemService(android.hardware.display.DisplayManager::class.java).createVirtualDisplay(
                        "Glasses App window", APP_WIN_W, APP_WIN_H, APP_WIN_DPI, s,
                        android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
                    appDisplay = made
                    val id = made.display.displayId
                    Log.i(TAG, "app windows: screen $id made (${APP_WIN_W}x$APP_WIN_H); putting ${entry.label} on it")
                    val pkg = entry.component.packageName
                    shell.send("am force-stop $pkg")
                    shell.send("am start --display $id -n $pkg/${entry.component.className}")
                    // RayNeo's launcher force-stops whichever app leaves the "front"; this app is under a
                    // name the launcher protects, and TopKeeper keeps the window's app named as in front.
                    topKeeper.start(pkg)
                    status("${entry.label} is opening in a window (look at it and tap; ◀ Back and ✕ are on its bar)")
                }.onFailure { status("Couldn't make a screen for ${entry.label}: $it"); Log.w(TAG, "app windows: $it"); closeAppWindow() }
            }
        }
        appSurface = scene.add(node)
        scene.add(appBarPanel)
        layoutPanels()
        appBarPanel.update()
        return true
    }

    private fun closeAppWindow() {
        val e = appWindow ?: return
        appWindow = null
        topKeeper.stop()
        shell.send("am force-stop ${e.component.packageName}")
        appSurface?.let { scene.remove(it) }; appSurface = null
        scene.remove(appBarPanel)
        runCatching { appDisplay?.release() }; appDisplay = null
        Log.i(TAG, "app windows: ${e.label} closed")
    }

    private fun appBarPress(id: Int) {
        val d = appDisplay?.display?.displayId ?: return
        appBar.flash = id; appBarPanel.update()
        main.postDelayed({ appBar.flash = AppBarView.NONE; if (appWindow != null) appBarPanel.update() }, 160)
        val x = APP_WIN_W / 2
        when (id) {
            AppBarView.BACK -> shell.send("input -d $d keyevent 4")
            AppBarView.UP -> shell.send("input -d $d swipe $x ${APP_WIN_H * 3 / 10} $x ${APP_WIN_H * 7 / 10} 250")   // the page moves down: what is above comes into view
            AppBarView.DOWN -> shell.send("input -d $d swipe $x ${APP_WIN_H * 7 / 10} $x ${APP_WIN_H * 3 / 10} 250")
            AppBarView.CLOSE -> { closeAppWindow(); status("Window closed") }
        }
    }

    // ---- the CPU widgets ----

    /** Puts the CPU widgets out on the bubble (each open or minimised, as left) or takes them away. */
    private fun applyWidgets(say: Boolean) {
        if (!widgetsOn && cpuWidgets.any { carried === it.seat }) carried = null
        layoutPanels()
        for (w in cpuWidgets) showWidget(w)
        updateIcons()
        widgetPace()
        if (widgetsOn && resumed) cpuMeter.start() else cpuMeter.stop()
        perfView.widgetsOn = widgetsOn
        if (perfOpen) perfPanel.update()
        if (say) status(if (widgetsOn) "CPU widgets on the bubble: tap one to minimise it, tap twice to move it" else "CPU widgets put away")
        Log.i(TAG, "cpu widgets " + if (widgetsOn) "on" else "off")
    }

    // The panel of [w] that should be in the scene: its open or minimised one while the widgets are on, else none.
    private fun showWidget(w: WidgetSlot) {
        val want = if (widgetsOn) w.panel else null
        if (w.shown === want) return
        w.shown?.let { scene.remove(it) }
        w.shown = want
        want?.let { w.view.hover = false; scene.add(it); it.update() }
    }

    private fun toggleWidget(w: WidgetSlot) {
        w.minimised = !w.minimised
        prefs.edit().putBoolean(w.key + "_min", w.minimised).apply()
        showWidget(w)
        widgetPace()
        status("${w.full.title}: " + if (w.minimised) "minimised (tap to open)" else "open (tap to minimise)")
    }

    // Once a second while a widget is open; every two seconds when they are all minimised.
    private fun widgetPace() { cpuMeter.intervalMs = if (cpuWidgets.all { it.minimised }) 2000L else 1000L }

    private fun perfPress(id: Int) {
        if (id == PerfPanel.NONE) return
        perfView.flash = id
        perfPanel.update()
        main.postDelayed({ perfView.flash = PerfPanel.NONE; if (perfOpen) perfPanel.update() }, 160)
        perfView.press(id)
        if (perfOpen) perfPanel.update()
    }

    // The needles ease to a new reading over a few redraws (not a steady stream: the glasses' tracking comes first).
    private val perfAnimate = object : Runnable {
        override fun run() {
            if (!perfOpen || perfAnimateLeft <= 0) return
            perfAnimateLeft--
            perfPanel.update()
            if (perfAnimateLeft > 0 && perfView.needlesMoving) main.postDelayed(this, 100)
        }
    }

    // ---- Boost: what an app may do to give itself the glasses' full attention, and nothing it may not ----
    //
    //  - lets go of this app's own spare memory;
    //  - asks Android to drop the idle background processes of other installed (non-system) apps: Android only
    //    drops ones it counts as safe to drop. Once, at the press: repeating it only makes them restart, which
    //    costs more than it saves. The glasses' own system and tracking services are never touched;
    //  - raises the priority of the thread that draws the frames, and of the main thread, above ordinary work;
    //  - with the one-time adb grant of WRITE_SECURE_SETTINGS: the system's window animations off.
    // Clock speeds, core assignment and other apps' foreground work belong to the system (root only).
    private var boostOn = false
    private var boostRenderWas = Int.MIN_VALUE
    private var boostMainWas = Int.MIN_VALUE
    private var boostScalesWere: FloatArray? = null

    private fun dropIdleProcesses(): Int {
        val am = getSystemService(android.app.ActivityManager::class.java)
        var n = 0
        for (app in runCatching { packageManager.getInstalledApplications(0) }.getOrDefault(emptyList())) {
            if (app.packageName == packageName) continue
            if (app.flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) continue
            runCatching { am.killBackgroundProcesses(app.packageName); n++ }
        }
        return n
    }

    private fun setBoost(on: Boolean, say: Boolean) {
        boostOn = on
        prefs.edit().putBoolean("boost", on).apply()
        val secure = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED
        val scales = arrayOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
        val words: String
        if (on) {
            val am = getSystemService(android.app.ActivityManager::class.java)
            val before = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
            perfFiles.dropThumbnails()
            Runtime.getRuntime().gc()
            val apps = if (say) dropIdleProcesses() else 0  // once, at the press: not at start-up, and never repeated (they would only restart)
            val tid = steady.renderTid
            if (tid != 0) runCatching {
                if (boostRenderWas == Int.MIN_VALUE) boostRenderWas = android.os.Process.getThreadPriority(tid)
                android.os.Process.setThreadPriority(tid, android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
            }
            runCatching {
                if (boostMainWas == Int.MIN_VALUE) boostMainWas = android.os.Process.getThreadPriority(android.os.Process.myTid())
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            }
            if (secure && boostScalesWere == null) runCatching {
                boostScalesWere = FloatArray(3) { android.provider.Settings.Global.getFloat(contentResolver, scales[it], 1f) }
                for (k in scales) android.provider.Settings.Global.putFloat(contentResolver, k, 0f)
            }
            val after = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
            val freed = (after - before).coerceAtLeast(0L)
            words = "Boost on: ${PerfSampler.bytes(freed)} freed, $apps other apps' idle processes dropped, drawing first" +
                if (secure) ", system animations off" else ""
        } else {
            if (boostRenderWas != Int.MIN_VALUE && steady.renderTid != 0) runCatching { android.os.Process.setThreadPriority(steady.renderTid, boostRenderWas) }
            if (boostMainWas != Int.MIN_VALUE) runCatching { android.os.Process.setThreadPriority(boostMainWas) }
            boostRenderWas = Int.MIN_VALUE; boostMainWas = Int.MIN_VALUE
            boostScalesWere?.let { was -> if (secure) runCatching { for (i in scales.indices) android.provider.Settings.Global.putFloat(contentResolver, scales[i], was[i]) } }
            boostScalesWere = null
            words = "Boost off: priorities and settings back as they were"
        }
        perfView.boostOn = on
        perfView.boostNote = if (on) words else ""
        if (perfOpen) perfPanel.update()
        if (say) status(words)
        Log.i(TAG, "performance explorer: $words")
    }

    private fun profileInterval(): Long = when (displaySettings.profile) { 1 -> 2000L; 2 -> 5000L; else -> 1000L }

    /** The Explorer's profile: what this app controls, nothing else (the rest are suggestions on its page). */
    private fun applyProfile() {
        perfView.profile = displaySettings.profile
        perfView.animate = displaySettings.profile != 2
        perfSampler.setInterval(profileInterval())
    }

    private fun storagePermission(): String =
        if (android.os.Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_IMAGES" else android.Manifest.permission.READ_EXTERNAL_STORAGE

    private val perfListener = object : PerfPanel.Listener {
        override fun close() = setPerfOpen(false)
        override fun profile(index: Int) {
            displaySettings.profile = index; displaySettings.save(); applyProfile()
            status(listOf("Balanced", "Performance", "Power Saving")[index] + " profile")
            Log.i(TAG, "performance explorer: profile $index")
        }
        override fun openFile(e: FileBrowser.Entry) {
            val uri = e.uri ?: run { status("Android opens only media-store items from here: find it under Pictures, Videos or Downloads"); return }
            val i = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, e.mime)
                .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(i); status("Opened in the glasses' own app (on their 2D screen)") }
                .onFailure { status("Nothing on the glasses opens this kind of file") }
        }
        override fun deleteFile(e: FileBrowser.Entry) {
            if (perfFiles.delete(e)) { status("Deleted ${e.name}"); perfFiles.refresh(); return }
            val pi = perfFiles.deleteRequest(e) ?: run { status("Android won't let this app delete ${e.name}"); return }
            runCatching { startIntentSenderForResult(pi.intentSender, DELETE_REQUEST, null, 0, 0, 0) ; status("Android asks you to confirm (on the glasses' 2D screen)") }
                .onFailure { status("Couldn't ask Android to delete it: $it") }
        }
        override fun clear(item: Cleanup.Item) { status("Cleared ${item.name}: ${PerfSampler.bytes(perfCleanup.clear(item))} freed") }
        override fun boost() = setBoost(!boostOn, say = true)
        override fun widgets() {
            widgetsOn = !widgetsOn
            prefs.edit().putBoolean("widgets_on", widgetsOn).apply()
            applyWidgets(say = true)
        }
        override fun release() {
            val before = android.os.Debug.getPss()
            val thumbs = perfFiles.dropThumbnails()
            Runtime.getRuntime().gc()
            val after = android.os.Debug.getPss()
            val words = "Released: $thumbs thumbnails let go, this app ${PerfSampler.bytes(before * 1024L)} → ${PerfSampler.bytes(after * 1024L)}. Android manages other apps' memory itself."
            perfView.setReleased(words); status(words)
            Log.i(TAG, "performance explorer: $words")
        }
        override fun shortcut(intent: android.content.Intent) {
            runCatching { startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); status("Opened Android's settings (on the glasses' 2D screen); come back to this app after") }
                .onFailure { status("That settings screen isn't on these glasses") }
        }
        override fun storageAllowed(): Boolean {
            val p = storagePermission()
            if (checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED) return true
            if (!storageAsked) { storageAsked = true; requestPermissions(if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(p, "android.permission.READ_MEDIA_VIDEO") else arrayOf(p), STORAGE_REQUEST) }
            return false
        }
        override fun trackingLines(): List<String> {
            val raw = steady.lastRaw
            val e = raw?.rotation?.let { eulerDegrees(it) }
            return listOf(
                "Configuration:",
                "Degrees of freedom asked: " + if (displaySettings.sixDof) "6 (bubble fixed in the room)" else "3 (bubble rides on the head)",
                "World lock: " + listOf("free", "auto (follow)", "3D lock (rigid)")[displaySettings.worldLock],
                "Steady: " + if (steady.enabled) "on, taking out %.3f° of jitter at rest".format(steady.stillJitterDegrees) else "off",
                "From the glasses' tracking:",
                "Position reported: " + if (steady.positionTracked) "yes (6DoF data)" else "NO (direction only)",
                "Head yaw %.1f°  pitch %.1f°  roll %.1f°".format(e?.get(0) ?: 0f, e?.get(1) ?: 0f, e?.get(2) ?: 0f),
                "Position x %.3f  y %.3f  z %.3f m".format(raw?.position?.x ?: 0f, raw?.position?.y ?: 0f, raw?.position?.z ?: 0f),
                "Moved %.2f m from the start (farthest %.2f)".format(steady.movedMeters, steady.farthestMeters),
                "Frames %d a second to the display".format(steady.framesPerSecond),
                if (raw == null) "No pose has arrived yet" else "",
            ).filter { it.isNotEmpty() }
        }
    }

    // Yaw, pitch, roll in degrees from a rotation (yaw about up, pitch about right, roll about forward).
    private fun eulerDegrees(q: io.github.alexskuznetsov.xrspatial.Quaternion): FloatArray {
        val f = q.rotate(Vector3(0f, 0f, -1f))
        val u = q.rotate(Vector3.UP)
        val yaw = Math.toDegrees(Math.atan2(-f.x.toDouble(), -f.z.toDouble())).toFloat()
        val pitch = Math.toDegrees(Math.asin(f.y.coerceIn(-1f, 1f).toDouble())).toFloat()
        val r = q.rotate(Vector3.RIGHT)
        val roll = Math.toDegrees(Math.atan2(r.y.toDouble(), u.y.toDouble().coerceAtLeast(1e-6))).toFloat()
        return floatArrayOf(yaw, pitch, roll)
    }

    // ---- the Menu's Glasses page: the glasses' own settings ----

    private val timeouts = longArrayOf(15_000, 60_000, 300_000, 1_800_000)
    private fun timeoutWords(ms: Long) = when { ms < 60_000 -> "${ms / 1000} seconds"; ms < 3_600_000 -> "${ms / 60_000} minute" + (if (ms >= 120_000) "s" else ""); else -> "${ms / 3_600_000} hours" }
    private fun homeComponent() = android.content.ComponentName(this, "io.github.glassesapp.Home")

    /** Reads the glasses' settings into the Menu's Glasses page. */
    private fun readGlasses() {
        val cr = contentResolver
        displayView.sysBrightness = (android.provider.Settings.System.getInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128) / 25.5f).roundToInt().coerceIn(0, 10)
        val am = getSystemService(android.media.AudioManager::class.java)
        val most = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        displayView.sysVolume = (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) * 10f / most).roundToInt()
        displayView.timeoutWords = timeoutWords(android.provider.Settings.System.getLong(cr, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 60_000))
        displayView.homeOn = packageManager.getComponentEnabledSetting(homeComponent()) == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        displayView.glassesNote = if (android.provider.Settings.System.canWrite(this)) "" else "Brightness and sleep need settings_permission.bat run once"
        displayView.animationsOn = android.provider.Settings.Global.getFloat(cr, "animator_duration_scale", 1f) > 0f
        displayView.stayAwake = android.provider.Settings.Global.getInt(cr, "stay_on_while_plugged_in", 0) != 0
        displayView.tapWake = android.provider.Settings.Secure.getInt(cr, "double_tap_to_wake", 0) != 0
        displayView.showTouches = android.provider.Settings.System.getInt(cr, "show_touches", 0) != 0
        displayView.vrBrightness = (android.provider.Settings.System.getInt(cr, "screen_brightness_for_vr", 128) / 25.5f).roundToInt().coerceIn(0, 10)
        displayView.deviceNote = if (secureAllowed()) "" else "Run settings_permission.bat once for these"
        displayView.invalidate()
        if (displayOpen) displayPanel.update()
    }

    private fun secureAllowed() = checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == android.content.pm.PackageManager.PERMISSION_GRANTED

    // The Device page's switches: each writes one of Android's own settings, and says so if the glasses refuse.
    private fun devicePress(id: Int): Boolean {
        val cr = contentResolver
        fun set(what: String, write: () -> Unit) {
            runCatching { write(); status(what); Log.i(TAG, "device setting: $what") }
                .onFailure { status(if (!secureAllowed()) "Not allowed yet: run settings_permission.bat once (tools\\glasses-report)" else "The glasses refused: ${it.message}") }
        }
        when {
            id == DisplayButtons.ANIMATIONS -> { val on = !displayView.animationsOn; val v = if (on) 1f else 0f
                set(if (on) "System animations on" else "System animations off") {
                    for (k in arrayOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")) android.provider.Settings.Global.putFloat(cr, k, v) } }
            id == DisplayButtons.STAY_AWAKE -> { val on = !displayView.stayAwake
                set(if (on) "The glasses stay awake while charging" else "The glasses sleep as usual on charge") { android.provider.Settings.Global.putInt(cr, "stay_on_while_plugged_in", if (on) 7 else 0) } }
            id == DisplayButtons.TAP_WAKE -> { val on = !displayView.tapWake
                set(if (on) "Double tap wakes the glasses" else "Double tap to wake off") { android.provider.Settings.Secure.putInt(cr, "double_tap_to_wake", if (on) 1 else 0) } }
            id == DisplayButtons.TOUCHES -> { val on = !displayView.showTouches
                set(if (on) "Touches shown" else "Touches hidden") { android.provider.Settings.System.putInt(cr, "show_touches", if (on) 1 else 0) } }
            (DisplayButtons.isMinus(id) || DisplayButtons.isPlus(id)) && DisplayButtons.dialOf(id) == DisplayButtons.VR_BRIGHTNESS -> {
                val level = (displayView.vrBrightness + if (DisplayButtons.isPlus(id)) 1 else -1).coerceIn(0, 10)
                set("VR brightness $level") { android.provider.Settings.System.putInt(cr, "screen_brightness_for_vr", (level * 25.5f).roundToInt().coerceIn(1, 255)) } }
            id == DisplayButtons.LINK_DEVELOPER || id == DisplayButtons.LINK_APPS || id == DisplayButtons.LINK_BATTERY || id == DisplayButtons.LINK_STORAGE -> {
                val (action, what) = when (id) {
                    DisplayButtons.LINK_DEVELOPER -> android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS to "Developer options"
                    DisplayButtons.LINK_APPS -> android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS to "Apps"
                    DisplayButtons.LINK_BATTERY -> android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS to "Battery"
                    else -> android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS to "Storage"
                }
                runCatching { startActivity(android.content.Intent(action).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); status("$what opened (on the glasses' 2D screen); come back to this app after") }
                    .onFailure { status("$what isn't on these glasses") }
            }
            else -> return false
        }
        readGlasses()
        return true
    }

    private fun glassesPress(id: Int) {
        if (devicePress(id)) return
        displayView.flash = id
        displayPanel.update()
        main.postDelayed({ displayView.flash = DisplayButtons.NONE; if (displayOpen) displayPanel.update() }, 160)
        val cr = contentResolver
        val canWrite = android.provider.Settings.System.canWrite(this)
        val step = if (DisplayButtons.isPlus(id)) 1 else -1
        fun open(intent: android.content.Intent, what: String) {
            runCatching { startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); status("$what opened (on the glasses' 2D screen); come back to this app after") }
                .onFailure { status("$what isn't on these glasses") }
        }
        when {
            (DisplayButtons.isMinus(id) || DisplayButtons.isPlus(id)) && DisplayButtons.dialOf(id) == DisplayButtons.SYS_BRIGHTNESS -> {
                if (!canWrite) status("Not allowed yet: run settings_permission.bat once (tools\\glasses-report)")
                else runCatching {
                    val level = (displayView.sysBrightness + step).coerceIn(0, 10)
                    android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE, android.provider.Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    android.provider.Settings.System.putInt(cr, android.provider.Settings.System.SCREEN_BRIGHTNESS, (level * 25.5f).roundToInt().coerceIn(1, 255))
                    status("Glasses brightness $level")
                }.onFailure { status("The glasses refused the brightness: $it") }
            }
            (DisplayButtons.isMinus(id) || DisplayButtons.isPlus(id)) -> runCatching {
                val am = getSystemService(android.media.AudioManager::class.java)
                val most = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                val level = (displayView.sysVolume + step).coerceIn(0, 10)
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (level * most / 10f).roundToInt(), 0)
                status("Volume $level")
            }.onFailure { status("The glasses refused the volume: $it") }
            id == DisplayButtons.TIMEOUT -> {
                if (!canWrite) status("Not allowed yet: run settings_permission.bat once (tools\\glasses-report)")
                else runCatching {
                    val now = android.provider.Settings.System.getLong(cr, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 60_000)
                    val next = timeouts.firstOrNull { it > now } ?: timeouts[0]
                    android.provider.Settings.System.putLong(cr, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, next)
                    status("The glasses sleep after ${timeoutWords(next)}")
                }.onFailure { status("The glasses refused: $it") }
            }
            id == DisplayButtons.HOME -> runCatching {
                val on = !displayView.homeOn
                packageManager.setComponentEnabledSetting(homeComponent(),
                    if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    android.content.pm.PackageManager.DONT_KILL_APP)
                status(if (on) "This app can now be the home screen: run make_home.bat to make it so (undo_home.bat puts RayNeo's back)" else "Home is RayNeo's launcher again")
                Log.i(TAG, "home screen entry " + if (on) "on" else "off")
            }.onFailure { status("Couldn't change it: $it") }
            id == DisplayButtons.LINK_WIFI -> open(android.content.Intent(android.provider.Settings.ACTION_WIFI_SETTINGS), "Wi-Fi settings")
            id == DisplayButtons.LINK_BLUETOOTH -> open(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS), "Bluetooth settings")
            id == DisplayButtons.LINK_SETTINGS -> open(android.content.Intent(android.provider.Settings.ACTION_SETTINGS), "Android's settings")
            id == DisplayButtons.LINK_RAYNEO -> open(android.content.Intent().setClassName("com.ffalconxr.mercury.launcher", "com.ffalconxr.mercury.launcher.home.MainActivity"), "RayNeo's home")
        }
        readGlasses()
    }

    private fun displayNote() = when {
        !displaySettings.enabled -> "Off: the picture as it comes"
        else -> "Sharpness ${displaySettings.sharpness} · clarity ${displaySettings.clarity} · phone ${displaySettings.detailSide} px"
    }

    private fun displayPress(id: Int) {
        if (id == DisplayButtons.NONE) return
        displayView.flash = id
        displayPanel.update()
        main.postDelayed({ displayView.flash = DisplayButtons.NONE; if (displayOpen) displayPanel.update() }, 160)
        if (id == DisplayButtons.CLOSE) { setDisplayOpen(false); return }
        if (id == DisplayButtons.POCKET) { pocket(!displayView.pocketOn); return }
        if (id == DisplayButtons.CALIBRATE) { calibrate(); return }
        if (DisplayButtons.isGlasses(id)) { glassesPress(id); return }
        if (id == DisplayButtons.PAGE_NEXT || id == DisplayButtons.PAGE_BACK) { displayView.press(id); if (displayView.page >= DisplayPanel.PAGE_GLASSES) readGlasses(); displayPanel.update(); return }
        val detailBefore = displaySettings.detail
        val pocketAutoBefore = displaySettings.pocketAuto
        if (!displayView.press(id)) return
        if (displaySettings.pocketAuto != pocketAutoBefore && connected) link.blackoutAuto(displaySettings.pocketAuto)
        applyBones()
        applyWorldLock(say = true)
        applyExplorer(say = true)
        applyLauncher(say = true)
        if (steady.enabled != displaySettings.steady) {
            steady.enabled = displaySettings.steady
            status(if (steady.enabled) "Steady on: tracking jitter smoothed out" else "Steady off: tracking as it comes")
        }
        val textBefore = displaySettings.font * 100 + displaySettings.textSize
        displaySettings.save()
        displaySettings.apply(this, enhancer)
        if (displaySettings.font * 100 + displaySettings.textSize != textBefore) redrawText()
        if (displaySettings.detail != detailBefore) {
            if (connected) link.videoDetail(displaySettings.detailSide)
            status("Phone picture up to ${displaySettings.detailSide} px" + if (connected) "" else " (when the phone connects)")
        }
        displayView.note = displayNote()
        displayPanel.update()
        Log.i(TAG, "display: enhance ${displaySettings.enabled}, sharpness ${displaySettings.sharpness}, clarity ${displaySettings.clarity}, " +
            "contrast ${displaySettings.contrast}, brightness ${displaySettings.brightness}, mono ${displaySettings.mono}, phone ${displaySettings.detailSide} px, " +
            "text ${displaySettings.textSize} in ${Fonts.FACES[Fonts.face].name}")
    }

    // Pocket mode: the phone does it; the panel shows what the phone says back.
    private fun pocket(on: Boolean) {
        if (!connected) { say("Not connected to the phone"); return }
        link.blackout(on)
        status(if (on) "Pocket mode…" else "Pocket mode off…")
        Log.i(TAG, "pocket mode asked " + if (on) "on" else "off")
    }

    // ---- the world lock (BubbleLock) ----

    private fun setWorldLock(mode: Int) {
        if (faceLockOn) faceLockOn = false  // 3D lock and Face Lock 3D are different view modes; one ends the other
        if (displaySettings.worldLock == mode) { applyWorldLock(say = true); return }
        // Going into 3D lock (RIGID): bring the whole view in front of you first, THEN weld it. Locking welds the
        // bubble as it stands, so if anything were off to one side it would stay there for good (in RIGID it moves
        // with your head, so turning to find it never helps) — that is what left it stuck. Recentring first means
        // 3D lock always pins what is in front of you, never something you can no longer reach.
        if (mode == 2) recenterView()
        displaySettings.worldLock = mode
        displaySettings.save()
        applyWorldLock(say = true)
        if (displayOpen) displayPanel.update()
    }

    /**
     * The way out of 3D lock: six quick taps on the temple free the view (back to FREE) and bring it round in front
     * of you, whatever state it was in. This never depends on the cursor, a button or voice, so it works even when
     * 3D lock has welded everything off to one side and nothing else can be reached.
     */
    private fun freeFrom3dLock() {
        faceLockOn = false            // frees Face Lock 3D too
        displaySettings.worldLock = 0
        displaySettings.save()
        applyWorldLock(say = false)   // back to FREE: the view moves with your head again
        recenterView()                // and the whole view comes round in front of you
        if (displayOpen) displayPanel.update()
        status("3D unlocked — view back in front of you (six temple taps always do this)")
    }

    // ---- turning the whole view ----

    /** Everything (every group, the bars, the toggles, the Hub's windows) turned [dYaw] degrees round and [dPitch] up. */
    private fun turnView(dYaw: Float, dPitch: Float) {
        for (s in listOf(phoneSeat, eyeSeat, displaySeat, perfSeat, appsSeat, hubSeat, togglesSeat) + cpuWidgets.map { it.seat } + bars.map { it.seat }) {
            s.yaw = turned(s.yaw + dYaw)
            s.pitch += dPitch
        }
        hubDesk.shift(dYaw, dPitch)
        layoutPanels()
    }

    // ---- the Hub's words, said ----

    /** "Hub one/two/three", "minimize", "maps", "open", "walking mode", "maps arrow": true when it was one of them. */
    private fun hubSaid(word: String): Boolean {
        val n = HubWords.hubNumber(word)
        if (n != 0) { callHub(n); return true }
        when (word) {
            HubWords.MINIMIZE -> {
                val w = hubDesk.windowOf(pointer.hit?.node) ?: hubDesk.carried
                if (w == null) say("Look at a Hub window, then say \"minimize\"") else hubDesk.minimise(w)
            }
            HubWords.MAPS, HubWords.OPEN -> {
                val row = if (priceShown) priceView.rows.getOrNull(priceView.hoverRow) else null
                when {
                    row != null -> openRow(priceView.hoverRow)
                    priceShown -> say("Look at a store's row, then say \"${word}\"")
                    word == HubWords.MAPS -> openMaps()
                    else -> say("Look at a shop in the price list, then say \"open\"")
                }
            }
            HubWords.WALKING -> setWalking(!walkingOn)
            HubWords.ARROW -> setArrow(!arrowOn)
            else -> return false
        }
        return true
    }

    /**
     * "Hub two": that window, minimised or not, comes round in front of you; the whole view turns (nothing is moved
     * about). Said again while it is already in front of you, it minimises.
     */
    private fun callHub(n: Int) {
        val w = hubDesk.window(n) ?: run { say("There is no Hub $n open"); return }
        val wasDown = w.minimised
        if (wasDown) hubDesk.restore(w)
        val at = hubDesk.center(w) ?: return
        if (!BubbleGaze.ready) return
        val dYaw = turned(BubbleGaze.yawDegrees - at.first)
        val dPitch = BubbleGaze.pitchDegrees - at.second
        if (!wasDown && abs(dYaw) < IN_FRONT_DEGREES && abs(dPitch) < IN_FRONT_DEGREES) { hubDesk.minimise(w); return }
        turnView(dYaw, dPitch)
        saveSeats()
        status("${w.name} · ${w.label}")
        Log.i(TAG, "hub: called ${w.name}: the view turned ${dYaw.roundToInt()} degrees round, ${dPitch.roundToInt()} up")
    }

    // Google Maps by itself, in a Hub window.
    private fun openMaps() {
        if (!connected) { say("Not connected to the phone"); return }
        hubDesk.openView("https://www.google.com/maps", ShopLink.MAPS_PACKAGE, "Maps")
        status("Opening Google Maps in a window…")
    }

    // ---- the toggles: Walking mode and Maps arrow ----

    private fun pressToggle(which: Int) {
        if (which == TogglesView.NONE) { status("Toggles: tap Walking mode or Maps arrow · two taps pick the strip up"); return }
        togglesView.flash = which; togglesPanel.update()
        main.postDelayed({ togglesView.flash = TogglesView.NONE; togglesPanel.update() }, 160)
        if (which == TogglesView.WALKING) setWalking(!walkingOn) else setArrow(!arrowOn)
    }

    private fun setWalking(on: Boolean) {
        walkingOn = on
        togglesView.walking = on
        togglesPanel.update()
        prefs.edit().putBoolean("walking_mode", on).apply()
        if (on) walker.start() else { walker.stop(); onWalking(false) }
        status(if (on) "Walking mode on: while you walk, the windows slide to the sides" else "Walking mode off")
        Log.i(TAG, "walking mode " + if (on) "on" else "off")
    }

    /** Walking started or stopped: the middle of the view cleared, or everything back where it was. */
    private fun onWalking(walking: Boolean) {
        togglesView.walkingNow = walking
        togglesPanel.update()
        val clearing = walking && walkingOn && BubbleGaze.ready
        if (clearing == walkYaw.isNotEmpty()) return
        walkYaw.clear()
        if (clearing) {
            val ahead = BubbleGaze.yawDegrees
            fun aside(yaw: Float): Float {
                val d = turned(yaw - ahead)
                return if (abs(d) >= WALK_CLEAR) 0f else (if (d >= 0) WALK_CLEAR else -WALK_CLEAR) - d
            }
            for (seat in listOf(phoneSeat, eyeSeat, displaySeat, perfSeat, appsSeat, hubSeat) + cpuWidgets.map { it.seat }) {
                val push = aside(seat.yaw)
                if (push != 0f) walkYaw[seat] = push
            }
            hubDesk.walkAside { yaw -> aside(yaw) }
            if (walkYaw.isEmpty()) walkYaw[togglesSeat] = 0f  // nothing to push: still counts as cleared
            status("Walking: windows moved to the sides")
        } else {
            hubDesk.walkAside(null)
            status("Stopped: windows back")
        }
        layoutPanels()
    }

    private fun setArrow(on: Boolean) {
        arrowOn = on
        togglesView.arrow = on
        togglesPanel.update()
        prefs.edit().putBoolean("maps_arrow", on).apply()
        if (connected) link.navWatch(on)
        if (!on) showNav(false, "", "", null)
        status(if (on) "Maps arrow on: when Google Maps navigates, its window folds to a small arrow" else "Maps arrow off")
        Log.i(TAG, "maps arrow " + if (on) "on" else "off")
    }

    /** Google Maps' next turn under the cursor, or (when [active] is false) away. Navigation starting minimises Maps' window. */
    private fun showNav(active: Boolean, distance: String, instruction: String, arrow: Bitmap?) {
        if (!active || !arrowOn) {
            if (navShown) { navShown = false; scene.remove(navPanel); Log.i(TAG, "maps arrow: away") }
            return
        }
        navView.arrow = arrow
        navView.distance = distance
        navView.instruction = instruction
        if (!navShown) {
            navShown = true
            navPanel.placement = OnBubble(DISTANCE, across = 0f, up = -NAV_DROP, lift = 0.04f, carried = true)
            scene.add(navPanel)
            for (w in hubDesk.all) if (w.pkg == ShopLink.MAPS_PACKAGE && !w.minimised) hubDesk.minimise(w)
            Log.i(TAG, "maps arrow: showing")
        }
        navPanel.update()
    }

    // ---- the price list ----

    private fun showPrices(id: Int, item: String, place: String, page: Int, rows: List<ShopLink.Row>) {
        if (id != askId) { Log.i(TAG, "a eye: a price list for question $id, which was given up on: dropped"); return }
        closeCard()
        priceView.item = item
        priceView.place = place
        priceView.page = page
        priceView.rows = rows
        priceView.hoverRow = -1
        priceView.loading = false
        priceFor = id
        if (!priceShown) {
            priceShown = true
            pricePanel.placement = Placement.InFrontOfUser(AI_CARD_DISTANCE, offset = Vector3(0f, 0f, 0.0001f * (++cardShows % 2 + 1)))
            scene.add(pricePanel)
        }
        pricePanel.update()
        val local = rows.count { it.kind == ShopLink.LOCAL }
        status("$item: $local nearby, ${rows.size - local} online · look at one and say \"maps\" or \"open\"")
        Log.i(TAG, "a eye: price list $page for '$item': ${rows.size} rows")
    }

    private fun closePrices() {
        if (!priceShown) return
        priceShown = false
        scene.remove(pricePanel)
    }

    private fun priceTap(hit: PointerHit) {
        val button = priceView.buttonAt(hit.pixelX, hit.pixelY)
        if (button != PriceListView.NONE) {
            priceView.flashButton = button; pricePanel.update()
            main.postDelayed({ priceView.flashButton = PriceListView.NONE; if (priceShown) pricePanel.update() }, 160)
            if (button == PriceListView.OK) main.postDelayed({ closePrices() }, 120) else pricesAgain()
            return
        }
        val row = priceView.rowAt(hit.pixelX, hit.pixelY)
        if (row >= 0) openRow(row)
    }

    // A store's route in Google Maps, or a shop's page, in a Hub window.
    private fun openRow(row: Int) {
        val r = priceView.rows.getOrNull(row) ?: return
        if (!connected) { say("Not connected to the phone"); return }
        priceView.flashRow = row; pricePanel.update()
        main.postDelayed({ priceView.flashRow = -1; if (priceShown) pricePanel.update() }, 160)
        if (r.kind == ShopLink.LOCAL) {
            hubDesk.openView(r.target, ShopLink.MAPS_PACKAGE, "Maps: ${r.store}")
            status("Opening the route to ${r.store} in Google Maps…")
        } else {
            hubDesk.openView(r.target, "", r.store)
            status("Opening ${r.store}…")
        }
        hubIcon.open = true; hubIconPanel.update()
        Log.i(TAG, "a eye: opening price row $row: ${r.store}")
    }

    // "Again" on the list: the next five nearby and five online.
    private fun pricesAgain() {
        if (!connected) { say("Not connected to the phone"); return }
        if (asking) { say("Still looking…"); return }
        asking = true
        askingKind = AiLink.KIND_PRICES
        lastAsk = AiLink.KIND_PRICES
        askedAt = SystemClock.uptimeMillis()
        askNote = "Finding five more of each…"
        askDetail = ""
        link.shopMore(++askId)
        priceFor = askId
        priceView.loading = true
        pricePanel.update()
        showAsking()
        aiCaptionRefresh()
    }

    // ---- the bars: the head-turning space ----

    // How each pair stands: apart and working (each bar with its arrow pointing in), or close together and off.
    private fun updateBars() {
        val a = bars[0]; val b = bars[1]
        val gap = turned(b.seat.yaw - a.seat.yaw)          // b this far right of a (negative: left of it)
        val on = abs(gap) >= BAR_OFF_DEGREES && carried !== a.seat && carried !== b.seat
        if (on != barsOn) {
            barsOn = on
            Log.i(TAG, "bars: " + if (on) "on, ${abs(gap).roundToInt()} degrees of turning space" else "off")
        }
        a.view.arrow = if (!on) 0 else if (gap > 0) 1 else -1   // the left one's arrow points right
        b.view.arrow = -a.view.arrow
        // The flat pair: the higher one is the top (its arrow points down), the lower one the bottom.
        val c = bars[2]; val d = bars[3]
        val rise = d.seat.pitch - c.seat.pitch              // d this far above c
        val flatOn = abs(rise) >= BAR_OFF_DEGREES && carried !== c.seat && carried !== d.seat
        if (flatOn != flatBarsOn) {
            flatBarsOn = flatOn
            Log.i(TAG, "top and bottom bars: " + if (flatOn) "on, ${abs(rise).roundToInt()} degrees of looking space" else "off")
        }
        c.view.arrow = if (!flatOn) 0 else if (rise > 0) -1 else 1  // the lower one's arrow points up
        d.view.arrow = -c.view.arrow
        for (x in bars) {
            x.view.carried = carried === x.seat
            if (!(if (x.flat) flatOn else on)) x.view.pulling = false
            x.panel.update()
        }
    }

    /**
     * Every tick: with your gaze between a pair's bars nothing moves. Past one, every group (and every bar) turns
     * by as much as you are past it, so that bar stays at the middle of your sight and the view comes with you;
     * it stays where it was drawn to when you turn back. The side pair does this for turning left and right, the
     * flat pair for looking up and down.
     */
    private fun barsFollow() {
        if (!BubbleGaze.ready || (!barsOn && !flatBarsOn)) return
        var turn = 0f
        if (barsOn) {
            val a = bars[0].seat; val b = bars[1].seat
            val gap = turned(b.yaw - a.yaw)
            val middle = turned(a.yaw + gap / 2)
            val half = abs(gap) / 2
            val off = turned(BubbleGaze.yawDegrees - middle)   // the gaze, this far right of the middle of the space
            turn = if (off > half) off - half else if (off < -half) off + half else 0f
            if (turn != 0f) {
                val puller = if ((turn > 0) == (gap > 0)) bars[1] else bars[0]   // the right bar when turning right
                if (!puller.view.pulling) { puller.view.pulling = true; puller.panel.update() }
            }
        }
        var lift = 0f
        if (flatBarsOn) {
            val c = bars[2].seat; val d = bars[3].seat
            val middle = (c.pitch + d.pitch) / 2
            val half = abs(d.pitch - c.pitch) / 2
            val off = BubbleGaze.pitchDegrees - middle          // the gaze, this far above the middle
            lift = if (off > half) off - half else if (off < -half) off + half else 0f
            if (lift != 0f) {
                // No group may go past where groups can be put: the view stops following there.
                val seats = listOf(phoneSeat, eyeSeat, displaySeat, perfSeat, appsSeat, hubSeat, togglesSeat) + cpuWidgets.map { it.seat } + bars.map { it.seat }
                val room = if (lift > 0) SEAT_MAX_PITCH - seats.maxOf { it.pitch } else -SEAT_MAX_PITCH - seats.minOf { it.pitch }
                lift = if (lift > 0) lift.coerceAtMost(maxOf(room, 0f)) else lift.coerceAtLeast(minOf(room, 0f))
            }
            if (lift != 0f) {
                val puller = if ((lift > 0) == (d.pitch > c.pitch)) bars[3] else bars[2]   // the top bar when looking up
                if (!puller.view.pulling) { puller.view.pulling = true; puller.panel.update() }
            }
        }
        val now = SystemClock.uptimeMillis()
        if (turn == 0f && lift == 0f) {
            if (barsMoved && now - barsPulledAt > 1000) {
                barsMoved = false
                for (x in bars) if (x.view.pulling) { x.view.pulling = false; x.panel.update() }
                Log.i(TAG, "bars: the view was drawn along; the phone now sits ${phoneSeat.yaw.roundToInt()} degrees round, ${phoneSeat.pitch.roundToInt()} up")
            }
            return
        }
        turnView(turn, lift)
        barsPulledAt = now
        barsMoved = true
    }

    // ---- Face Lock 3D ----

    private var faceLockOn = false

    /**
     * Face Lock 3D keeps the phone screen in front of your face. Small head movements aim the cursor around inside
     * it (ordinary 3DoF — the screen holds still); once your gaze passes the screen's edge by [FACE_LOCK_MARGIN]
     * degrees, the whole phone group follows your head so the cursor can't wander off it. The other apps stay where
     * they are in the room. Run every frame from the tick while it is on.
     */
    private fun faceLockFollow() {
        if (!BubbleGaze.ready) return
        fun deg(meters: Float) = Math.toDegrees(Math.atan((meters / DISTANCE).toDouble())).toFloat()
        val centerYaw = phoneSeat.yaw                           // the screen hangs straight below its icon: same yaw
        val centerPitch = phoneSeat.pitch - deg(phoneIconY())   // and this far below it
        val limYaw = deg(screenW / 2) + FACE_LOCK_MARGIN        // half the screen, plus the loose margin
        val limPitch = deg(screenH / 2) + FACE_LOCK_MARGIN
        val dYaw = turned(BubbleGaze.yawDegrees - centerYaw)
        val dPitch = BubbleGaze.pitchDegrees - centerPitch
        if (dYaw > limYaw) phoneSeat.yaw = turned(phoneSeat.yaw + (dYaw - limYaw))
        else if (dYaw < -limYaw) phoneSeat.yaw = turned(phoneSeat.yaw + (dYaw + limYaw))
        if (dPitch > limPitch) phoneSeat.pitch = (phoneSeat.pitch + (dPitch - limPitch)).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
        else if (dPitch < -limPitch) phoneSeat.pitch = (phoneSeat.pitch + (dPitch + limPitch)).coerceIn(-SEAT_MAX_PITCH, SEAT_MAX_PITCH)
    }

    /** "Face lock 3D" turns it on or off. Six temple taps also free it, like 3D lock. */
    private fun setFaceLock(on: Boolean) {
        if (faceLockOn == on) { status(if (on) "Face Lock 3D is already on" else "Face Lock 3D is already off"); return }
        faceLockOn = on
        if (on) {
            BubbleLock.mode = BubbleLock.Mode.FREE   // 3DoF, so moving your head aims the cursor within the screen
            Log.i(TAG, "face lock 3D: on")
            status("Face Lock 3D on — the phone screen stays in front of you; move your head to aim, turn to bring it along")
            main.removeCallbacks(tick); main.post(tick)   // tick at full rate so the follow is smooth
        } else {
            applyWorldLock(say = false)              // back to your saved world-lock setting
            Log.i(TAG, "face lock 3D: off")
            status("Face Lock 3D off")
        }
    }

    /** Three or six degrees of freedom (the top bar's button): whether the bubble stays in the room as the wearer moves about. */
    private fun applySixDof(say: Boolean) {
        val six = displaySettings.sixDof
        if (BubbleLock.sixDof != six) Log.i(TAG, "degrees of freedom: " + if (six) 6 else 3)
        BubbleLock.sixDof = six
        toolbar.showDof(six, steady.positionTracked)
        toolbarPanel.update()
        if (say) status(when {
            !six -> "3DoF: the view turns with your head; moving about doesn't change it"
            steady.positionTracked -> "6DoF: the view stays in the room as you move (walk ${"%.1f".format(BubbleLock.roamMeters)} m off and it comes along)"
            else -> "6DoF asked, but the glasses report no position yet (only which way they point)"
        })
    }

    private fun applyWorldLock(say: Boolean) {
        val mode = when (displaySettings.worldLock) { 1 -> BubbleLock.Mode.FOLLOW; 2 -> BubbleLock.Mode.RIGID; else -> BubbleLock.Mode.FREE }
        if (BubbleLock.mode != mode) Log.i(TAG, "world lock: $mode")
        BubbleLock.mode = mode
        if (say) status(when (mode) {
            BubbleLock.Mode.RIGID -> "3D lock: the view is fixed to the glasses (“3D unlock” frees it)"
            BubbleLock.Mode.FOLLOW -> "Auto lock: the view comes round to you after 2 s still (“3D unlock” frees it)"
            else -> "3D unlocked: the view stays put in the room"
        })
    }

    // ---- pocket mode's trackpad ----

    private fun layoutArrow() {
        // The arrow's point at (arrowU, arrowV) of the screen, a touch in front of the numbers layer.
        val x = (arrowU - 0.5f) * screenW + ARROW_PX / UI_PPM / 2
        val y = (0.5f - arrowV) * screenH - ARROW_PX / UI_PPM / 2
        arrowPanel.placement = at(x, y, 0.012f)
    }

    private fun showArrow(on: Boolean) {
        val want = on && screenOpen && trackpadOn
        if (want == arrowShown) return
        arrowShown = want
        if (want) { layoutArrow(); scene.add(arrowPanel); arrowPanel.update() } else scene.remove(arrowPanel)
    }

    private fun trackpad(what: Int, dx: Float, dy: Float) {
        when (what) {
            ViewLink.TRACKPAD_MOVE -> {
                arrowU = (arrowU + dx * TRACKPAD_GAIN).coerceIn(0f, 1f)
                arrowV = (arrowV + dy * TRACKPAD_GAIN).coerceIn(0f, 1f)
                if (arrowShown) layoutArrow()
            }
            ViewLink.TRACKPAD_TAP -> if (clickMode) {
                // Look and tap: the dark phone is the button, the head cursor says where.
                Log.i(TAG, "look and tap: a dab on the phone")
                downHit = pointer.hit
                tap()
            } else arrowTap()
            ViewLink.TRACKPAD_MODE -> {
                val mode = dx.roundToInt()
                trackpadOn = mode == 1
                clickMode = mode == 2
                showArrow(displayView.pocketOn)
                status(when (mode) {
                    2 -> "Look and tap on: look at something and dab the dark phone to tap it (four taps on the phone switch it off)"
                    1 -> "Trackpad on: slide a finger on the dark phone to move the arrow, dab to tap (double tap the phone to switch it off)"
                    else -> "The dark phone ignores touches (double tap it for the trackpad, four taps for look and tap)"
                })
            }
        }
    }

    private fun arrowTap() {
        if (!connected) return
        Log.i(TAG, "trackpad tap at ${(arrowU * 100).roundToInt()}% across, ${(arrowV * 100).roundToInt()}% down")
        link.tap(arrowU, arrowV)
        arrowView.flash = true
        if (arrowShown) arrowPanel.update()
        main.postDelayed({ arrowView.flash = false; if (arrowShown) arrowPanel.update() }, 160)
    }

    // The hand's bones: the camera's tracker reports its points while the switch is on, and the panel shows them.
    private fun applyBones() {
        val on = displaySettings.bones
        pinch.bones = on
        if (on == bonesShown) return
        bonesShown = on
        if (on) {
            handView.note = if (!handOn) "Hand tracking is off (the ✋ on the top bar)" else ""
            scene.add(handPanel)
            handPanel.update()
        } else scene.remove(handPanel)
        Log.i(TAG, "hand bones " + if (on) "shown" else "hidden")
    }

    // The face or the text size changed: every panel with writing on it draws itself again.
    private fun redrawText() {
        toolbar.fonts()
        preview.fonts()
        toolbarPanel.update(); previewPanel.update(); keyboardPanel.update(); keyboardButtonPanel.update(); connectPanel.update()
        phoneIconPanel.update(); eyeIconPanel.update(); displayIconPanel.update()
        if (aiOn) aiHeaderPanel.update()
        marksPanel?.update()
        if (aiOn) { aiPanel.update(); aiCaptionPanel.update() }
        if (cardShown) aiCardPanel.update()
        if (displayOpen) displayPanel.update()
        if (bonesShown) handPanel.update()
    }

    // ---- A Eye ----

    // Which of A Eye's buttons the cursor is on (within [snap] pixels), or AiButtons.NONE.
    private fun aiButtonAt(hit: PointerHit?, snap: Float): Int = when (hit?.node) {
        null -> AiButtons.NONE
        phoneIconPanel -> AiButtons.PHONE
        eyeIconPanel -> AiButtons.A_EYE
        aiPanel -> aiView.buttonAt(hit.pixelX, hit.pixelY, snap)
        aiCardPanel -> aiCard.buttonAt(hit.pixelX, hit.pixelY, snap)
        else -> AiButtons.NONE
    }

    // One of A Eye's buttons pressed: by a tap, a pinch, or its name said while looking at it.
    private fun aiPress(button: Int) {
        Log.i(TAG, "a eye: button $button")
        val onCard = pointer.hit?.node === aiCardPanel  // Again is on the card and on the panel: flash the one pressed
        when {
            button == AiButtons.A_EYE -> { eyeIcon.flash = true; eyeIconPanel.update(); main.postDelayed({ eyeIcon.flash = false; eyeIconPanel.update() }, 160) }
            button == AiButtons.OK || button == AiButtons.MORE || (button == AiButtons.AGAIN && onCard) ->
                { aiCard.flash = button; aiCardPanel.update(); main.postDelayed({ aiCard.flash = AiButtons.NONE; if (cardShown) aiCardPanel.update() }, 160) }
            button == AiButtons.PHONE -> pressPhoneIcon()
            else -> { aiView.flash = button; aiPanel.update(); main.postDelayed({ aiView.flash = AiButtons.NONE; if (aiOn) aiPanel.update() }, 160) }
        }
        when (button) {
            AiButtons.A_EYE -> setAi(!aiOn)
            AiButtons.LOCK -> aiLock()
            AiButtons.INFO -> aiAsk(AiLink.KIND_INFO)
            AiButtons.PRICES -> aiAsk(AiLink.KIND_PRICES)
            AiButtons.FACTS -> aiAsk(AiLink.KIND_FACTS)
            AiButtons.RANDOM -> setRandom(!randomOn)
            AiButtons.OK -> main.postDelayed({ closeCard() }, 120)  // after its flash has shown
            AiButtons.MORE -> { aiCard.page(); aiCardPanel.update() }
            AiButtons.AGAIN -> main.postDelayed({ aiAgain() }, 120)
            AiButtons.STOP -> aiStop()
        }
    }

    /*
     * The phone heard one of A Eye's words. "Lock", "product info", "prices" and "random info" work wherever you
     * are looking while A Eye is on (so also on their buttons). "A Eye", "OK", "more" and "move" are short,
     * everyday sounds, so they only count while the cursor is on their button (or right beside it); "move" (or
     * "drop") also puts down a group that is being carried.
     */
    private fun aiSaid(word: String) {
        if (hubSaid(word)) return
        val on = aiButtonAt(pointer.hit, AI_SAY_SNAP_PX)
        Log.i(TAG, "a eye: heard \"$word\" with the cursor on button $on")
        when (word) {
            // From anywhere, like "menu": the A Eye button used to be in the header, and the word only worked with
            // the cursor on it; the header has no button now (A Eye is its own icon), so the word alone does it.
            AiWords.A_EYE -> aiPress(AiButtons.A_EYE)
            AiWords.OK -> if (on == AiButtons.OK) aiPress(AiButtons.OK) else if (cardShown) say("Look at the OK button, then say “OK”")
            // "More" and "move" sound alike: either does what the button under the cursor does.
            AiWords.MORE, AiWords.MOVE -> when {
                carried != null -> dropMove()
                hubDesk.carrying -> hubDesk.drop()
                hubDesk.windowOf(pointer.hit?.node) != null -> hubDesk.carry(hubDesk.windowOf(pointer.hit?.node)!!)
                on == AiButtons.MORE -> aiPress(AiButtons.MORE)
                seatOf(pointer.hit?.node) != null -> startMove(seatOf(pointer.hit?.node)!!)
            }
            AiWords.LOCK -> if (aiOn) aiPress(AiButtons.LOCK)
            AiWords.INFO -> if (aiOn) aiPress(AiButtons.INFO)
            AiWords.PRICES -> if (aiOn) aiPress(AiButtons.PRICES)
            AiWords.RANDOM -> if (aiOn) aiPress(AiButtons.RANDOM)
            AiWords.FACTS -> if (aiOn) aiPress(AiButtons.FACTS)
            AiWords.SNIFF -> setSniff(!sniffOn)
            AiWords.STOP -> if (aiOn) aiStop()
            AiWords.AGAIN -> if (aiOn) aiAgain()
            AiWords.PHONE -> if (on == AiButtons.PHONE || pointer.hit?.node === phoneIconPanel) pressPhoneIcon()
            AiWords.MENU -> pressDisplayIcon()  // from anywhere: the menu opens under its icon
            AiWords.TAP -> if (displaySettings.speechTap) { Log.i(TAG, "speech tap"); downHit = pointer.hit; tap() } else status("Speech tap is off (Menu · Controls)")
            AiWords.POCKET -> pocket(!displayView.pocketOn)
            AiWords.LOCK_3D -> setWorldLock(2)
            AiWords.UNLOCK_3D -> setWorldLock(0)
            AiWords.FOLLOW_3D -> setWorldLock(1)
            AiWords.FACE_LOCK_3D -> setFaceLock(!faceLockOn)
            AiWords.CALIBRATE -> calibrate()
        }
    }

    private fun setAi(on: Boolean) {
        val allowed = checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (on && !allowed) {
            status("A Eye needs the camera: allow it when the glasses ask")
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), 1)
            return
        }
        if (on == aiOn) return
        aiOn = on
        cameraRetries = 0
        Log.i(TAG, "a eye: " + if (on) "on" else "off")
        aiHeader.on = on
        eyeIcon.open = on
        eyeIconPanel.update()
        if (on) {
            aiView.picture = null
            aiView.note = "Starting the camera…"
            aiView.label = ""
            liveLabel = ""
            scene.add(aiHeaderPanel)
            scene.add(aiPanel)
            scene.add(aiCaptionPanel)
            aiHeaderPanel.update()
        } else {
            scene.remove(aiHeaderPanel)
            scene.remove(aiPanel)
            scene.remove(aiCaptionPanel)
            closeCard()
            if (randomOn) setRandom(false)
            if (sniffOn) sniffOn = false
            stopSpeaking()
            if (asking) link.aiStop()
            asking = false; pendingAsk = 0; lockAsked = 0L
            showAsking()
            fact = ""; note = ""
            toldJpeg = null; toldFacts.clear()
            if (lastAsk == AiLink.KIND_RANDOM) lastAsk = 0
        }
        aiPanel.update()
        link.aiMode(on)
        updateHand()  // the camera, opened the way A Eye needs it (or back to the hand's way)
        status(if (on) "A Eye on · look at something and say \"lock\", then \"product info\"" else "A Eye off")
        aiCaptionRefresh()
    }

    // The camera's live picture, about three a second: shown on the panel, and sent to the phone to be named.
    private fun aiFrame(picture: Bitmap, jpeg: ByteArray) {
        if (!aiOn) return
        cameraRetries = 0
        aiView.note = ""
        aiView.picture = picture
        aiPanel.update()
        link.aiPreview(jpeg)
        if (randomOn) randomLook(picture, jpeg)
        if (sniffOn) sniffLook(picture, jpeg)
    }

    private fun aiLabel(text: String, sure: Float) {
        liveLabel = text
        liveSure = sure
        if (!aiOn) return
        aiView.sure = sure
        aiView.label = text  // drawn with the next picture
    }

    // "Lock" / "take a picture" / "this one": the camera takes the picture of what the cursor is on.
    private fun aiLock() {
        if (!aiOn) return
        if (!pinch.isRunning || !pinch.eye) { pendingAsk = 0; say("The camera isn't running yet: try again in a moment"); return }
        lockAsked = SystemClock.uptimeMillis()
        say("Taking the picture…")
        pinch.lock()
    }

    // The picture is in: it goes to the phone, which keeps it for the questions that follow.
    private fun aiShot(picture: Bitmap?, pictures: List<ByteArray>) {
        lockAsked = 0L
        if (!aiOn) return
        if (picture == null || pictures.isEmpty()) {
            pendingAsk = 0
            say("Couldn't take the picture: try again")
            return
        }
        Log.i(TAG, "a eye: locked ${pictures.size} picture(s), ${pictures.sumOf { it.size } / 1024} KB, seen as '$liveLabel'")
        link.aiSnapshot(pictures)
        lockedAt = SystemClock.uptimeMillis()
        aiView.lockedPicture = picture
        aiView.lockedName = liveLabel
        aiView.lockedFlashUntil = lockedAt + AI_LOCK_FLASH_MS
        aiPanel.update()
        main.postDelayed({ if (aiOn) aiPanel.update() }, AI_LOCK_FLASH_MS + 50)
        say(if (liveLabel.isEmpty()) "Locked" else "Locked: $liveLabel")
        val kind = pendingAsk
        pendingAsk = 0
        if (kind != 0) aiAsk(kind)
    }

    // "Product info" / "prices": about the locked picture; with none locked yet, what the cursor is on now is locked first.
    private fun aiAsk(kind: Int) {
        if (!aiOn) return
        if (!connected) { say("Not connected to the phone"); return }
        if (asking) { say("Still working on the last question…"); return }
        if (lockedAt == 0L) {
            pendingAsk = kind
            if (lockAsked == 0L) aiLock()
            return
        }
        asking = true
        askingKind = kind
        lastAsk = kind
        askedAt = SystemClock.uptimeMillis()
        askNote = when (kind) { AiLink.KIND_INFO -> "Looking the product up…"; AiLink.KIND_PRICES -> "Looking for prices…"; AiLink.KIND_SNIFF -> "Sniffing out the price…"; else -> "Gathering facts…" }
        askDetail = ""
        link.aiAsk(kind, ++askId)
        showAsking()
        aiCaptionRefresh()
    }

    // The button that asked reads "Stop" while its question is out.
    private fun showAsking() {
        aiView.askingButton = when {
            !asking -> AiButtons.NONE
            askingKind == AiLink.KIND_INFO -> AiButtons.INFO
            askingKind == AiLink.KIND_PRICES -> AiButtons.PRICES
            askingKind == AiLink.KIND_FACTS -> AiButtons.FACTS
            else -> AiButtons.NONE
        }
        if (aiOn) aiPanel.update()
    }

    // "Stop": the question that is out is given up on (the phone breaks off its request), and random information mode goes off.
    private fun aiStop() {
        var did = false
        stopSpeaking()
        if (asking) {
            asking = false
            askId++
            pendingAsk = 0
            link.aiStop()
            showAsking()
            did = true
        }
        if (randomOn) { setRandom(false); did = true }
        say(if (did) "Stopped" else "Nothing to stop")
        Log.i(TAG, "a eye: stop (${if (did) "stopped" else "nothing was running"})")
        aiCaptionRefresh()
    }

    // "Again": the last question, asked afresh about the locked picture (a card showing goes away first). After a
    // random fact, it is the shuffle: another fact about the same view, not one of those already told.
    private fun aiAgain() {
        if (priceShown) { pricesAgain(); return }  // the next five of each, not the same search again
        if (lastAsk == 0) { say("Nothing asked yet: say \"product info\", \"prices\", \"facts\" or \"random info\""); return }
        if (asking) { asking = false; askId++; link.aiStop(); showAsking() }
        closeCard()
        if (lastAsk == AiLink.KIND_RANDOM) randomAgain() else aiAsk(lastAsk)
    }

    private fun randomAgain() {
        val jpeg = toldJpeg
        if (jpeg == null) { say("No fact yet: rest your eyes on something"); return }
        if (!connected) { say("Not connected to the phone"); return }
        Log.i(TAG, "a eye: random info again (${toldFacts.size} fact(s) told about this view)")
        fact = ""
        askRandom(jpeg, "Another one…")
    }

    // Asks the phone for a fact about [jpeg], other than the ones already told about it.
    private fun askRandom(jpeg: ByteArray, note: String) {
        val now = SystemClock.uptimeMillis()
        toldJpeg = jpeg
        toldAt = now
        asking = true
        askingKind = AiLink.KIND_RANDOM
        lastAsk = AiLink.KIND_RANDOM
        askedAt = now
        askNote = note
        askDetail = ""
        link.aiRandom(++askId, listOf(jpeg), toldFacts)
        aiCaptionRefresh()
    }

    // The Phone button: the screen folds up into it, or opens back out.
    private fun pressPhoneIcon() {
        phoneIcon.flash = true
        phoneIconPanel.update()
        main.postDelayed({ phoneIcon.flash = false; phoneIconPanel.update() }, 160)
        setScreenOpen(!screenOpen)
    }

    /*
     * Folded up, the phone's screen, numbers, toolbar and keyboard are out of the scene (not drawn, not hit by
     * the cursor) and the phone is told to stop sending pictures: it goes on mirroring, so opening again takes a
     * moment, not a new start. The Phone button and the Move button stay where the group is.
     */
    private fun setScreenOpen(open: Boolean) {
        if (open == screenOpen) return
        screenOpen = open
        prefs.edit().putBoolean("screen_open", open).apply()
        phoneIcon.open = open
        phoneIconPanel.update()
        applyScreenOpen()
        link.videoPause(!open)
        if (open) link.requestKeyFrame()
        noPictureSince = 0L  // open or folded, the "no picture" count starts again from here
        showArrow(displayView.pocketOn)
        if (!open && noPictureCard) clearNoPictureCard()
        status(if (open) "Phone screen open" else "Phone screen folded up (the phone keeps mirroring)")
        Log.i(TAG, "phone screen " + if (open) "opened" else "folded up")
    }

    private fun applyScreenOpen() {
        screen?.visible = screenOpen
        framePanel?.visible = screenOpen
        marksPanel?.visible = screenOpen
        toolbarPanel.visible = screenOpen
        keyboardButtonPanel.visible = screenOpen
        keyboardPanel.visible = screenOpen
        previewPanel.visible = screenOpen
        connectPanel.visible = screenOpen  // the "connect to your phone" card is the phone's: it folds up with it
    }

    private fun aiResult(kind: Int, id: Int, ok: Boolean, title: String, text: String) {
        if (id != askId) { Log.i(TAG, "a eye: an answer to question $id, which was given up on (now at $askId): dropped"); return }
        asking = false
        showAsking()
        Log.i(TAG, "a eye: ${if (ok) "answer" else "no answer"} (kind $kind): $title, ${text.length} characters")
        if (priceShown) { priceView.loading = false; pricePanel.update() }
        // A price check's answer is the list already on show (the card only says why there is none).
        if (kind == AiLink.KIND_PRICES && ok && priceShown && priceFor == id) return
        if (kind == AiLink.KIND_PRICES && !ok && priceShown) { status("$title: ${text.take(120)}"); return }
        if (!aiOn) return
        if (kind == AiLink.KIND_RANDOM && ok) {
            // A fact rides under the cursor for a while: no card to close. "Again" gets another about the same view.
            fact = text
            factUntil = SystemClock.uptimeMillis() + AI_FACT_MS
            toldFacts += text
            while (toldFacts.size > AiLink.MAX_SAID) toldFacts.removeAt(0)
        } else {
            if (kind == AiLink.KIND_RANDOM) setRandom(false)  // it can't answer: no use asking again and again
            aiCard.canAskAgain = kind != AiLink.KIND_RANDOM
            showCard(title, text)
            if (kind == AiLink.KIND_SNIFF) speak(text)  // sniffing mode reads the price out
        }
        aiCaptionRefresh()
    }

    // The answer card comes up in front of wherever you are looking now, and stays there until OK.
    private fun showCard(title: String, text: String) {
        aiCard.show(title, text)
        // A placement it hasn't had yet: that is what places it afresh, in front of you (see GazePanel).
        aiCardPanel.placement = Placement.InFrontOfUser(AI_CARD_DISTANCE, offset = Vector3(0f, 0f, 0.0001f * (++cardShows % 2 + 1)))
        if (!cardShown) { cardShown = true; scene.add(aiCardPanel) }
        aiCardPanel.update()
    }

    private fun closeCard() {
        if (!cardShown) return
        cardShown = false
        stopSpeaking()
        scene.remove(aiCardPanel)
    }

    private fun setRandom(on: Boolean) {
        if (on && sniffOn) setSniff(false)   // one "rest your eyes" mode at a time
        randomOn = on
        aiView.randomOn = on
        if (aiOn) aiPanel.update()
        lastLook = null
        toldLook = null
        toldAt = 0L
        stillSince = SystemClock.uptimeMillis()
        if (!on) fact = ""
        say(if (on) "Random info on: rest your eyes on something" else "Random info off")
        Log.i(TAG, "a eye: random info " + if (on) "on" else "off")
    }

    // ---- sniffing mode: rest your eyes on an item for its local price ----

    private fun setSniff(on: Boolean) {
        if (on && !aiOn) setAi(true)                 // sniffing needs A Eye (the camera) on
        if (on == sniffOn) { if (on) say("Sniffing mode is already on"); return }
        sniffOn = on
        if (on && randomOn) setRandom(false)         // one "rest your eyes" mode at a time
        sniffLastLook = null; sniffDoneLook = null; sniffDoneAt = 0L
        sniffStillSince = SystemClock.uptimeMillis()
        if (!on) stopSpeaking()
        say(if (on) "Sniffing mode on: rest your eyes on an item for its price" else "Sniffing mode off")
        Log.i(TAG, "a eye: sniffing mode " + if (on) "on" else "off")
        aiCaptionRefresh()
    }

    /*
     * Sniffing mode. Like random info, it watches the camera's picture shrunk to 16 x 12 grey squares: when the
     * view holds still for a few seconds on something new, it looks the item's price up (names it with Claude, then
     * the price engine searches the nearby stores on the phone) and shows a card, read aloud.
     */
    private fun sniffLook(picture: Bitmap, jpeg: ByteArray) {
        val now = SystemClock.uptimeMillis()
        val look = small(picture)
        val moved = sniffLastLook?.let { apart(it, look) } ?: 255f
        sniffLastLook = look
        if (moved > AI_STILL) sniffStillSince = now
        if (asking || cardShown || !connected || lockAsked != 0L) return
        if (now - sniffStillSince < SNIFF_DWELL_MS) return
        val changed = sniffDoneLook?.let { apart(it, look) } ?: 255f
        if (changed < AI_NEW_VIEW) return            // still the item we just priced
        if (now - sniffDoneAt < SNIFF_GAP_MS) return
        sniffDoneLook = look
        sniffDoneAt = now
        Log.i(TAG, "a eye: sniff this view (still ${now - sniffStillSince} ms, ${"%.0f".format(changed)} different from the last)")
        sniffNow()
    }

    private fun sniffNow() {
        if (!aiOn || !sniffOn || !connected || asking || lockAsked != 0L) return
        lockedAt = 0L            // take a fresh picture of whatever the wearer is resting on
        say("Sniffing out the price…")
        aiAsk(AiLink.KIND_SNIFF)
    }

    private fun speak(text: String) {
        val t = tts ?: return
        if (!ttsReady) return
        val clean = text.substringBefore("\nSources:").replace('\n', ' ').trim().take(500)
        if (clean.isNotEmpty()) runCatching { t.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "sniff") }
    }

    private fun stopSpeaking() { runCatching { tts?.stop() } }

    /*
     * Random information mode. The camera's picture, shrunk to 16 x 12 grey squares, tells two things cheaply:
     * whether the view is holding still (it barely differs from the last picture) and whether it is a different
     * view from the one the last fact was about. Still for a couple of seconds on something new: ask the phone for
     * a fact about it. Not more than one question every 15 seconds, and none while another is out or a card is up.
     */
    private fun randomLook(picture: Bitmap, jpeg: ByteArray) {
        val now = SystemClock.uptimeMillis()
        val look = small(picture)
        val moved = lastLook?.let { apart(it, look) } ?: 255f
        lastLook = look
        if (moved > AI_STILL) stillSince = now
        // For setting AI_STILL and AI_NEW_VIEW from the log: how much the view changes from one picture to the next.
        if (++lookCount % 10 == 0) Log.i(TAG, "a eye: random info: view changing by ${"%.1f".format(moved)} (still below $AI_STILL), still for ${now - stillSince} ms")
        if (asking || cardShown || !connected || now - stillSince < AI_DWELL_MS || now - toldAt < AI_RANDOM_GAP_MS) return
        val changed = toldLook?.let { apart(it, look) } ?: 255f
        if (changed < AI_NEW_VIEW) return
        Log.i(TAG, "a eye: random info about this view (still ${now - stillSince} ms, ${"%.0f".format(changed)} different from the last one)")
        toldLook = look
        toldFacts.clear()  // a new view: nothing told about it yet
        askRandom(jpeg, "Thinking about this…")
    }

    // The picture as 16 x 12 grey levels (0..255), each the average of a sprinkling of the pixels in its square.
    private fun small(picture: Bitmap): IntArray {
        val w = picture.width
        val h = picture.height
        if (lookPixels.size != w * h) lookPixels = IntArray(w * h)
        picture.getPixels(lookPixels, 0, w, 0, 0, w, h)
        val out = IntArray(16 * 12)
        val count = IntArray(16 * 12)
        var y = 0
        while (y < h) {
            val row = (y * 12 / h) * 16
            var x = 0
            while (x < w) {
                val p = lookPixels[y * w + x]
                val cell = row + x * 16 / w
                out[cell] += ((p shr 16 and 0xff) * 3 + (p shr 8 and 0xff) * 6 + (p and 0xff)) / 10
                count[cell]++
                x += 4
            }
            y += 4
        }
        for (i in out.indices) if (count[i] > 0) out[i] /= count[i]
        return out
    }

    // How different two small pictures are: the average difference of their squares (0..255).
    private fun apart(a: IntArray, b: IntArray): Float {
        var sum = 0
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum / a.size.toFloat()
    }

    /** A passing line under the cursor (and on the top bar, where it stays readable after the caption has moved on). */
    private fun say(text: String) {
        note = text
        noteUntil = SystemClock.uptimeMillis() + AI_NOTE_MS
        status(text)
        if (aiOn) aiCaptionRefresh()
    }

    /*
     * The caption under the cursor. Its first line is, in this order: how the question that is out is getting on;
     * a passing note ("Locked"); or the name of what the cursor is on, shown only while you look past the
     * panels at the room (on the phone's picture or a card it would only be in the way). A random fact, while
     * fresh, goes under it (or, while a question is out, what the phone says it is doing). Also where waits that
     * have gone on too long are given up.
     */
    private fun aiCaptionRefresh() {
        val now = SystemClock.uptimeMillis()
        if (asking && now - askedAt > AI_ASK_TIMEOUT_MS) { asking = false; askId++; showAsking(); say("No answer from the phone: say \"again\"") }
        if (lockAsked != 0L && now - lockAsked > AI_LOCK_TIMEOUT_MS) { lockAsked = 0L; pendingAsk = 0; say("The camera didn't give a picture: try again") }
        val head: String
        val colour: Int
        when {
            !aiOn -> { head = ""; colour = AiButtons.WHITE }
            asking -> { head = "$askNote ${(now - askedAt) / 1000} s"; colour = AiButtons.YELLOW }
            now < noteUntil -> { head = note; colour = AiButtons.GREEN }
            liveLabel.isNotEmpty() && pointer.hit == null -> { head = "$liveLabel  ${(liveSure * 100).toInt()}%"; colour = AiButtons.WHITE }
            else -> { head = ""; colour = AiButtons.WHITE }
        }
        val body = if (!aiOn) "" else if (asking) askDetail else if (now < factUntil) fact else ""
        if (aiCaption.show(head, colour, body)) aiCaptionPanel.update()
    }

    // ---- keyboard ----

    private fun setKeyboard(open: Boolean, byField: Boolean = false) {
        keyboardOpen = open
        openedByField = open && byField
        if (open) keyboard.reset() else keyboard.setHover(null)
        keyboardPanel.opacity = if (open) 1f else HIDDEN
        keyboardPanel.update()
        previewPanel.opacity = if (open) 1f else HIDDEN
        previewPanel.update()
        keyboardButton.open = open
        keyboardButtonPanel.update()
    }

    private fun typed(text: String) {
        if (enteringPin) { text.filter { it.isDigit() }.forEach { pinKey(it.toString()) }; return }
        if (hubDesk.focus != null) { hubDesk.text(text); return }  // into the Hub window last tapped
        link.text(text)
    }

    private fun backspace() {
        if (enteringPin) { pinKey(ConnectView.BACK); return }
        if (hubDesk.focus != null) { hubDesk.key(HubLink.KEY_BACKSPACE); return }
        link.key(Link.KEY_BACKSPACE)
    }

    private fun enter() {
        if (enteringPin) { pinKey(ConnectView.OK); return }
        if (hubDesk.focus != null) { hubDesk.key(HubLink.KEY_ENTER); return }
        link.key(Link.KEY_ENTER)
    }

    // The phone's focused text box: open the keyboard on focus, show what it holds.
    private fun phoneField(editable: Boolean, caret: Int, text: String) {
        if (enteringPin) return
        if (editable) {
            preview.show(text, caret, "Typing into your phone")
            previewPanel.update()
            if (!keyboardOpen) setKeyboard(true, byField = true)
        } else if (keyboardOpen && openedByField) {
            setKeyboard(false)
        }
    }

    // The PIN is typed on the card's own number pad, in the middle of your view (the floating keyboard works too).
    private fun askForPin() {
        Log.i(TAG, "PIN needed")
        showConnect(true)
        if (enteringPin) return
        enteringPin = true
        pinDraft.setLength(0)
        connectView.pinMode = true
        if (!connectView.problem) connectView.message = "Type the 6-digit PIN shown in Phone App on your phone"
        showPin()
    }

    private fun pinKey(key: String) {
        if (!enteringPin) return
        when (key) {
            ConnectView.BACK -> if (pinDraft.isNotEmpty()) pinDraft.setLength(pinDraft.length - 1)
            ConnectView.OK -> if (pinDraft.length == 6) { submitPin(); return }
            else -> if (pinDraft.length < 6) pinDraft.append(key)
        }
        showPin()
        if (pinDraft.length == 6) main.postDelayed({ if (enteringPin && pinDraft.length == 6) submitPin() }, 500)
    }

    private fun submitPin() {
        enteringPin = false
        Log.i(TAG, "PIN entered, connecting")
        link.setPin(pinDraft.toString())
        pinDraft.setLength(0)
        connectView.pinMode = false
        connectView.problem = false
        connectView.message = "Checking the PIN with your phone…"
        connectPanel.update()
        if (keyboardOpen) setKeyboard(false)
    }

    private fun showPin() {
        connectView.digits = pinDraft.toString()
        connectPanel.update()
        if (keyboardOpen) {
            preview.show(pinDraft.toString(), hint = "Phone PIN (from Phone App)")
            previewPanel.update()
        }
    }

    // A notice from the phone (e.g. its input switch is off) on the big card for a few seconds.
    private val hideNotice = Runnable {
        connectView.hint = ConnectView.DEFAULT_HINT
        if (connected && !enteringPin) { connectView.title = "Connect to your phone"; connectView.problem = false; showConnect(false) }
    }
    private fun showNotice(title: String, text: String) {
        Log.i(TAG, "notice: $title: $text")
        if (enteringPin) return
        connectView.title = title
        connectView.message = text
        connectView.hint = "This message closes by itself."
        connectView.problem = true
        showConnect(true)
        main.removeCallbacks(hideNotice)
        main.postDelayed(hideNotice, NOTICE_MS)
    }

    // The card is taken out of the scene while the phone's picture shows, so it never catches the cursor.
    private fun showConnect(show: Boolean) {
        if (show == connectShown) { if (show) connectPanel.update(); return }
        connectShown = show
        if (show) scene.add(connectPanel) else scene.remove(connectPanel)
        connectPanel.update()
    }

    private companion object {
        const val TAG = "XrPhone"
        const val DISTANCE = 1.5f
        const val MAX_SCREEN_WIDTH = 1.3f   // the phone's screen fits in 1.3 x 1.1 m at 1.5 m: text about as big as
        const val MAX_SCREEN_HEIGHT = 1.1f  // the cube sample's title; look around it like a TV up close
        const val TOOLBAR_WIDTH = 0.8f
        const val KEYBOARD_WIDTH = 0.8f
        const val KEYBOARD_DROP = 0.13f     // room for the typing strip between the screen and the keyboard
        const val PREVIEW_WIDTH = 0.64f
        const val BUTTON_WIDTH = 0.07f
        const val BUTTON_HEIGHT = 0.048f
        const val GAP = 0.012f
        const val UI_PPM = 800f
        const val HIDDEN = 0.001f
        const val NOTICE_MS = 8000L
        const val LONG_PRESS_MS = 1000L
        const val CONNECT_WIDTH_PX = 480
        const val CONNECT_HEIGHT_PX = 612
        const val MARKS_WIDTH_PX = 600
        const val NEAR_PX = 28f
        const val KEY_SNAP_PX = 10f
        const val TOUCHPAD_LENGTH = 1280f
        const val SCROLL_GAIN = 0.9f        // a full slide along the temple moves the finger 90% of the phone's height
        const val SCROLL_START_PX = 90f
        const val TAP_PX = 90f
        const val TAP_MS = 350L
        const val SEAT_MAX_PITCH = 50f         // a group can be put this many degrees above or below the horizon (its panels reach further)
        const val FACE_LOCK_MARGIN = 4f        // Face Lock 3D: how far past the screen's edge the cursor may go before the screen follows your head
        // A Eye. Panels are drawn at UI_PPM pixels a metre like the rest: 440 px is 55 cm.
        const val AI_WIDTH_PX = 440
        const val HAND_WIDTH_PX = 360          // the hand bones' window, in pixels
        const val HAND_LOOKS_M = 0.4f          // ...as wide as this would be at HAND_LOOKS_FROM metres
        const val HAND_LOOKS_FROM = 1.2f
        const val HAND_Y = 0f                  // head-locked, in the middle of the view: the cursor sits halfway down it, and all of it is in the lenses
        const val HAND_DISTANCE = 3f           // where it really sits: behind everything else, so the cursor passes it by
        const val ICON_PX = 96                 // the app icons
        const val STORAGE_REQUEST = 2
        const val DELETE_REQUEST = 3
        const val APP_WIN_W = 720              // an app's floating window: a phone-shaped screen...
        const val APP_WIN_H = 1280
        const val APP_WIN_DPI = 240            // ...with everything a little bigger than on a phone, for the glasses
        const val APP_WIN_WIDTH = 0.56f        // metres wide in the bubble
        const val FRAME_BORDER = 0.012f        // the violet border round the phone's screen, metres
        const val QUAD_TAP_MS = 450L           // taps this close together count toward the four that calibrate
        const val ESCAPE_TAP_MS = 600L         // taps this close together count toward the six that free the 3D lock
        const val DOUBLE_TAP_MS = 330L         // two taps on an icon this close together: pick it up
        const val ARROW_PX = 36                // pocket mode's arrow
        const val TRACKPAD_GAIN = 1.6f         // a finger across the whole dark phone moves the arrow this many screens
        const val APP_PITCH = 8f               // the row of icons, until moved: this far above eye level
        const val APP_SPREAD = 24f             // ...and the Display and A Eye icons this far left and right of the phone's
        const val BAR_OFF_DEGREES = 11f        // a pair of bars closer together than this (two steps of the grid) is off
        const val GRID_DEGREES = 6f            // the unseen grid things are dropped onto: a spot every this many degrees, across and up
        const val TOGGLES_PITCH = 17f          // the toggles, until moved: this far above the row of icons
        const val SHELF_DROP = 34f             // the tab shelf: this far below the row of icons...
        const val SHELF_ABOVE_BAR = 5f         // ...or just above the bottom bar when the top and bottom bars are on
        const val IN_FRONT_DEGREES = 12f       // "hub two" minimises a window this close to where you look
        const val WALK_CLEAR = 32f             // walking mode: groups nearer the middle than this slide out to here
        const val NAV_DROP = 0.2f              // the Maps arrow: this far (metres) under the cursor
        const val BAR_PITCH = 9f               // the bars, until moved: this far above the row of icons
        const val HUB_YAW = 64f                // the Hub, until moved: this far right of the phone, past A Eye and the widgets
        const val WIDGET_YAW = 44f             // the CPU widgets, until moved: a column this far right of the phone, past A Eye
        const val WIDGET_STACK = 12.5f         // ...the speed widget this many degrees under the usage one
        const val AI_HEADER_PX = 96
        const val AI_PANEL_PX = 640  // picture, name, four rows of buttons
        const val AI_CARD_W_PX = 600
        const val AI_CARD_H_PX = 680
        const val AI_CARD_DISTANCE = 1.35f     // a little nearer than the screen, so it is in front of whatever is there
        const val AI_CARD_SCROLL_GAIN = 0.6f   // a full slide along the temple scrolls the card about a screenful
        const val AI_CAPTION_W_PX = 400
        const val AI_CAPTION_H_PX = 200  // room for a seven-line fact
        const val AI_CAPTION_DISTANCE = 1.4f
        const val AI_CAPTION_Y = -0.146f       // the caption's middle: its top edge sits just under the cursor
        const val AI_SAY_SNAP_PX = 26f         // "on the button" for a spoken word: a little around it counts
        const val AI_LOCK_FLASH_MS = 1500L
        const val AI_NOTE_MS = 3500L
        const val AI_FACT_MS = 20_000L
        const val AI_ASK_TIMEOUT_MS = 200_000L
        const val AI_LOCK_TIMEOUT_MS = 7000L
        const val AI_STILL = 9f                // random info: two pictures less different than this are "holding still"
        const val AI_NEW_VIEW = 20f            // ...and one more different than this from the last told is "something new"
        const val AI_DWELL_MS = 2200L
        const val AI_RANDOM_GAP_MS = 15_000L
        const val SNIFF_DWELL_MS = 3000L        // sniffing mode: rest your eyes this long on an item to price it
        const val SNIFF_GAP_MS = 6000L          // and wait at least this long before pricing again
    }
}
