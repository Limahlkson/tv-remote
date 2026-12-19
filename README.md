# TV Remote

One Android app for the living room: the Fire TV Stick remote and the Hisense TV's infrared
power, volume, mute, channel and Input/AV buttons together.

Also runs a second TV, **Mom's TV** (TCL): tap the name at the top to switch.

Built for a vivo iQOO 12 Pro (has an IR blaster), Android 16.

## How it works

- **Fire TV** – uses the stick's own local remote API (the one Amazon's Fire TV app uses):
  `https://<ip>:8080`, self-signed cert, API key `0987654321`, PIN pairing returns a client token
  in the `description` field. Idle sticks are woken with a DIAL POST to `http://<ip>:8009/apps/FireTVRemote`
  (plus a Wake-on-LAN packet when the stick announced its MAC). Protocol notes:
  AustrianCanvasSociety/firehose-remote `docs/protocol.md`.
- **Hisense TV** – NEC infrared at 38 kHz through `ConsumerIrManager`. Two code sets
  (from Flipper IRDB Hisense captures):
  - Set A (default): NECext address `00 BF` – Power 0D, Input 12, Mute 0E, Vol+ 44, Vol- 43, Ch+ 4A, Ch- 4B,
    Up 16, Down 17, Left 19, Right 18, OK 15, Back 48, Exit 5C
  - Set B: NEC address `04` – Power 08, Input 0B, Mute 09, Vol+ 02, Vol- 03, Ch+ 00, Ch- 01,
    Up 56, Down 57, Left 58, Right 59, OK 5A, Back 04, Exit 4D
- **Mom's TV (TCL)** - RCA infrared at 38 kHz, address F (Flipper IRDB TCL 65C635K, checked against Tasmota's
  TCL 55P715 / 55T8B), or the TCL Roku NEC set. Optional Wi-Fi link to Google TV / Android TV with the
  Android TV Remote v2 protocol (pairing port 6467, control 6466, TLS client certificate, 6-character code):
  voice and typed YouTube search, live typing, channels, app links, play/pause. No developer mode needed.
- Pressing **Input/AV** switches the pad into *TV menu mode* for 12 s (amber), so swipes, taps and
  Back go to the TV by IR to pick the source. Tap the banner or Home to leave.
- Phone volume buttons change the TV volume by IR while the app is open (can be turned off).
- **Voice search (red mic under Mute):** tap = Dave's manual route into SmartTube search:
  Back, Up, Select, Select (from a playing video: leave player, search button, open search, cursor in box).
  Hold = talk; on release the words are typed into the open box, then Select runs the search
  (Enter via the text API doesn't arrive). Channel tiles / typed searches launch SmartTube first.
- **SmartTube search:** launches SmartTube (package from ⋮ > SmartTube app, else detected in
  `/v1/FireTV/appsV2`, else known names), `dpad_left`, `dpad_up` x12 to reach the Leanback title search
  orb, select, types via `/v1/FireTV/text`, then `\n` to submit. Multi-step sequences wake the stick once,
  then retry each step individually (`submitMacro`).
- **Channels tab:** hold 5 s to tick favourite YouTube channels. Easiest: share a channel or any of its videos from the YouTube app to TV Remote (ACTION_SEND; videos are
  resolved to their channel with the public oEmbed endpoint). Whole lists come from YouTube sign-in
  (`YouTubeAccount.java`: Google OAuth device flow + YouTube Data API v3 `subscriptions?mine=true`, using the
  user's own "TVs and Limited Input devices" client ID), a Google Takeout zip / subscriptions.csv, or names. Tapping a channel tile runs the SmartTube search for its name.
  Avatars are scraped best-effort from the public channel page (og:image).

## Build

GitHub Actions builds `app-release.apk` on every push to `main` and attaches it to a Release.
The signing key in `app/tvremote.keystore` is a personal sideload key kept in the repo so each
build installs over the previous one.

Layout: `app/src/main/java/com/dave/tvremote/`
- `MainActivity.java` – screen, pairing dialogs, settings
- `FireTvClient.java` – Fire TV API, wake, pairing, apps list
- `IrRemote.java` – Hisense IR codes and NEC encoding
- `Discovery.java` – SSDP scan for Fire TVs
- `GoogleTvClient.java` – Google TV link and control (plain Java, no Android classes)
- `GoogleTvDiscovery.java` – finds Google TVs (`_androidtvremote2._tcp`)
- `VoiceEngine.java` – offline hold-to-talk speech recognition
- `TvScreen.java` – comments button: checks SmartTube's PlaybackActivity is in front, reads the screen with
  `uiautomator dump`, finds the "Chat/Comments" control, steers focus with D-pad keys, presses OK
- Hold any Apps/Channels tile: wiggle mode, drag to reorder, Done saves (`order_apps` / `order_channels`)
- Mic tap with ADB: opens `youtube.com/tv?launch=voice` (SmartTube search, cursor in box) from any screen.
  Settings button: `am start -a android.settings.SETTINGS` over ADB
- `AdbClient.java` – minimal ADB-over-Wi-Fi client (port 5555, RSA auth) used to send SmartTube VIEW links:
  channel tiles open `youtube.com/channel/<id>` or `/@handle`; voice/typed search opens
  `youtube.com/results?search_query=...`. Needs ADB debugging on in the Fire TV's Developer options
- `SettingsSheet.java` – settings page
- `Widgets.java`, `Icons.java` – custom drawn controls
