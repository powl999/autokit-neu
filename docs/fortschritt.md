# Fortschritt

Legende: ✅ erledigt und getestet · 🟡 umgesetzt, nur teilweise getestet · ⬜ offen · ❌ blockiert.
„Getestet“ heißt immer: wo und wie. Was nicht dasteht, ist **ungetestet**.

## Phase 0 – Projekt, Build, Doku, Info-Seite, Mock

| Punkt | Stand | Nachweis |
|---|---|---|
| Projektstruktur `app/ native/ tools/ docs/ tests/` (+ `protocol/`, siehe entscheidungen.md) | ✅ | – |
| Gradle-Build (AGP 9.2.1, Kotlin 2.3, NDK 27, CMake) | ✅ | `./gradlew --offline :app:assembleDebug` |
| Unit-Tests ohne Gerät | ✅ | `./gradlew --offline :protocol:test` → 35 Tests, 0 Fehler |
| Lint mit `NewApi` als Fehler (minSdk 26) | ✅ | `:app:lintDebug` → 0 Fehler, 31 Warnungen (Stil) |
| Info-Seite (Android, SoC, RAM, Display, Decoder, Audio, USB) + Export | 🟡 | auf K30 angezeigt; Export-Dialog nicht durchgeklickt |
| Mock-Dongle (Testvideo + Testtöne) | ✅ | Unit-Test + App auf K30: Bild, Ton (Medien + Navi-Ansage) |
| Emulator API 26/31 | ❌ | kein KVM/keine Images (Änderung außerhalb Projekt nötig → Frage an Paul) |

## Phase 1 – Protokoll-Analyse + PC-Tool

| Punkt | Stand | Nachweis |
|---|---|---|
| AutoKit.apk untersucht | ✅ | verpackt (Jiagu), Ergebnisse in protokoll.md |
| PC-Tool `tools/pc/neokit_pc.py` (info, capture, probe, bridge) | ✅ | echte Sitzungen am PC |
| Handshake am echten Dongle | ✅ | cap1/cap3: Antwort < 1,1 s, Handy verbunden, Video nach 5,3 s |
| Mitschnitt Video/Audio/Medien-Infos | ✅ | cap3: 120 s, 3124 Bilder, 48-kHz-Audio, MediaData |
| Auflösungs-/DPI-Messreihe | 🟡 | nur 800×480@120 und 1280×720@160 gültig; Rest ungültig, weil das Handy nach Sitzungswechsel nicht zurückkam |
| Touch, Keyframe-Anforderung, Nachtmodus am echten Dongle | ⬜ | noch nicht getestet |

## Phase 2 – USB-Schicht + Zustandsautomat

| Punkt | Stand | Nachweis |
|---|---|---|
| Nativer Link (usbdevfs-Bulk, Parser, Resync, Heartbeat) | 🟡 | über Socket-Transport mit Mock auf K30 getestet; **echter USB-Pfad auf Android ungetestet** (Dongle hängt am PC) |
| Zustandsautomat mit Backoff, Stille-Timeout, Permission | ✅ | 8 Unit-Tests; Mock-Sitzung auf K30 |
| USB ohne Popup (device_filter), BOOT_COMPLETED | 🟡 | Manifest/Receiver vorhanden; Boot-Empfang auf K30 beobachtet (Android 15 schickt ihn beim ersten Start nach Installation); echtes Anstecken ungetestet |
| Handy-Suche mit Wiederholung (wifiConnect) | 🟡 | im PC-Tool am echten Dongle; in der App nur mit Mock |
| Bevorzugtes Handy | ⬜ | Mechanismus des Dongles unbekannt (siehe entscheidungen.md) |

## Phase 3 – Video, Profile, „Erkennen“

| Punkt | Stand | Nachweis |
|---|---|---|
| MediaCodec (NDK) → SurfaceView, Low-Latency, Decoder bleibt bei Surface-Wechsel | 🟡 | K30 (c2.unisoc.avc.decoder, low-latency an): Mock-Video 1280×720 flüssig, 29,9 fps, erstes Bild 150 ms nach erstem Videopaket |
| Echtes AA-Bild in der App | ⬜ | noch nicht (geplant über PC-Brücke) |
| Latenz Ende-zu-Ende gemessen | ⬜ | nur Decode-Latenz (Diagnose-Seite) |
| Profile, Editor, „Erkennen“ | 🟡 | Erststart legt Profil an (K30: 1280×720 Standard); Dialog nicht durchgeklickt |
| Breitbild-Schwelle aus Messung | ⬜ | nicht gemessen |

## Phase 4 – Audio + Mikrofon

| Punkt | Stand | Nachweis |
|---|---|---|
| Getrennte Streams je Rolle (Medien/Navi/Assistent/Telefon/Hinweis), AAudio low-latency | 🟡 | K30 + Mock: Medien 48 kHz Stereo und Navi 16 kHz Mono als eigene AAudio-Streams; 5 Aussetzer in ~60 s (Mock-Zeitgeber in Java) |
| Lautstärke je Stream, Ducking, Rampen | 🟡 | implementiert; Hörtest ungetestet |
| AudioTrack-Fallback (API < 28) | ⬜ | ungetestet (kein API-26/27-Gerät) |
| Mikrofon (Radio/Dongle), Pegel, Test, AEC/NS/AGC | 🟡 | implementiert; Senden an den echten Dongle ungetestet |

## Phase 5 – Tasten, Diagnose, Log-Export

| Punkt | Stand | Nachweis |
|---|---|---|
| Tasten: KeyEvents, MediaSession, Hersteller-Broadcasts, Anlernmodus, Zuordnung | 🟡 | implementiert, KeyMap-Unit-Tests; am Radio ungetestet |
| Diagnose (Zustand, FPS, Latenz, Bitrate, Decoder-Last, Fehler, Zeitmarken, Log) | ✅ | K30 + Mock, siehe Bildschirmfotos im Testlauf |
| Log-Export auf Datei/USB-Stick | 🟡 | Datei-Dialog + Downloads implementiert; nicht durchgeklickt |

## Phase 6 – UI, Launcher, Nachtmodus

| Punkt | Stand | Nachweis |
|---|---|---|
| Glas-Optik mit Effektstufen (aus/reduziert/voll, automatisch) | 🟡 | K30 (Stufe „reduziert“) sieht sauber aus; Stufe „voll“ nicht auf schwachem Gerät gemessen |
| Launcher-Modus (HOME-Alias, App-Raster) | 🟡 | implementiert; ungetestet |
| Nachtmodus (Zeit/Sensor/System), Sync ans Handy | 🟡 | implementiert; Wirkung am Handy ungetestet |
| Autostart-Test | ⬜ | – |

## Commits

- `Phase 0–3` – Grundgerüst bis Video. Die Phasen 0–3 wurden zusammen entwickelt und erst danach committet (Git-Repo war bis dahin nicht angelegt) – Abweichung von „ein Commit pro Phase“.
