# Rayneo Hub: Phone App + Glasses App

A quick guide for RayNeo X3 Pro glasses paired with an Android phone: what everything does, and how to use it.

📄 The same guide as a printable PDF: [docs/Phone-and-Glasses-App-Guide.pdf](docs/Phone-and-Glasses-App-Guide.pdf)

The **Phone App** runs on your phone and does the work: it shows your phone's screen in the glasses, runs the apps, listens to your voice and looks things up. The **Glasses App** runs on the glasses: it shows everything floating around you and sends your taps, pinches and words back to the phone. Both must be on the same Wi-Fi (or the phone's hotspot).

## What you need

- A RayNeo X3 Pro with **Glasses App** installed (module `glasses-app`) and an Android phone with **Phone App** (module `phone-app`). Build both from this project in Android Studio.
- **Shizuku** on the phone, for Hub windows (why: see below).
- Your own **Claude API key** for A Eye and price checks. It is kept only in Phone App's private storage on your phone, never in this project.

## Which phones work

You don't need a top-end phone for most of it.

- **Mirroring, voice commands and A Eye** should run on a decent mid-range phone from the last few years.
- **Claude lookups and price checks** happen online, so they barely use the phone at all.
- **The Hub is the heavy part.** Each Hub window is another live video stream the phone has to encode, so the mirrored screen plus three Hub windows is four at once. A mid-range phone may manage one or two windows before it lags or heats up; for all three, use a stronger phone.
- **Android 11 or newer**, so Shizuku can start without a computer (wireless debugging).
- **Good Wi-Fi or the phone's hotspot**, ideally 5 GHz.

> **Tested so far only on a Samsung Galaxy S25 (SM-S938W, Android 17)** with RayNeo X3 Pro glasses. Everything above about other phones is a best guess until someone tries one. If you test on another phone, please share how it went.

## 1. Getting started

1.  **On the phone:** open Phone App and tap **Start mirroring**. Note the 6-digit PIN it shows.
2.  **On the glasses:** open Glasses App. It finds the phone by itself. The first time, type the PIN on the big number pad that appears (look at a number and tap).
3.  **Allow the extras in Phone App** (each has a button there):
    - **Phone App input** (Accessibility): needed for taps, scrolling and typing on the phone from the glasses.
    - **Location:** so the price list can show how far away stores are.
    - **Allow the Maps arrow** (Notification access): lets the glasses show Google Maps' next turn. It reads only Google Maps' directions.
    - **Claude API key** and **your town** (A Eye section): needed for A Eye lookups and price checks.
    - **Shizuku:** needed only for Hub windows (see the box below).

> **Why the Hub needs Shizuku.** Hub windows open phone apps in windows of their own around you. To do that, the phone has to make an extra hidden screen for each app, start the app on it, and pass your taps to it. Android only lets that happen with the same rights a computer gets over a USB debugging cable. **Shizuku** is a free app that lends Phone App those rights, so no computer is needed.
>
> **Set up once:** install Shizuku, turn on *Wireless debugging* in Developer options, pair and **Start** Shizuku, then in Phone App tap **Allow Phone App in Shizuku**.
>
> **After every phone restart,** open Shizuku and tap **Start** again. Without Shizuku everything else still works; only Hub windows don't.

## 2. Looking, tapping and moving around

| Do this                                           | What happens                                                                                                                                       |
|---------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------|
| **Turn your head**                                | Moves the cursor: a white dot with a coloured ring. The ring turns cyan and grows over something you can tap, and green when your hand is in view. |
| **Tap the temple** (once)                         | Taps whatever the cursor is on.                                                                                                                    |
| **Pinch** (fingertips slightly apart, then touch) | Same as a tap. Hold your hand where the glasses' camera can see it.                                                                                |
| **Slide along the temple**                        | Scrolls what the cursor is on: the phone screen or a Hub window.                                                                                   |
| **Two taps on an icon**                           | Picks that app up: it follows your gaze. Tap again to put it down. It snaps onto an invisible grid so things line up neatly.                       |
| **Four quick temple taps**                        | Calibrate: every app back in one tidy row in front of you.                                                                                         |
| **Six quick temple taps**                         | Emergency reset: frees the view from 3D lock and brings everything back in front of you.                                                           |

