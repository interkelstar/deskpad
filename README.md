# DeskPad (`me.kelstar.deskpad`)

![DeskPad Banner](store-listing/feature-graphic-1024x500.png)

Turn any Android 12+ phone into a **native system cursor controller** (Touchpad + Gyroscope Air Mouse + Remote Keyboard / Voice Dictation) for **any external display** — AR glasses, USB-C portable monitors, or HDMI TVs in Android Desktop Mode — with **zero PC, zero root, and zero third-party apps**.

*Русская версия ниже / Russian summary below.*

## Screenshots

| Touchpad | Air Mouse + AR Glasses IMU | Settings | Built-in UHID Setup |
| :---: | :---: | :---: | :---: |
| <img src="store-listing/screenshots/01-touchpad.png" width="190" alt="Touchpad" /> | <img src="store-listing/screenshots/02-air-mouse.png" width="190" alt="Air Mouse" /> | <img src="store-listing/screenshots/03-settings.png" width="190" alt="Settings" /> | <img src="store-listing/screenshots/04-setup.png" width="190" alt="System Cursor Setup" /> |

## Download

- **Google Play (Closed Beta — 2 clicks):**
  1. Join the open testers group: [deskpad-testers@googlegroups.com](https://groups.google.com/g/deskpad-testers)
  2. Opt in & install from Google Play: [DeskPad Testing Page](https://play.google.com/apps/testing/me.kelstar.deskpad)
- **Direct APK:** Grab the latest signed APK from [**GitHub Releases**](https://github.com/interkelstar/deskpad/releases/latest) (also works with [Obtainium](https://github.com/ImranR98/Obtainium) for automatic updates).

---

## Features

- **True Android Native System Cursor (`/dev/uhid`)** — Real arrow/I-beam cursor, hover states, and smooth left-button hold & drag-and-drop through a kernel virtual HID mouse (not an Accessibility overlay).
- **Locked to External Display** — Automatically binds the virtual mouse exclusively to any connected physical external monitor, TV, or AR glasses (ignoring virtual/screen-recorder displays) so the cursor never slips onto your phone screen, wakes & rebinds automatically after sleep/wake, maintains deterministic cursor size regardless of plug-in order, and safely preserves & restores your pre-existing system settings on disconnect.
- **Zero-PC Built-in Wireless Debugging Setup & 1-Toggle Auto-Start** — Embedded Android Wireless Debugging client with a live 3-step status checklist (USB Debugging / Pairing / Driver), LAN- & IPv6-safe local mDNS discovery, and notification direct-reply for the 6-digit pairing code. Once started, you can turn off both **Wireless Debugging** and **Wi-Fi** right away — keeping **USB Debugging** ON (zero network exposure) lets Android keep the driver running 100% offline until reboot. After a reboot, tap **Start** and flip Wireless Debugging ON for 1 second — DeskPad starts automatically and notifies you when to turn it right back off.
- **Two Control Modes:**
  - **Touchpad** — Immersive sticky fullscreen (portrait or landscape laptop-trackpad mode), smooth pointer acceleration, tap to left-click, double-tap & hold to drag, two-finger scroll, two-finger tap to right-click, and three-finger tap to middle-click.
  - **Air Mouse (Gyroscope Pointer)** — Tilt-compensated gyroscope with drift calibration and click stabilization; tap/hold anywhere for left-click & drag, two-finger tap for right-click, dedicated scrollbar strip (configurable right or left for left-handed users), **Pause (clutch)** button to reposition your hand, and **Center** button to snap the real cursor back to the exact center of the external display.
- **AR Glasses IMU Body-Turn Compensation (4 Brands)** — Native USB HID IMU reader for **VITURE** (One, Lite, Pro XR, Pro 2, Luma), **XREAL** (Air, Air 2, Air 2 Pro, Air 2 Ultra), **Rokid** (Air, Max, Max 2), and **RayNeo / TCL** (Air 3S Pro, Air 4 Pro) without root or proprietary SDKs. Turning your whole body/chair while holding the phone keeps the cursor steady; glancing with just your head does not push the cursor backwards.
- **Auto-Launch on Connect** — Automatically opens DeskPad when supported AR glasses (USB attach) or any external display (HDMI / USB-C DP Alt Mode) are connected (toggleable in Settings).
- **Focus-Safe Remote Text Input & Voice Dictation** — Keeps the external display's keyboard open when clicking (`FLAG_NOT_FOCUSABLE` while bound), plus an in-app typing/voice-dictation bar with Paste, Send + Enter, Backspace, and Hide External Keyboard.
- **OLED Dim Mode** — Pure black minimal-brightness surface with a camera-cutout-aware (including 180° landscape flips & RTL), pixel-shifted Back button to prevent OLED burn-in.
- **Minimal Permissions & Localized** — Zero ads, zero analytics, zero unnecessary permissions (`VIBRATE`, `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS` only). Localized in English (default) and Russian (`values-ru`).

## Quick Start (Android 12+, No PC, No Root)

1. Install **DeskPad** from [Google Play Beta](https://play.google.com/apps/testing/me.kelstar.deskpad) or [GitHub Releases](https://github.com/interkelstar/deskpad/releases/latest).
2. Open **DeskPad** and tap the status pill at the top (**Set up cursor**).
3. If Developer Options are not enabled yet, tap the helper link → **About phone** → tap **Build number** 7 times.
4. Enable **USB Debugging** and keep it ON (it never exposes network ports, and prevents Android from stopping the local driver when you turn off Wi-Fi / Wireless Debugging).
5. Connect to any Wi-Fi network (required by Android for one-time pairing) and tap **Pair & Start**:
   - Developer Options open → turn on **Wireless debugging** → tap **Pair device with pairing code**.
   - Enter the 6-digit code directly inside the **DeskPad** notification.
   - DeskPad pairs and starts the built-in UHID driver automatically. You can immediately turn off **Wireless Debugging** and **Wi-Fi** — the cursor keeps working offline until reboot.
6. After a phone reboot, tap **Start** → DeskPad opens Wireless Debugging → toggle it ON → DeskPad auto-starts in ~1 second and notifies you to toggle it right back OFF.

> **Note on Accessibility gesture conflicts:** If any third-party Accessibility service with gesture capability (`CAPABILITY_CAN_PERFORM_GESTURES`) is enabled, Android's `AccessibilityInputFilter` can cancel touch drags while a hardware mouse is active. DeskPad detects this automatically and shows a one-tap warning banner.

---

## О приложении (RU)

**DeskPad** превращает любой смартфон на Android 12+ в удобный **тачпад**, **гироскопическую указку (Air Mouse)** и **пульт ввода текста / голосовой диктовки** с настоящим системным курсором Android для любого внешнего экрана (AR-очки, USB-C монитор, ТВ по HDMI):

- Настоящий системный курсор ядра (`/dev/uhid`) с жёсткой привязкой к физическому внешнему экрану, авто-перепривязкой после сна и бережным сохранением/восстановлением исходных настроек системы.
- Встроенное сопряжение через «Отладку по Wi-Fi» прямо с телефона (без ПК, рута и сторонних приложений), живой чеклист из 3 шагов и автозапуск «в один тумблер» после перезагрузки. «Отладку по Wi-Fi» и сам Wi-Fi можно сразу выключать — достаточно оставить включённой «Отладку по USB» (без выхода в сеть), чтобы курсор работал полностью офлайн до перезагрузки.
- Тачпад (портрет + горизонтальный «ноутбучный» режим, скролл и ПКМ двумя пальцами, средний клик тремя пальцами, drag-and-drop) и Указка (мгновенный клик и drag, скроллбар справа или слева для левшей, **Пауза**, точный **Центр**).
- Компенсация поворота корпуса через USB HID IMU популярных AR-очков (**VITURE**, **XREAL**, **Rokid**, **RayNeo**).
- Автозапуск при подключении внешнего экрана или AR-очков (переключается в Настройках).
- OLED-режим с защитой от выгорания и обходом выреза камеры при любом повороте экрана, а также ввод текста и голосовой диктовки с телефона.

## Build from Source

```bash
./gradlew testDebugUnitTest assembleRelease
```

## Privacy & License

- **Privacy Policy:** [PRIVACY.md](PRIVACY.md) (100% offline, zero analytics, zero data collection)
- **License:** [MIT](LICENSE)
