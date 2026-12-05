<div align="center">

# MiRearScreenSwitcher (MRSS)

**The Ultimate Rear-Screen Suite for Xiaomi 17 Pro / 17 Pro Max**

One-click app projection · **KandaVerso** Rear OLED Smart Lyrics · **Rear Media Shade** · **Standalone Local ADB** *(No Shizuku or Root Required)*

<p>
  <img src="https://img.shields.io/badge/Device-Xiaomi%2017%20Pro%20%2F%20Pro%20Max-FF6900?style=flat-square&logo=xiaomi&logoColor=white" alt="Xiaomi 17 Pro / Pro Max" />
  <img src="https://img.shields.io/badge/KandaVerso-v1.0.0-784BA0?style=flat-square" alt="KandaVerso v1.0.0" />
  <img src="https://img.shields.io/badge/Mode-Standalone%20Local%20ADB-0EA5E9?style=flat-square" alt="Standalone Local ADB" />
  <img src="https://img.shields.io/badge/License-GPL--3.0-22C55E?style=flat-square" alt="GPL-3.0 License" />
</p>

<br />

<a href="https://ko-fi.com/kandara" target="_blank">
  <img src="https://img.shields.io/badge/%F0%9F%A5%82%20Buy%20me%20a%20Coupe%20of%20Champagne-Support%20Kandara%20on%20Ko--fi-F5C156?style=for-the-badge&logo=kofi&logoColor=1A1423&labelColor=231942" alt="Buy me a Coupe of Champagne on Ko-fi" height="40" />
</a>

</div>

---

## 🌟 Flagship Highlights

### ✨ KandaVerso — Rear-Screen Smart Lyrics & Beat Visuals (`v1.0.0`)

Turn your Xiaomi 17 Pro / Pro Max rear OLED display into a **COTODAMA-inspired kinetic lyric canvas** engineered specifically for Display 1 (`904×572 px`, left dual-camera cutout, `97 px` bezel radius).

- **Pure `#000000` OLED Canvas & Ambient Edge Glow:** Zero-allocation native rendering at 60–120 fps with a beat-reactive luminous sweep gradient hugging Display 1's rounded bezel (`Off` / `Subtle` / `Bold`).
- **Smart Dual Camera Progress Rings:** Wraps both rear lenses in live glowing progress rings — **Top Ring** tracks live song progress, **Bottom Ring** tracks live phone media volume — with per-ring `1 px` X/Y/Size calibration sliders and automatic 180° orientation mirroring.
- **Universal Multi-Language Synced Lyrics Engine:** Keyless, zero-dependency waterfall supporting **word-level karaoke & line-level sync** (TTML, KuGou KRC, NetEase YRC, LRCLIB, lrc.red/Binimum, BetterLyrics) across Latin, **RTL (Arabic/Hebrew)**, and **CJK (Japanese/Chinese/Korean)** scripts, plus offline disk caching, custom local `.lrc`/`.ttml` overrides, and automatic YouTube Music Video offset detection.
- **5 Visual Mood Presets + Auto Album-Art OLED Palette:** Choose **Auto**, **Neon Impact**, **Editorial**, **Cyber Pulse**, or **Velvet Drift**, paired with real-time FFT beat reactivity (with automatic musical cadence fallback when `RECORD_AUDIO` is declined).
- **OLED Burn-In Safe:** Automatically transitions paused lyrics into pixel-shifting OLED Always-On Display after 18 seconds of inactivity and wakes smoothly on playback resume or tap.
- **Built-in 7-Step Interactive Gesture Guide:** Animated miniature Display 1 walkthrough right inside KandaVerso Settings.

#### Display 1 KandaVerso Gesture Controls

| Gesture / Zone | Action |
| :--- | :--- |
| **Tap Disco Ball Icon** *(next to rear clock)* | Launch **KandaVerso** from the Rear Media Shade |
| **Tap Center (50%)** | Play / Pause (with crisp translucent flash feedback) |
| **Swipe Right / Left** | Live swipe-to-sync lyrics (`±0.1 s`, saved per track & app); tap top sync pill to reset to `0.0 s` |
| **Hold Right / Left Edge (25%, 280 ms)** | Accelerated fast-forward / rewind scrubbing synced with the top camera ring |
| **Tap Bottom-Left `\|<` / Bottom-Right `>\|`** | Skip to **Previous** / **Next** track (mirrors cleanly in 180° rotation) |
| **Tap Top Outer Corner `×`** | Exit smoothly back to the Rear Media Shade |