The phone screen has its own toolbar (Back, Home and more) and a keyboard that opens when you tap a text box. The Back, Home and Recents buttons on the mirrored phone screen work too.

## 3. Voice commands

The glasses' microphone listens all the time; the phone does the listening. Say commands clearly, on their own. The voice line at the top of your view shows what was heard. "Look at it" means the cursor must be on that thing when you speak; "Anywhere" means it works wherever you look.

### Controlling the phone screen ("Rubber duck")

| Say                            | Where           | What it does                                                                            |
|--------------------------------|-----------------|-----------------------------------------------------------------------------------------|
| rubber duck                    | Anywhere        | Puts a number on everything you can tap on the phone screen. Say it again to hide them. |
| "seven", "twenty one"…         | Numbers showing | Taps the item with that number. "Rubber duck seven" does both in one go.                |
| go back · go home              | Numbers showing | The phone's Back or Home button.                                                        |
| scroll down · scroll up        | Numbers showing | Scrolls the phone screen.                                                               |
| swipe left / right / up / down | Numbers showing | Swipes. "Next page" = swipe left, "previous page" = swipe right.                        |
| long press                     | Numbers showing | Presses and holds where the cursor is.                                                  |
| cancel                         | Numbers showing | Hides the numbers. They also hide by themselves after a short quiet spell.              |

### The view

| Say                           | Where      | What it does                                                                                                 |
|-------------------------------|------------|--------------------------------------------------------------------------------------------------------------|
| phone                         | Look at it | Folds the phone screen away, or opens it again (look at the Phone icon).                                     |
| menu                          | Anywhere   | Opens the Menu (display, picture and comfort settings).                                                      |
| move                          | Look at it | Picks up the app or Hub window you are looking at; say it again (or tap) to put it down. ("Drop" works too.) |
| calibrate                     | Anywhere   | Everything back in a row in front of you. ("Recenter" works too.)                                            |
| three d lock · three d unlock | Anywhere   | Lock: the whole view rides with your head. Unlock: it stays put in the room.                                 |
| auto lock three d             | Anywhere   | The view comes round to you after you hold still for 2 seconds. ("Follow me" works too.)                     |
| face lock three d             | Anywhere   | The phone screen stays in front of your face; small head moves aim the cursor inside it.                     |
| pocket                        | Anywhere   | Pocket mode: blacks out the phone's own screen to save battery while you use the glasses.                    |
| tap                           | Look at it | Taps where the cursor is (switch "Speech tap" on in the Menu first).                                         |

### A Eye (what you are looking at)

| Say          | Where      | What it does                                                                              |
|--------------|------------|-------------------------------------------------------------------------------------------|
| a eye        | Anywhere   | Turns A Eye on or off. While on, it names what the cursor is on.                          |
| lock         | A Eye on   | Takes a picture of what you are looking at. ("Take a picture" or "this one" work too.)    |
| price check  | A Eye on   | Shows the price list for the locked item (see section 5). ("Prices" works too.)           |
| product info | A Eye on   | Brand, where it's made, and what buyers say.                                              |
| facts        | A Eye on   | Interesting facts about the locked item.                                                  |
| random info  | A Eye on   | Rest your eyes on something and a short fact appears by the cursor. Say it again to stop. |
| sniff        | Anywhere   | Sniffing mode: stare at an item for 3 seconds and its local price is read out.            |
| again · stop | A Eye on   | Again: ask once more (on the price list, the next five). Stop: cancel a lookup.           |
| ok · more    | Look at it | OK closes an answer card. More shows its next page.                                       |

### Hub, price list and toggles

