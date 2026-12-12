# NeoKit

Private Android-App als Ersatz für AutoKit (Carlinkit CPC200-CCPA, kabelloses Android Auto) auf Android-Radios.

- `app/` – Android-App (Kotlin, ohne AndroidX): Startbildschirm mit vier Seiten – Android Auto, Klang (Lautstärke, DSP-App des Radios), Apps, Tacho (GPS)
- `native/` – C++: USB, Rahmen-Parser, H.264-Decoder, Audio
- `protocol/` – reines Kotlin: Protokoll, Zustandsautomat, Profile, Tasten, Mock-Dongle (Unit-Tests)
- `tools/pc/neokit_pc.py` – PC-Werkzeug (pyusb): Info, Mitschnitt, Messreihen, TCP-Brücke
- `tests/e2e/` – Ende-zu-Ende-Skripte
- `docs/` – Protokoll (mit Quellen), Entscheidungen, Fortschritt

## Bauen

```sh
./gradlew --offline :protocol:test :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Signatur: `.signing/` (nicht im Git). Fehlt der Ordner, baut Gradle nicht – Schlüssel aus der Sicherung zurückkopieren.

## Testen ohne Auto

- Simulierter Dongle: Einstellungen → Verbindung → „Simulierter Dongle (Test)“, oder
  `adb shell am start -n app.neokit/.ui.MainActivity --es transport mock` (nur Debug-Build).
- Echter Dongle am PC:
  ```sh
  python3 tools/pc/neokit_pc.py bridge &
  adb reverse tcp:7788 tcp:7788
  adb shell am start -n app.neokit/.ui.MainActivity --es transport bridge
  ```
- Mitschnitt am PC: `python3 tools/pc/neokit_pc.py capture --seconds 60 --out tools/out/x --pause-media`
