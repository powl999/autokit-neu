# DSP-App im Startbildschirm (Phase 9b)

Stand 12.12.2026. **Auf keinem Gerät getestet** – K30-Tablet und Radio waren während der Arbeit nicht
erreichbar (USB: „Cannot enable. Maybe the USB cable is bad?“, kein adb im WLAN), einen Emulator gibt es auf
dem PC nicht. Die App testet die Stufen selbst auf dem Gerät und zeigt das Ergebnis an.

## Wie die App entscheidet
`EmbedProbe` läuft beim ersten Tipp auf „DSP öffnen“ (oder Einstellungen › Startbildschirm › „Einbettung neu
testen“). Ergebnis + Protokoll werden mit Geräte-Fingerabdruck und Paket gespeichert; ROM-Update oder andere
DSP-App ⇒ neuer Test. Sichtbar: Klang-Seite (Text unter der DSP-Karte), Einstellungen, Diagnose
(Karte „Startbildschirm“, mit vollem Protokoll) und Export.

DSP-Paket: nur noch aus Einstellungen (Liste aller installierten Apps, DSP-ähnliche Namen oben) oder Langdruck
auf die DSP-Karte. Keine fest eingetragenen Pakete mehr (vorher `com.tw.eq`, `com.ts.set.dsp` als Rückfall).

## Stufe 1 – eigenes VirtualDisplay
`DisplayManager.createVirtualDisplay` (ohne Flags = privat), `ActivityOptions.setLaunchDisplayId`, Bild in
`ImageReader` prüfen, dann Test-Tipp per `InputManager.injectInputEvent` (Reflection) auf das Display.
Erwartung aus der Plattform (nicht am Gerät belegt):
- Android erlaubt fremden Apps auf einem privaten Display nur, wenn deren Activity `allowEmbedded` setzt
  (System-Apps des Radios tun das praktisch nie) → `SecurityException` beim Start. Das Protokoll schreibt den
  Wert von `allowEmbedded` mit.
- Touch in fremde Fenster braucht `INJECT_EVENTS` (Signatur/System) → abgelehnt. Vor API 29 kennt
  `MotionEvent` kein Ziel-Display; das Radio hat **API 28** ⇒ Stufe 1 scheitert am Radio sicher am Touch.
- Für den Fall, dass beides klappt, gibt es die wiederverwendbare Komponente `AppWindowView` (SurfaceView +
  VirtualDisplay + Touch-Weitergabe); sie wird nur bei bestätigter Stufe 1 benutzt.

## Stufe 2 – Freiform-Fenster
Prüft `FEATURE_FREEFORM_WINDOW_MANAGEMENT` und `Settings.Global enable_freeform_support`. Falls ja: Start mit
`setLaunchBounds` (Inhaltsbereich der Seite) und Fenstermodus 5 (versteckte API, Reflection).
Schalter, die Paul per adb setzen kann (Entwickleroptionen, ändert nichts dauerhaft an der Hardware,
rückgängig mit `0`):
```
adb shell settings put global enable_freeform_support 1
adb shell settings put global force_resizable_activities 1
adb reboot
```
Ob die MTK-ROM (API 28) Freiform dann wirklich zeigt, ist offen; viele Radio-ROMs ignorieren es.

## Stufe 3 – Vordergrund + Rück-Leiste (Rückfall, am Radio wahrscheinlich)
DSP-App startet normal; `BackBar` legt eine Lasche (rechter Rand, 34×120 dp) über alle Apps. Tipp → NeoKit
kommt nach vorn **auf die Klang-Seite** (`EXTRA_PAGE`). Braucht „Über anderen Apps einblenden“ (Einstellungen ›
Start zeigt Status und Knopf). Ohne die Berechtigung bleibt nur die Home-Taste des Radios; die Seite bleibt
erhalten, da die Seiten bei Rückkehr nicht mehr neu gebaut werden (nur bei geänderten Design-Einstellungen).

## Gewählte Stufe
Bis zum Gerätetest: **unbekannt**. Erwartung fürs Radio (API 28, fremde System-App): Stufe 3.