---

### 🎼 Rear Media Shade — Dynamic Rear Music Widget

Transform your rear display into a fully automated, battery-efficient media hub with zero manual setup.

- **Liquid Glass Media Pill & Full-Bleed Blurred Controls:** Customizable pill size & Liquid Glass tint, smooth album-art crossfade with adjustable blur (`0`–`50`), live scrub bar, and instant KandaVerso toggle.
- **Universal Auto-Detection & Auto-Close:** Appears automatically on Display 1 the moment *any* media app plays (Spotify, YouTube Music, YouTube, Apple Music, NetEase, QQ Music, Mi Music, SoundCloud, browsers, etc.) and dismisses cleanly when closed.
- **Persistent Lockscreen Support:** Full music controls and KandaVerso lyrics remain accessible on the rear screen even while your phone is locked.
- **OLED AOD & Battery Optimization:** Automatically fades into pure-black, pixel-shifting OLED Always-On Display when idle, dims brightness to `0.04`, and wakes instantly on tap or track change.
- **Uninterrupted Notifications:** Regular rear-screen notifications continue to arrive cleanly without being blocked.

---

### ⚡ Built-in Standalone Local ADB — No Shizuku, No PC, No Root

MRSS now includes its own **resident Local ADB engine**, making the entire app **100% standalone** — you no longer need to install or maintain Shizuku! *(Shizuku remains supported as an optional backend if you prefer it.)*

Once activated once on-device, MRSS spawns a persistent **UID 2000 shell daemon** that survives Wi-Fi switches and silently auto-recovers after reboots.

#### Quick 1-Minute Auto-Activate Setup Tutorial

1. **One-Time HyperOS Prerequisites** *(in Developer Options & App Info)*:
   - `USB debugging` → **ON**
   - `USB debugging (Security settings)` → **ON**
   - `Disable adb authorization timeout` → **ON**
   - MRSS App Info → `Autostart` **ON** & Battery Saver → **No restrictions**
2. **Enable Accessibility First:**
   - Open phone **`Settings`** → **`Accessibility`** → **`Downloaded apps`** → **`MRSS Local ADB Auto-Activate`** → turn **ON**.
3. **Watch the Magic Happen ✨:**
   - Open **MRSS**, select **`Local ADB`** as your backend, and tap **`Auto-Activate`**.
   - MRSS automatically opens Wireless Debugging, reads the 6-digit pairing code, pairs itself, launches the resident UID 2000 daemon, turns Wireless Debugging back **OFF**, and disables its own accessibility service immediately when done!

---

### 🔮 Coming Soon — KandAI Apps (`GenAI` · Late 2026)

> **Prompt → Custom Rear-Screen App on Xiaomi 17 Pro / 17 Pro Max**
>
> Inspired by the upcoming Xiaomi 18 Pro series, **KandAI Apps** will let Xiaomi 17 Pro / Pro Max owners describe any mini rear-screen utility, widget, or interactive toy in a simple prompt and generate it directly on Display 1. Look for the luminous **KandAI Apps** teaser card in the main menu — arriving **late 2026**.

---

## ✨ All Core Features

- 🎯 **Quick Switch**: Project any foreground app to the rear display with one tap from Control Center Quick Settings.
- 📸 **Rear Screenshot**: Capture Display 1 in one tap and save straight to your Gallery (auto-collapses Control Center, keycode wake-up).
- 📹 **Rear Screen Recording**: Floating bubble controller to record Display 1 to `Movies/MRSS_*.mp4` with continuous wake-up.
- ⚡ **Charging Animation**: 3D glass lightning container + gravity-reactive flowing liquid effect on Display 1 when plugged in (toggleable, optional always-on).
- 📢 **Smart Rear Notifications**: Real-time notifications on Display 1 with per-app selection, privacy mode, Do Not Disturb sync, dynamic animation reload, unlimited custom auto-dismiss duration, and **upside-down-only detection** via the main proximity sensor.
- 📱 **Dynamic DPI & 4-Way Rotation**: Adjust rear DPI on the fly (recommended `260`–`350`) and rotate Display 1 (`0°`/`90°`/`180°`/`270°`) with automatic app resurrection.
- 🤚 **Rear Cover Detection & Keep Screen On**: Optional proximity-sensor cover detection and keep-awake modes.
- 🛡️ **Intelligent Protection & Monitoring**: Prevents HyperOS Launcher from overriding projected apps, monitors rear foreground apps every 2 s, and hides MRSS from Recents to prevent accidental kills.
- 🌐 **URI Protocol Automation**: Control MRSS externally from Tasker / MacroDroid via `mrss://` intents.
- 🎨 **Refined Material 3 UI**: Four-color translucent gradient aesthetic with continuous superelliptic (`2.84`) squircle cards and multi-language localization.