| Say                           | Where      | What it does                                                                                                                                |
|-------------------------------|------------|---------------------------------------------------------------------------------------------------------------------------------------------|
| hub one · hub two · hub three | Anywhere   | Swings the view round until that Hub window is in front of you (restores it if minimised). Said again while it's in front, it minimises it. |
| minimize                      | Look at it | Shrinks the Hub window you are looking at down to a tab on the shelf.                                                                       |
| maps                          | Look at it | On a nearby store in the price list: opens Google Maps with the route to it. Elsewhere: opens Google Maps in a Hub window.                  |
| open                          | Look at it | On an online shop in the price list: opens its page in a Hub window.                                                                        |
| walking mode · maps arrow     | Anywhere   | Switches that toggle on or off (see section 6).                                                                                             |

## 4. The Hub: phone apps in windows around you

Tap the **Hub** icon to open the list of your phone's apps; tap it again to close the list. Pick an app and it opens in its own window. You can have up to three, named **Hub 1, Hub 2, Hub 3**; a fourth replaces the oldest. The apps run on the phone, so the glasses stay light. (Needs Shizuku: see section 1.)

- **Top strip** (shows "Hub 2 · Maps"): tap it, or look at it and say "move", to lift the window off the row. It follows your gaze; tap to put it down on the grid.
- **Buttons:** ◀ Back, ▲ ▼ scroll, **—** minimise, **Wide / Tall** (switch the window's shape), **✕** close.
- **Typing:** the keyboard types into the window you last tapped. Tap the phone screen to type there again.
- **Tab shelf:** minimised windows wait as named tabs low in your view (just above the bottom bar if you use one). Tap a tab, or say its name, to bring it back.
- **Choose which apps appear:** in Phone App, tap **Choose the Hub's apps**. With none ticked, all apps are listed.
- If an app is already open on the phone, it closes and restarts inside its window.

## 5. Price check

1.  Turn A Eye on, look at the item and say **lock**.
2.  Say **price check**. After up to a minute you get one list: up to **5 nearby stores** and **5 online shops**, cheapest first, each marked **NEARBY** or **ONLINE**. Nearby stores show how far away they are.
3.  Look at a row and tap it, or say **maps** (nearby: Google Maps opens with the route, then press Start) or **open** (online: the shop's page opens).
4.  Press **Again** or say **again** for five more of each, never repeating the ones you've seen. **OK** closes the list.

Prices come from a live web search by Claude, so they can be out of date or missing ("no price"). Check before you drive somewhere special.

## 6. Toggles, bars and the grid

The **toggles** strip floats above the phone screen. Tap a switch, or say its name. Two taps on the strip pick it up so you can move it.

- **Walking mode:** when the glasses notice you walking, windows near the middle slide out to the sides so you can see where you're going. They come back when you stop.
- **Maps arrow:** while Google Maps is navigating, a small card under the cursor shows the next turn, its distance and what to do, and the Maps window minimises. (Needs "Allow the Maps arrow" in Phone App.)

**Bars** fence in where you can look. There are two pairs: upright bars for left and right, and flat bars for up and down. Two taps pick a bar up. Put a pair **close together** and it is **off**. Spread them apart and arrows point inwards: you can turn freely between them, and if you turn or look past one, the whole view is pulled along with you, so it is never left behind as you walk about.

**Grid:** anything you put down snaps to an invisible grid, so apps line up in neat rows and columns.

> **If something doesn't respond:** check the voice line at the top (did it hear you?), make sure the cursor is on the thing for "look at it" words, and say "calibrate" or do four temple taps to bring everything back in front of you. If Hub windows stop opening after a restart, start Shizuku again.

---

## The SDK underneath

These apps are built on the RayNeo X3 Spatial SDK. Its original documentation follows.

### RayNeo X3 Spatial SDK

Build spatial Android apps for **RayNeo X3 Pro** AR glasses in plain Kotlin: head 6DoF tracking and
world-locked content, **no Unity**.

Unofficial · Apache-2.0 · v0.3.1, experimental

> Not affiliated with, endorsed by or supported by RayNeo or TCL. This repository contains no RayNeo
> software; you download the RayNeo SDK yourself ([how](#2-get-the-rayneo-libraries)).

![World-locked cubes from the sample app, left eye, recorded on a RayNeo X3 Pro](docs/media/cubes-demo.gif)

*The cube sample on the glasses (left eye): the wearer steps sideways and forward, the cubes stay in place.
Recorded with `adb shell screenrecord`; the glasses are see-through, so the room is not in the picture.*

### What you get

The X3 Pro runs an OpenXR runtime with 6DoF tracking (SLAM) that RayNeo documents only for Unity. This
SDK talks to that runtime directly and gives you three levels to choose from:

| You want | Module | Main classes |
| --- | --- | --- |
| Cards, images and text in the room | `xrspatial-scene` | `SpatialScene`, `SpatialHost`, `SpatialPanel` |
| Your own OpenGL ES rendering | `xrspatial` | `XrSpatialSession`, `XrRenderer` |
| Raw head poses (robotics, vision, logging) | `xrspatial-core` | `PoseSample`, `WarmupGate` |

A card from an ordinary XML layout, fixed in the room 1.5 m in front of the wearer:

```kotlin
class MaintenanceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scene = SpatialScene()
        val card = layoutInflater.inflate(R.layout.maintenance_card, null)
        scene.add(SpatialPanel(card, widthMeters = 0.32f, placement = Placement.InFrontOfUser(1.5f)))
        SpatialHost.attach(this, scene)
    }
}
```

No OpenGL, C++ or lifecycle code: `SpatialHost` runs the tracking session with the Activity.

#### Pointer: see what you aim at, click with the touchpad

![A dot, then a ray, clicking the card's buttons; left eye, recorded on a RayNeo X3 Pro](docs/media/pointer-demo.gif)

*The pointer sample on the glasses (left eye): the dot sits on the button the wearer looks at, a tap on the
temple touchpad clicks it ("Inspected ✓" / "Not inspected"); a swipe switches to the ray.*

The scene draws a **dot** or a **ray** from the centre of the view and tells you what it points at. What a tap
means stays in your app: the temple touchpad arrives as ordinary Android touch events.

```kotlin
class PointerActivity : Activity() {
    private val scene = SpatialScene()
    private val pointer = SpatialPointer(PointerStyle.Dot())          // or PointerStyle.Ray()
    private lateinit var card: SpatialPanel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = layoutInflater.inflate(R.layout.pointer_card, null)
        view.findViewById<View>(R.id.inspect).setOnClickListener { /* an ordinary click listener */ }
        card = scene.add(SpatialPanel(view, widthMeters = 0.34f, placement = Placement.InFrontOfUser(1.5f)))
        scene.pointer = pointer
        SpatialHost.attach(this, scene)
    }

    // A short touch on the temple touchpad clicks the view under the pointer.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 300)
            pointer.hit?.let { card.performClickAt(it) }
        return true
    }
}
```

Everything can be changed at any time, from any thread:

```kotlin
pointer.enabled = false                                // hide it (and stop hit reports); true shows it again
pointer.style = PointerStyle.Ray()                     // dot <-> ray
pointer.source = PointerSource.Custom { myPose() }     // a pose from your own tracking instead of the gaze
pointer.listener = PointerListener { hit -> /* main thread: target changed, or null */ }
val hit = pointer.hit                                  // target, point, pixel on the panel; null if tracking is lost
scene.pointer = null                                   // remove it
```

Details: [docs/scene.md#pointer](docs/scene.md#pointer). The full sample with taps, swipes and two-finger tap is
[`sample-pointer`](sample-pointer).

### Samples

| Module | Launcher name | Shows |
| --- | --- | --- |
| [`sample-scene`](sample-scene) | XR Spatial Card | A card from an XML layout, world-locked |
| [`sample-pointer`](sample-pointer) | XR Spatial Pointer | Dot / ray pointer, clicks from the touchpad, pointer on/off |
| [`sample`](sample) | XR Spatial Cubes | Own OpenGL ES renderer with world-locked cubes |
| [`sample-input`](sample-input) | XR Spatial Input Probe | Logs every input event during an XR session (diagnostics) |

### Getting started

#### 1. Requirements

- RayNeo X3 Pro (tested with OpenXR runtime 1.1.7.9)
- JDK 17, Android SDK 35, NDK 27.0.12077973, CMake 3.22.1
- Apps: `minSdk 30`, `arm64-v8a`

#### 2. Get the RayNeo libraries

1. Download **RayNeo OpenXR ARDK 1.1.2** from
   [RayNeo's developer site](https://rayneo-en.gitbook.io/rayneo-devdoc/x-series/unity-sdk/ardk-download).
   It is a Unity package, but only two Android libraries are taken from it; Unity is not needed.
2. Copy `RayNeoSDK-client.aar` and `RayNeoOpenXRLoader.aar` from `OXR/Runtime/Plugins/Android/` into
   `vendor/rayneo-sdk-1.1.2/`.

The build checks their checksums ([vendor/README.md](vendor/README.md)). Never commit them: RayNeo's
licence does not allow redistribution.

#### 3. Run the card sample

```bash
./gradlew :sample-scene:assembleDebug
```

```bash
adb install -r sample-scene/build/outputs/apk/debug/sample-scene-debug.apk
```

Open **XR Spatial Card** on the glasses. After about a second the card appears in front of you; walk
around and it stays in place. The other samples build the same way (`:sample-pointer`, `:sample`).

#### 4. Use it in your app

Include the modules from this repository and add the RayNeo libraries to your app:
[docs/integration.md](docs/integration.md).

### Status

Tested on one X3 Pro (runtime 1.1.7.9, RayNeo SDK 1.1.2):

- **Works:** tracking at 60 Hz; world-locked cubes and cards stay in place while walking and turning;
  stable start (nothing is drawn during the runtime's ~1 s of start-up garbage); pause and resume when
  another app takes focus; cards are centred, readable and correctly coloured; a dot or ray pointer shows
  what the wearer aims at, and taps on the temple touchpad click the button under it.
- **Not measured yet:** metric scale, accuracy and drift, latency; other firmware versions.
- **Known issues:** position jumps were seen (~0.3–0.4 m after a ~90° head turn; once ~1 m in a 30 s run;
  `TrackingConfidence.DEGRADED` marks them); the runtime's timestamps and tracking flags are not usable;
  `XR_EXT_hand_tracking` is advertised but crashes the runtime, so hand tracking stays off; a long press on the
  touchpad opens a system app (see the runtime notes).

### Documentation

| Document | Contents |
| --- | --- |
| [docs/scene.md](docs/scene.md) | Scene API: panels, text, images, placement, designing for this display |
| [docs/api.md](docs/api.md) | Session, renderer, poses, quality gate, errors, lifecycle |
| [docs/integration.md](docs/integration.md) | Adding the SDK to an app; your own renderer |
| [docs/x3-pro-runtime-notes.md](docs/x3-pro-runtime-notes.md) | How the X3 Pro runtime deviates from OpenXR, and what the SDK does about it |
| [docs/architecture.md](docs/architecture.md) | How it works, repository layout |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Building, tests |
| [CHANGELOG.md](CHANGELOG.md) | Versions |

### Roadmap

- **0.3** (done): pointer API (dot / ray), touchpad facts, lifecycle hardening, tracking confidence
- **0.3.1** (done): pointer safety (no clicks on stale targets), cheaper panel updates (reused buffers), timings
- **0.4**: Jetpack Compose content in panels
- **0.5**: recorded pose traces for testing without the glasses
- **Later**: spatial anchors or OpenXR spatial containers, if the RayNeo runtime starts to support them

### Licence

Apache License 2.0 ([LICENSE](LICENSE), [NOTICE](NOTICE), [third-party notices](THIRD_PARTY_NOTICES.md)).
The RayNeo SDK is under RayNeo's own terms.
