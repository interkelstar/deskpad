# Privacy Policy — DeskPad

*Last updated: December 15, 2026*

**DeskPad** (`me.kelstar.deskpad`) is an offline Android utility that turns your smartphone into a native touchpad, gyroscope Air Mouse, and remote keyboard controller for external displays and AR glasses.

## Data Collection & Sharing

**DeskPad does not collect, store externally, sell, or share any personal data.**

- No analytics, telemetry, crash reporting SDKs, or advertising trackers.
- No user accounts, cloud sync, or backend servers.
- All app settings (cursor scale, sensitivity, scrollbar side, auto-launch preference) are stored strictly locally on your device via Android `SharedPreferences`.

## Permissions & System Features Used

DeskPad requests only the permissions strictly necessary for its local hardware-control features:

1. **Local Network & Wi-Fi State (`INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`)**
   - Used exclusively on your device's local loopback interface (`127.0.0.1`) and local mDNS discovery to pair with Android's built-in Wireless Debugging (`adb`) and communicate with DeskPad's local `/dev/uhid` virtual mouse driver.
   - DeskPad never connects to external internet servers.
2. **USB Host Access (`android.hardware.usb.host`)**
   - Used exclusively when you grant explicit USB permission for supported AR glasses (VITURE, XREAL, Rokid, RayNeo) to read real-time orientation (IMU) packets for body-turn cursor compensation and optional auto-launch.
3. **Clipboard Access (Write-Only on User Action)**
   - When you type or dictate text inside DeskPad's remote keyboard bar and explicitly tap **Paste** or **Send + ↵**, DeskPad places that text onto your local Android clipboard so it can be pasted into the focused field on your external display. DeskPad never reads or uploads your clipboard history.
4. **Notifications (`POST_NOTIFICATIONS`)**
   - Used exclusively to display the interactive 6-digit Wireless Debugging pairing code prompt during initial setup.
5. **Vibration (`VIBRATE`)**
   - Used solely for optional local haptic feedback.

## Children's Privacy

DeskPad does not collect any data from anyone, including children under 13.

## Contact

If you have questions about this Privacy Policy, please contact the developer via the project's GitHub repository or at `kelstar.me`.

---

# Политика конфиденциальности — DeskPad (RU)

*Последнее обновление: 15 декабря 2026 г.*

**DeskPad** (`me.kelstar.deskpad`) — полностью локальное Android-приложение, превращающее смартфон в тачпад, гироскопическую указку (Air Mouse) и пульт ввода текста для внешних экранов и AR-очков.

## Сбор и передача данных

**DeskPad не собирает, не передаёт и не хранит на сторонних серверах никакие персональные данные.**

- В приложении нет аналитики, телеметрии, рекламы и сторонних трекеров.
- Нет учётных записей, облачной синхронизации и удалённых серверов.
- Все настройки (размер курсора, чувствительность, сторона скроллбара, автозапуск) хранятся исключительно локально на вашем устройстве.

## Используемые разрешения

- **Локальная сеть и Wi-Fi (`INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`):** используются только локально (`127.0.0.1` и mDNS) для встроенного сопряжения с «Отладкой по Wi-Fi» Android и связи с локальным UHID-драйвером мыши. Приложение не обращается к внешним серверам в интернете.
- **USB Host:** используется только после вашего явного разрешения для чтения IMU-датчика подключённых AR-очков (VITURE, XREAL, Rokid, RayNeo) и опционального автозапуска.
- **Буфер обмена:** приложение записывает в локальный буфер обмена только тот текст, который вы сами ввели в панели удалённого ввода и отправили кнопкой «Вставить» / «Ввод + ↵».
- **Уведомления (`POST_NOTIFICATIONS`):** только для удобного ввода 6-значного кода сопряжения «Отладки по Wi-Fi».
- **Вибрация (`VIBRATE`):** только для отключаемого тактильного отклика.