---

## 📋 Prerequisites

1. **Device**: Xiaomi dual-screen devices with a rear OLED display (Xiaomi 17 Pro / 17 Pro Max).
2. **Privileged Backend** *(choose one)*:
   - **Built-in Local ADB (Recommended — Standalone):** Zero external apps required. Follow the 1-minute **Auto-Activate** tutorial above.
   - **Shizuku (Optional Alternative):** Install and start [Shizuku](https://shizuku.rikka.app/) via ADB or Wireless Debugging and grant permission to MRSS.

---

## 🚀 Daily Usage Guide

### 1. Add Control Center Quick Tiles
1. Pull down **Control Center** → tap **Edit**.
2. Add the MRSS tiles:
   - **Switch to Rear** — projects the current foreground app to Display 1.
   - **Take Screenshot** — captures Display 1 directly to your Gallery.
   - **Rear Record** *(optional)* — opens the draggable floating recorder button.

### 2. Enable Rear Media Shade & KandaVerso
1. Open **MRSS** and enable **Rear Notification** + **Rear Media Shade**.
2. Tap the **KandaVerso** card to customize Visual Moods, Ambient Edge Glow, Dual Camera Ring alignment, Live Beat Reactivity, and manage your cached lyrics / sync offsets library.
3. Play any song, flip your phone, and tap the **disco ball icon** next to the rear clock to enter KandaVerso!

### 3. URI Protocol (`Tasker` / `MacroDroid`)
- `mrss://switch?current=1` — Switch current foreground app to Display 1
- `mrss://switch?packageName=com.example.app` — Switch a specific app to Display 1
- `mrss://return?current=1` — Return the rear app to the main display
- `mrss://screenshot` — Capture a rear-screen screenshot
- `mrss://config?dpi=300&rotation=0` — Set rear DPI and rotation (`0`–`3`, matching `wm user-rotation`)

---

## 🔧 Technical Architecture & Permissions

### Core Stack
- **Flutter + Native Android (Java 11):** Material 3 frosted squircle settings UI paired with zero-allocation native `Canvas` / `Choreographer` rendering on Display 1.
- **Privileged Execution:** Resident UID 2000 Local ADB daemon (TLS 1.3 + Conscrypt) or Shizuku binder IPC for `ActivityTaskManager`, `wm density`, `wm user-rotation`, `screencap`, and `screenrecord`.
- **Media & Lyrics Engine:** `NotificationListenerService` + `MediaSessionManager` + `Visualizer(0)` FFT beat detector + multi-stage keyless lyrics pipeline with LRU disk cache and MV offset store.

### Permissions Explained
- `BIND_NOTIFICATION_LISTENER_SERVICE` — Monitors media sessions (for Rear Media Shade & KandaVerso) and rear-screen notifications.
- `BIND_ACCESSIBILITY_SERVICE` *(one-time, auto-disables)* — Powers one-tap Local ADB Wireless Debugging self-pairing.
- `RECORD_AUDIO` & `MODIFY_AUDIO_SETTINGS` *(optional)* — Enables live speaker-output FFT beat reactivity for KandaVerso (smoothly falls back to lyrics cadence if declined).
- `WAKE_LOCK` / `FOREGROUND_SERVICE` / `POST_NOTIFICATIONS` — Keeps rear display services reliable and responsive.
- `SYSTEM_ALERT_WINDOW` — Required for the draggable rear screen recording overlay.
- `QUERY_ALL_PACKAGES` — Populates the app selector for rear notification forwarding.
- `moe.shizuku.manager.permission.API_V23` — Used only when Shizuku backend mode is selected.

---

## 🛠️ Build From Source

```bash
# Install Flutter dependencies
flutter pub get

# Run Flutter static analysis & widget tests
flutter analyze
flutter test

# Run Android host-JVM unit tests (lyrics parsers, DSP, layout, cache & preferences)
cd android && ./gradlew :app:testDebugUnitTest --console=plain && cd ..

# Build Release APK (arm64-v8a, R8 minification + resource shrinking)
flutter build apk --release --split-per-abi --target-platform android-arm64
```

Output APK: `build/app/outputs/flutter-apk/app-arm64-v8a-release.apk`

---

## 🥂 Support the Project

If **KandaVerso**, the **Rear Media Shade**, and **Standalone Local ADB** brought your Xiaomi 17 Pro / Pro Max rear screen to life, consider toasting the developer:

<div align="center">

<a href="https://ko-fi.com/kandara" target="_blank">
  <img src="https://img.shields.io/badge/%F0%9F%A5%82%20Buy%20me%20a%20Coupe%20of%20Champagne-Support%20Kandara%20on%20Ko--fi-F5C156?style=for-the-badge&logo=kofi&logoColor=1A1423&labelColor=231942" alt="Buy me a Coupe of Champagne on Ko-fi" height="44" />
</a>

<sub>Every coupe fuels KandaVerso updates & upcoming <strong>KandAI Apps</strong> development ✨</sub>

</div>

**Original Upstream Community:**
- QQ Group: **932738927** — [Join group chat](https://tgwgroup.ltd/2025/10/21/%e5%85%b3%e4%ba%8emrss%e4%ba%a4%e6%b5%81%e7%be%a4/)
- Upstream MRSS Author Support: [Buy AntiOblivionis a coffee](https://tgwgroup.ltd/2025/10/19/%e5%85%b3%e4%ba%8e%e6%89%93%e8%b5%8f/) ☕

---

## 📝 Changelog

### KandaVerso v1.0.0 & Standalone Edition (2026)
- ✨ **KandaVerso Rear OLED Smart Lyrics:** Full-bleed COTODAMA kinetic lyrics canvas, 5 Visual Mood presets, album-art OLED palettes, live FFT beat reactivity, dual camera rings (top = song progress, bottom = phone volume), 1 px calibration, swipe-to-sync, hold-to-seek, bottom-corner Previous/Next track controls, 18 s paused auto-AOD protection, and 7-step interactive gesture guide.
- ⚡ **Built-in Standalone Local ADB:** One-tap on-device self-pairing with resident UID 2000 daemon (no Shizuku required).
- 🎼 **Rear Media Shade Overhaul:** Liquid Glass media pill customization, adjustable album-art blur, and pure-black pixel-shifting OLED AOD.
- 🔮 **KandAI Apps Teaser & Ko-fi Support:** Added upcoming GenAI rear-app teaser card and external Ko-fi support button.

### V3.2.0 (2025)
- Added **"Only When Upside Down"** rear notification mode powered by the main-screen proximity sensor.

### V3.1.x (2025)
- Added full multilingual support (`en` / `zh_CN` / `zh_TW`), sorted app selector, unified kernel foreground service, unlimited notification auto-dismiss duration, and optimized launcher handling.

### V3.0.0 (2025)
- Adopted **GPL-3.0** license; introduced 3D gravity-reactive charging animation, real-time rear notification push, floating rear screen recorder, `mrss://` URI protocol, and Material 3 squircle UI.

---

## 👥 Credits & Acknowledgements

- **KandaVerso, Rear Media Shade & Standalone Local ADB:** [@Kandaraa](https://github.com/Kandaraa)
- **Original MRSS Author:** **AntiOblivionis** — [GitHub](https://github.com/GoldenglowSusie/) · [CoolApk](http://www.coolapk.com/u/8158212) · [Bilibili](https://space.bilibili.com/407059627)
- **Chief Tester:** **Shikizawa** — [CoolApk](http://www.coolapk.com/u/4279097)
- **Acknowledgements:** [Shizuku](https://github.com/RikkaApps/Shizuku), Flutter Team, and Xiaomi HyperOS Team.

---

## 📄 License & Disclaimer

- **V3.0.0 and later:** [GPL-3.0 License](LICENSE)
- **Versions prior to V3.0.0:** MIT License

**Icon Attribution & Disclaimer:** Xiaomi / MIUI / Xiaomi HyperOS icons and trademarks belong to Xiaomi Technology Co., Ltd. CoolApk trademarks belong to Beijing Kuan Network Technology Co., Ltd. MRSS is an independent open-source project not affiliated with Xiaomi; use at your own discretion.
