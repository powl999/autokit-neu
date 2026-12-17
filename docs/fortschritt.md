# Fortschritt

Legende: ✅ erledigt und getestet · 🟡 umgesetzt, nur teilweise getestet · ⬜ offen · ❌ blockiert.
„Getestet“ heißt immer: wo und wie. Was nicht dasteht, ist **ungetestet**.

Testgeräte: Linux-PC mit Dongle (pyusb), Tablet Rebecco K30 (Android 15, Unisoc, 1280×800) statt Radio/Emulator, Handy Nothing Phone (3a) Pro mit Android Auto 18.3. **Das ESSGOO-Radio selbst wurde nie benutzt.** Die App lief am echten Dongle über die PC-Brücke (Dongle am PC, App per `adb reverse`) und einmal direkt am Android-USB des Radios (ohne Bild, siehe Phase 2), nicht mit dem Dongle direkt am Tablet.

## Phase 0 – Projekt, Build, Doku, Info-Seite, Mock

| Punkt | Stand | Nachweis |
|---|---|---|
| Projektstruktur `app/ native/ tools/ docs/ tests/` (+ `protocol/`, siehe entscheidungen.md) | ✅ | – |
| Gradle-Build (AGP 9.2.1, Kotlin 2.3, NDK 27, CMake), APK ~3,3 MB | ✅ | `./gradlew --offline :app:assembleDebug` |
| Unit-Tests ohne Gerät | ✅ | `./gradlew --offline :protocol:test` → 42 Tests, 0 Fehler |
| Lint mit `NewApi` als Fehler (minSdk 26) | ✅ | `:app:lintDebug` → 0 Fehler |
| Info-Seite + Export | 🟡 | auf K30 angezeigt; Export-Dialog nicht durchgeklickt |
| Mock-Dongle (Testvideo + Testtöne) | ✅ | Unit-Test; `tests/e2e/app_mock.sh` auf K30: 6/6 PASS |
| Emulator API 26/31 | ❌ | kein KVM/keine Images (Änderung außerhalb Projekt nötig → Frage an Paul) |

## Phase 1 – Protokoll-Analyse + PC-Tool

| Punkt | Stand | Nachweis |
|---|---|---|
| AutoKit.apk untersucht | ✅ | verpackt (Jiagu), Ergebnisse in protokoll.md |
| PC-Tool `tools/pc/neokit_pc.py` (info, capture, probe, bridge, Befehlsdatei) | ✅ | echte Sitzungen am PC |
| Handshake, Video, Audio, Medien-Infos am echten Dongle | ✅ | Mitschnitte cap1–3, recov1–3 |
| Touch, Mehrfinger-Touch, Keyframe-Anforderung, Mikrofon-Anforderung | ✅ | über die App am echten Dongle (siehe protokoll.md) |
| Tag/Nacht-Befehl | 🟡 | wird gesendet, Wirkung in AA nicht beobachtet |
| Auflösungs-/DPI-Messreihe | 🟡 | siehe Abschnitt „Messreihe“ unten |

## Phase 2 – USB-Schicht + Zustandsautomat

| Punkt | Stand | Nachweis |
|---|---|---|
| Nativer Link (Parser, Resync, Heartbeat) | ✅ | Mock (Socket) und echter Dongle über PC-Brücke (Socket) |
| usbdevfs-Bulk direkt am Android-USB | 🟡 | **Radio (MT8163, Android 13), 12.12. 13:08:** Dongle öffnen, Initialisierung, alle Antworten, Handy finden und `Plugged` klappen (0 Resyncs, 0 USB-Fehler). **Kein Bild**: Handy steckte, aber Phase 7/Video blieben aus (3×) – Ursache offen, siehe protokoll.md „Handy verbunden, aber kein Bild“ |
| „Handy verbunden, aber kein Bild“: Erkennung und Dongle-Reset (`StallPolicy`) | ✅/🟡 | 4 Unit-Tests; am echten Dongle über die Brücke mit verkürzter Wartezeit: Reset, 30 s Pause, Handy gefunden, Bild 38 s nach dem Hänger (`tools/out/stall-e10`). Die 30-s-Wartezeit selbst wurde nicht abgewartet; ein echter Hänger (wie am Radio) wurde am PC nicht erzeugt |
| Dongle-Reset: 30 s statt 15 s allein lassen; Dongle-Reset auch nach 6× `deviceNotFound` ohne gesehenes `Unplugged` | 🟡 | 15 s zu kurz und 30 s ausreichend je 1× gemessen; die zweite Regel griff am echten Dongle 1× (`stall-e7`), ihr Erfolg wurde nicht aufgezeichnet |
| Normalfall mit dem neuen Build am echten Dongle (Brücke) | ✅ | `tests/e2e/app_bridge.sh`: 6/6 PASS (15:05, 15:15), Bild 6,6–7,5 s nach App-Start |
| Neues Handy-Profil auf derselben Verbindung: Zustand geht wieder auf „Streaming“ (sonst blieb „Handy verbunden, warte auf Bild“ stehen, obwohl Bild kam) | 🟡 | nativ gemeldet, Mock-Test; am echten Dongle ungetestet |
| Zustandsautomat mit Backoff, Stille-Timeout, Permission, Ereignis-Warteschlange | ✅ | 9 Unit-Tests; Echtbetrieb über Brücke |
| App-Neustart bei verbundenem Handy | ✅ | 3× über Brücke: Bild nach ~1,8 s, Handy bleibt verbunden |
| Wiederverbindung nach Auflösungswechsel (Dongle-Reset) | ✅/🟡 | über Brücke: Bild 27 s nach Profilwechsel (bei 15 s Pause); Unit-Tests für die Regel „max. 1 Reset je Abbruch“. Seit 12.12. 15:15 dauert die Pause 30 s → rund 42 s, mit der neuen Dauer nicht neu gemessen |
| USB ohne Popup (device_filter), USB-Freigabe nach Dongle-Neuanmeldung | 🟡 | implementiert; am echten Android-USB ungetestet |
| BOOT_COMPLETED / Autostart | 🟡 | Empfang auf K30 beobachtet (Android 15 schickt ihn beim ersten Start nach Installation); echter Neustart ungetestet |
| Bevorzugtes Handy | ⬜ | Mechanismus des Dongles unbekannt (siehe entscheidungen.md) |

## Phase 3 – Video, Profile, „Erkennen“

| Punkt | Stand | Nachweis |
|---|---|---|
| MediaCodec (NDK) → SurfaceView, Low-Latency, Decoder bleibt bei Surface-Wechsel | ✅ | echtes AA auf K30: 28,5–30 fps, Decode Ø 10–13 ms, 0 Fehler; dekodiert auch bei gesperrtem Bildschirm weiter |
| Warten auf Keyframe + Anforderung | ✅ | nach Neustart 39 Bilder verworfen, 1 Anforderung, dann Bild |
| Ende-zu-Ende-Latenz | ⬜ | nicht gemessen (nur Decode-Latenz) |
| Profile, Editor, „Erkennen“ | ✅ | K30: Erststart → 1280×720@189; Erkennen-Dialog (deutsch) → 800×480 gewählt → Neuverbindung mit Reset → Bild |
| Breitbild-Schwelle aus Messung | 🟡 | siehe Messreihe |

## Phase 4 – Audio + Mikrofon

| Punkt | Stand | Nachweis |
|---|---|---|
| Getrennte AAudio-Streams je Rolle (Usage gesetzt) | ✅ | echtes AA: Medien 48 kHz, Assistent eigener Stream; `dumpsys audio`: USAGE_MEDIA; 1 Aussetzer in ~6 MB |
| Lautstärke je Stream, Ducking, Rampen | 🟡 | implementiert; **nicht abgehört** |
| AudioTrack-Fallback (API < 28) | ⬜ | ungetestet (kein API-26/27-Gerät) |
| Mikrofon Radio → Dongle (16 kHz, AEC) | 🟡 | Assistent-Taste in AA: Aufnahme startet/stoppt auf Befehl, 265 KB gesendet; Spracherkennung mit echter Sprache ungetestet |
| Mikrofon im Hintergrund (andere App vorne) | ⬜ | ungetestet; Android 14+ kann den Mikrofon-Diensttyp im Hintergrund verweigern (Fallback vorhanden, dann evtl. Stille) |

## Phase 5 – Tasten, Diagnose, Log-Export

| Punkt | Stand | Nachweis |
|---|---|---|
| Tasten (KeyEvents vorne, MediaSession im Hintergrund) | ✅ | K30: Weiter/Zurück/Play-Pause/Annehmen → richtige Befehle am Mock; Hintergrund über MediaSession |
| Assistent-/Auflegen-Taste | 🟡 | System fängt sie auf dem Tablet ab; am Radio nur über Bedienungshilfe oder Hersteller-Broadcast (ungetestet) |
| Hersteller-Broadcasts, Anlernmodus | 🟡 | implementiert; am Radio ungetestet |
| Diagnose (Zustand, FPS, Latenz, Bitrate, Decoder-Last, Fehler, Zeitmarken, Log) | ✅ | K30, Mock und echtes AA |
| Log-Export auf Datei/USB-Stick | ✅/🟡 | K30: Dialog → Downloads, 117 KB mit allen Abschnitten (Testdatei danach gelöscht); USB-Stick ungetestet |

## Phase 6 – UI, Launcher, Nachtmodus

| Punkt | Stand | Nachweis |
|---|---|---|
| Glas-Optik mit Effektstufen, Tag/Nacht-Paletten | ✅ | K30, gfxinfo beim Scrollen der Einstellungen (12 Wischer): aus 270 Bilder/0,4 % ruckelig/Median 14 ms; reduziert 280/0,7 %/18 ms; voll 271/0,4 %/19 ms |
| Deutsch/Englisch | ✅ | K30: Umschalten in beide Richtungen; Fehler gefunden und behoben: Hauptschirm/Benachrichtigung blieben in alter Sprache, Videofläche blieb nach Neuaufbau leer (jetzt Keyframe-Anforderung) |
| Launcher-Modus | ✅/🟡 | K30: Schalter an → NeoKit erscheint in der System-Auswahl „Standard-Startbildschirm“, aus → verschwindet. Als Standard gesetzt wurde nichts (Pauls Tablet) |
| Nachtmodus (Zeit/Sensor/System) | 🟡 | manuell Tag/Nacht auf K30 ✅; Sensor/Zeit ungetestet |
| Autostart-Test | ⬜ | ungetestet. Echter Neustart braucht Pauls PIN; ein von der Shell gesendeter Boot-Broadcast erreicht den Empfänger, bekommt aber (anders als der echte) keine Freigabe für den Vordergrunddienst → nicht aussagekräftig |

## Phase 7 – Startbildschirm (Launcher)

| Punkt | Stand | Nachweis |
|---|---|---|
| Vier Seiten: Auto (Bild), Klang, Apps, Tacho; unten eine Leiste mit Symbolen, deren farbiger Fleck beim Wechsel gleitet | ✅ | K30: Leiste und alle vier Seiten per Screenshots geprüft (`--ei page 0..3` nur im Debug-Build) |
| Verspielter Look: jede Seite eigene Farben, langsam wandernde Farbkleckse, große Uhr mit Datum, Knopf Tag/Nacht oben rechts, Tacho als Rundinstrument mit farbigem Bogen, runde Musik-Tasten, DSP-Knopf in Farbverlauf | ✅/🟡 | K30 (Tag und Nacht): Screenshots; Umschalten Tag/Nacht per Knopf geprüft. Wandernde Kleckse nur als Standbild geprüft, auf schwachen Geräten (Effektstufe „aus“) sind sie still. Flüssigkeit am Radio nicht gemessen |
| Wischen zwischen den Seiten; über dem laufenden Android-Auto-Bild kein Wischen (die Ränder braucht Android Auto selbst), dort öffnet der Griff links das Menü | ✅ | K30: Wisch Klang → Apps → Klang; vom Bild über Menü/Leiste zurück |
| Klang: Medienlautstärke, Musik-Tasten, DSP-Knopf, NeoKit-/Android-Einstellungen | 🟡 | Seite gebaut und angezeigt; Lautstärke und Musik-Tasten nicht bedient. **DSP-Knopf am Radio ungetestet** |
| DSP: NeoKit kann die Klang-App des Radios nur öffnen, nicht einbetten (ihre Einstellungen sitzen im MCU des Autos). Gesucht wird die eingestellte App, dann `com.tw.eq` (MT8163-Radios), `com.ts.set.dsp` (Junsun), dann der Name; lange drücken wählt eine andere | 🟡 | am K30 gibt es keine DSP-App (Hinweistext erscheint); Paketname des ESSGOO-Radios nicht am Gerät geprüft (aus dem Internet: `com.tw.eq`) |
| Apps: Alle mit Symbol, Favoriten per langem Drücken | 🟡 | K30: Raster mit 27 Apps im Screenshot; Favoriten nicht bedient |
| Tacho: GPS-Tempo, Richtung, Strecke, Durchschnitt, Höchst, Höhe, Genauigkeit, Satelliten; Tempo oben in der Leiste jeder Seite | 🟡 | K30: Seite mit „Suche GPS-Satelliten“ (kein Empfang im Haus); Werte nicht mit Empfang geprüft |
| Android Auto läuft weiter, während eine andere Seite offen ist | 🟡 | Mock-Video lief nach dem Zurückkehren weiter (Screenshot); Ton nicht angehört |
| CarPlay (iPhone) | ⬜ | Dongle kann es laut eigener Meldung, die App wertet bisher nur Android Auto aus. Kein iPhone zum Testen da |

## Echtbetrieb K30 über PC-Brücke (12.12.)

- CPU ~22–25 % eines Kerns (1280×800 aus 1920×1080-Rahmen, Karte + Musik), Java-Heap 6 MB, nativ 10 MB. USB-Direktweg ungemessen.
- `tests/e2e/app_bridge.sh`: 6/6 PASS (neue Sitzung, Dongle antwortet, Streaming, erstes Bild +9,3 s nach Start, IDR, Brücke). Skript vorher korrigiert: prüfte alte Logzeilen mit, verlor Native-Log (256-KiB-Puffer).
- Ausschnitt + Touch bei 1280×800: ✅ (siehe protokoll.md).

## Messreihe Auflösung/DPI

Am PC mit dem echten Dongle (`tools/out/probe3`, `probe4`; zwischen den Messungen 16 s Pause für den Dongle-Reset):

| Angefragt | dpi | Rahmen von AA | Handy verbunden nach | Layout |
|---|---|---|---|---|
| 1024×600 | 160 | 1280×720, UI mittig 1024×600 | 2,3 s | Karte + Medien, Leiste seitlich |
| 1280×720 | 160 | 1280×720 | 9,1 s | dto. |
| 1280×800 | 160 | 1920×1080, UI mittig 1280×800 | 8,8 s | dto. |
| 1920×720 | 160 | 1920×1080, UI mittig 1920×720 | 9,0 s | dto. |
| 1920×1080 | 160 | 1920×1080 | 8,6 s | dto. |
| 1280×720 | 200 | 1280×720 | 8,8 s | Leiste seitlich (1024 dp) |
| 1280×720 | 240 | 1280×720 | 8,9 s | Leiste unten (853 dp) |
| 800×480 | 160 | ungültig (altes Video der Vorsitzung) | – | – |

Folge für die App: Profilvorschlag = genau die Bildschirmfläche; die App schneidet sie aus dem Standardrahmen aus (`VideoFit`). Auf K30 über die Brücke geprüft: 1280×800 aus 1920×1080 füllt den Bildschirm, Touch trifft (Umrechnung siehe protokoll.md). Der Dongle-Reset nach Profilwechsel klappte 3 von 4 Mal sofort, einmal erst nach längerer Pause → zweiter Reset mit 30 s eingebaut (Wirksamkeit des zweiten Resets in der App ungetestet).

## Commits

- `Phase 0-3` – Grundgerüst bis Video. Die Phasen 0–3 wurden zusammen entwickelt und erst danach committet (Git-Repo war bis dahin nicht angelegt) – Abweichung von „ein Commit pro Phase“.
- Danach je ein Commit pro Fehlerbehebung/Befund aus den Echttests (siehe `git log`).

## Fahrsperre (Listen in Spotify während der Fahrt) – Stand 12.12.

- Am Prüfstand nicht nachstellbar (keine Sperre im Stand; Fahren lässt sich per Shell nicht simulieren).
- Dongle meldet AA die Sensoren Fahrzustand, Tag/Nacht, Ort (protokoll.md). Kein Schalter eingebaut, solange die Ursache nicht gemessen ist.
- Werkzeug für die Messung im Auto: `tools/phone_aa_log.sh start` (zu Hause, Handy per WLAN-adb) → fahren, Sperre auslösen → `tools/phone_aa_log.sh pull` (holt das Log, löscht es am Handy, filtert Fahrzustand-Zeilen nach `driving.txt`). start/pull am Handy getestet; der PID-basierte Stopp ist ungetestet (Handy danach nicht mehr erreichbar).

## Phase 9 – Launcher-Optimierung (12.12.2026)
Ist-Stand vorher: `docs/launcher-ist.md`. Alles **gebaut und kompiliert, Logik unit-getestet (54 Tests grün),
aber auf keinem Gerät gelaufen**: K30-Tablet nicht erreichbar (USB-Port meldet defektes Kabel, kein WLAN-adb),
kein Emulator auf dem PC (kein KVM/System-Image). Nichts davon wurde im Emulator getestet.

| Teil | Umgesetzt | Getestet |
|---|---|---|
| 9a Seitenwechsel | Kantenzone am Griff, Leiste, Tastenaktionen Nächste/Vorherige Seite, Hardware-Layer bei Animation, kein Neuaufbau bei Rückkehr, Statusschritte, AA-Flächen-Check, Bildzeit- und Startzeitmessung in Diagnose/Export | Unit-Tests (Bildzeit-Auswertung, Seitenfolge); Gerät: nein |
| 9b DSP | Probe Stufe 1→2→3, Ergebnis in Diagnose/Einstellungen/Klang-Seite, `AppWindowView`, `BackBar` zurück auf Klang-Seite, DSP-Auswahl aus App-Liste | nein |
| 9c Tacho | Analog/Digital/Minimal, Einstellung + Langdruck, gespeichert, Tag/Nacht + Effektstufe, ≤ 30/s nur bei Änderung | Unit-Test `RedrawGate`; Optik: nein |
| 9d App-Liste | async Laden, Live-Reaktion auf (De-)Installation, Favoriten oben + sortierbar (Langdruck-Menü), Ausblenden + Wieder-Einblenden in Einstellungen, einheitliche gecachte Symbole | Unit-Tests Favoriten/Ausblenden; Gerät: nein |

Am Radio zu testen: Wischen/Kantenzone bei laufendem AA (Bild/Ton laufen weiter?), Bildzeiten in Diagnose
(Startbildschirm), Startzeit vorher/nachher (Vergleichswert vor Phase 9 fehlt – ohne Gerät nicht messbar),
DSP-Probe (welche Stufe), Rück-Leiste (Overlay-Recht nötig), Tacho-Designs bei Fahrt, Symbol-Optik, App
installieren/deinstallieren während die Seite offen ist, Lenkradtaste mit Aktion „Nächste Startseite“ belegen.
DSP-Stufe: noch keine gewählt; erwartet Stufe 3 (API 28, fremde System-App).

### Nachtrag: Test am K30-Tablet (12.12., 21:06–21:14, Android 15, 1280×800, ohne Dongle)
- **Startzeit** (`am start -W`, Kaltstart, Mittel aus 4–6 Läufen): alte Version 0.6.0 ≈ 1261 ms; Phase 9 erst
  ≈ 1353 ms (schlechter) → App-Liste lädt jetzt erst 300 ms nach dem ersten Frame → ≈ 1268 ms (gleich wie vorher).
  Diagnose: „Startbildschirm gezeichnet 1082 ms nach Prozessstart“.
- **Seitenwechsel** über die Leiste: 9 Wechsel, 6,2 % ruckelige Bilder, schlechtester 66 ms (erster Aufbau einer
  Seite), sonst Ø 17–20 ms. Am Radio (51,6 Hz, schwächere CPU) neu messen.
- **AA-Fläche:** Profil 1280×800 = Fenster = Display, nichts verkleinert. Mit AA-Bild nicht getestet (kein Dongle).
- **App-Liste:** Symbole einheitlich, Favoriten per Langdruck, „Einen Platz nach vorne“ funktioniert und wird
  gespeichert. Ausblenden/Wieder-Einblenden und Live-(De-)Installation am Gerät **nicht** getestet.
- **Tacho:** Analog/Digital/Minimal per Langdruck, gespeichert. Mit GPS-Fix nicht getestet (drinnen kein Fix).
- **DSP-Probe** (Ersatz-App „Clock“, das Tablet hat keine DSP-App): Stufe 1 → `SecurityException: Permission
  Denial` (allowEmbedded=false), Stufe 2 → kein Freiform, **Stufe 3 gewählt**; Rück-Lasche erscheint rechts,
  Tipp → NeoKit auf der Klang-Seite, Lasche weg. Auf dem Tablet ist dadurch „Clock“ als DSP-App eingetragen.
- **Lautstärke:** Paul: auf dem Radio geht die Lautstärke nur mit „Systemeinstellungen ändern“. Neu: Berechtigung
  `WRITE_SETTINGS`, Abfrage beim Start (nach den Laufzeit-Berechtigungen, einmal pro Start), Hinweis in der
  Lautstärke-Karte, Zeile + Knopf in Einstellungen › Start. Tablet: Dialog → Systemseite → erlaubt; Regler
  setzt STREAM_MUSIC (8→13→7 gemessen). Am Radio ungetestet.
- Nicht getestet: Kantenzone/Griff über laufendem AA, Lenkradtasten-Seitenwechsel, alles mit Dongle.
- **Icon-Pack + Aquarell** (21:15–21:22, Tablet): Arcticons installiert und gewählt (50 978 Zuordnungen geladen),
  alle Apps im Pack-Stil, Aquarell-Flecken in Eigenfarbe, Farbwahl pro App gespeichert und zurücksetzbar,
  Scroll-Position bleibt beim Neuaufbau. Am Radio ungetestet (dort muss das Pack erst installiert werden).

## Phase 10 – Sonne, Trip, Messung, OBD2, Widgets (14.12.2026)

| Teil | Stand | Getestet |
|---|---|---|
| 10a Dimmen nach Sonnenstand | fertig | Unit-Tests (Berlin ±2 min, Polarnacht, Rampe, Uhr-Fallback, Override). K30: Probe erkennt adaptive Helligkeit → App-Fenster-Dimmen 34 % nachts, Quelle „fixed“ (kein GPS-Fix am Tablet). Systemhelligkeit-Weg **ungetestet**. |
| 10b Trip-Rechner | fertig | Unit-Tests (Rauschen, Sprünge, Lücken, Speichern/Laden). K30: Ansicht, Reset per langem Druck mit Bestätigung. **Echte Fahrt ungetestet.** |
| 10c Beschleunigung | fertig | Unit-Tests (Interpolation, Abbruch). K30 mit OBD-Simulator: Hinweis beim Öffnen und beim Start, Bedienung gesperrt während Fahrt, 0–100 = 22,55 s (rechnerisch 22,6 s), Kurve, Ergebnisliste. **GPS-Messung und echte Fahrt ungetestet.** |
| 10d OBD2 (ELM327) | fertig | Unit-Tests gegen Mock (Init, Support-Masken, DTC inkl. Mehrfach-Frames, Neuverbindung, Zündung aus, Schreibbefehl verweigert). K30: Simulator (9 Werte) und **WLAN-Transport gegen einen PC-Emulator** (`tools/elm_emu.py` über `adb reverse`): 8 Werte, 16,7 Abfragen/s, Fehlercodes lesen (P0171/P0420 mit Klartext), Löschen mit doppelter Bestätigung, Löschsperre während der Fahrt. **Bluetooth-Transport und echter Adapter/echtes Auto: ungetestet.** |
| 10e Widget-Seite | fertig | K30: Raster, Bearbeiten (verschieben, Größe, entfernen, hinzufügen), Layout bleibt nach Neustart. Uhr, Mini-Tacho, Mini-Trip, OBD-Kachel laufen. Mini-Player: Hinweis zur Freigabe erscheint; **mit erteilter Freigabe ungetestet** (Freigabe am Tablet bewusst nicht selbst erteilt). Wetter: „keine Daten“ sauber angezeigt; **echter Abruf ungetestet** (Tablet ohne Position). |

Weitere Ergebnisse am K30:
- Seitenwechsel kalt (alle 5 Seiten): schlechtester 49,8 ms, 11 % ruckelige Bilder; Diagnose zeigt Helligkeit, Fahrdaten-Rate, OBD-Zustand mit Abfragen/s, Wetter.
- OBD-Abfragen: 5/s im Hintergrund (Runde 1 s), mehr nur bei sichtbaren OBD-Werten. Simulator-km zählen nicht in Trips.
- Zwei Fehler beim Test gefunden und behoben: Absturz durch gleichzeitigen Zugriff auf die Messkurve (UI liest, Fahrdaten-Thread schreibt) und mehrfach gespeicherte Ergebnisse.
- Protokoll-Modul: 90 Tests grün.

**Paul muss am Radio prüfen:**
1. Einstellungen › Helligkeit: was steht bei „Steuerung“? (Systemhelligkeit oder App-Fenster.) Nachts dunkler?
2. Tacho › Trip nach einer Fahrt: Strecke plausibel gegen den Kilometerzähler? Kein Zuwachs im Stand?
3. Info-Seite: „Internet am Radio“ ja/nein.
4. Widgets: Mini-Player-Freigabe erteilen (Hinweis antippen) und prüfen, ob Titel/Cover erscheinen.

**Kaufen (für OBD2):** ein ELM327-Adapter mit **echtem ELM327-Chip oder guter Kopie (v1.5/v2.x)**. Bluetooth Classic (SPP) bevorzugt, weil das Radio dafür keine WLAN-Verbindung aufgeben muss; WLAN-Adapter (192.168.0.10:35000) gehen auch, belegen aber das WLAN des Radios. Sehr billige „v2.1“-Klone melden oft falsche Protokolle – im Zweifel ein Markengerät (z. B. mit PIC18F25K80). Der Golf 6 spricht CAN (ISO 15765-4), das kann jeder ELM327.

## Phase 11 – Handy-Brücke (Stand 14.12.2026)

| Teil | Stand | Getestet |
|---|---|---|
| Protokoll (JSON-Frames, HMAC-Kopplung, Zustände) | fertig, `protocol/` | 97 Unit-Tests grün |
| RFCOMM-Transport Radio ↔ Handy | fertig | K30 ↔ Nothing 3a Pro: Kopplung, RTT 36/115/203 ms, Reconnect 1,2 s ohne Code, 10:38 min stabil |
| Wetter vom Handy (Open-Meteo) | fertig | nur Testdaten am Tablet angekommen; echter Abruf vom Handy **ungetestet** |
| Auto-Start am Handy (CDM/FGS) | fertig | **ungetestet** (braucht echtes Ein-/Aussteigen) |
| Internet fürs Radio über die Brücke (VPN + Relay) | fertig | K30 ohne WLAN: HTTP per Name/IP, 3 MB in 39 s (~0,6 MBit/s), Prüfsumme gleich; VPN geht bei WLAN automatisch aus |
| ZLink ohne Dongle (Knopf/Autostart) | fertig | nur mit Ersatz-App am K30; echtes ZLink **ungetestet** |
| Bluetooth-Tethering (PAN) | Anleitung | am Testgerät lehnt der Stack ab (Schalter springt zurück) → durch VPN-Weg ersetzt |

Am Radio zu prüfen (Paul):
- Einstellungen › Handy-Brücke › „Bluetooth“: zeigt das MT8163-Radio einen nutzbaren Bluetooth-Adapter für Apps? Wenn nicht, geht die Brücke dort nicht.
- „Internet über das Handy“: einmalige VPN-Freigabe bestätigen; am Handy „Internet fürs Radio teilen“ an.
- Ist ZLink installiert und wird es unter „Ohne Dongle: Radio-App“ gefunden?
- Akkuverbrauch am Handy über eine längere Fahrt (in 10 min nicht messbar).

## OBD2-Kopplungs-Fix (Stand 16.12.2026)

Der klassische Bluetooth-ELM327-Stecker wurde in der Suche gefunden, die Kopplung schlug
aber fehl. Diagnose, alle acht Hypothesen mit Prüfergebnis und der Reproduce-Weg:
`docs/obd-kopplung.md`. Kurz:

| Teil | Stand | Getestet |
|---|---|---|
| Kopplungs-Zustandsautomat (`protocol/.../BtPair.kt`) | fertig | 18 Unit-Tests grün (FakeGateway: alle Fehlerfälle der Aufgabe) |
| Verbindung ohne Pairing (0.6.7, Pauls Car-Scanner-Befund) | fertig | Unit-Tests 16–18; am Radio zu bestätigen |
| Android-Gateway + App-Antwort auf Kopplungsanfrage | fertig | K30 (Android 15) + A059P (Android 17): Suche→Koppeln→Receiver→Bond-Beobachtung belegt |
| PIN-Strategie 1234/0000/6789 + eigene PIN | fertig | Unit-Tests; am Gerät die Rotation bei hängendem Bond belegt |
| Socket-Fallback (sicher/unsicher/Kanal 1) + Gedächtnis | fertig | am Gerät alle drei Wege mit Exceptions im Log belegt; **Erfolg** bleibt dem echten Adapter vorbehalten (Emulator hat keinen SDP-Eintrag – dieses BlueZ 5.88 erlaubt keine lokale Registrierung) |
| Aufräumen („Alte Kopplung löschen“ + automatisch) | fertig | hängende Bonds am Gerät behandelt; removeBond-Reflection auf Android 15+17 erreichbar |
| Kopplungs-Log + Status-Bildschirm + Export-Abschnitt | fertig | Log am Gerät vollständig; Export-Text per Code-Weg (USB-Stick-Test steht Pauls Radio-Test) |
| Geräte-Test (`androidTest`) | fertig | läuft auf beiden Testgeräten (`am instrument`) |
| ELM327-BT-Emulator (`tools/elm_bt_emu.py`) | fertig | Loopback-Test am PC; Grenzen dokumentiert |

**Paul muss am Radio prüfen (Bestätigung des Pre-Release v0.6.7):**
1. APK aus dem GitHub-Release v0.6.7 installieren (Prüfsumme in der Release-Datei).
   **Car Scanner vorher ganz schließen** (auch aus dem Hintergrund) – der Adapter nimmt nur
   eine Verbindung gleichzeitig an.
2. Zündung an, Adapter einstecken, Bluetooth an → Einstellungen › OBD2 › „Bluetooth“ →
   **„Adapter suchen und koppeln …“** → Adapter antippen.
3. Erscheint kein Berechtigungs-Dialog: Einstellungen → Apps → NeoKit → Berechtigungen
   manuell setzen (Hinweis steht auch in der App).
4. Kopplung steht unter „Kopplungs-Status“; bei „wrong code“-Dialogen oder hängendem
   Bond: **„Alte Kopplung löschen“** und neu versuchen; bei fremder PIN: „Eigene PIN eingeben“.
5. Log-Export per USB-Stick („Voll-Report exportieren“, Abschnitt „== OBD-Kopplung ==“) –
   damit ist die Ursache am Radio endgültig belegbar und der Release wird hochgestufen
   (`gh release edit v0.6.7 --prerelease=false`).

**Ehrliche Grenze**: Der Kopplungserfolg mit Pauls echtem Adapter und die ESSGOO-ROM-
Eigenheiten (H1/H5) sind ohne das Radio nicht belegbar – deshalb Pre-Release. Die
Reparatur deckt alle acht Hypothesen ab und ist auf zwei echten Geräten durchgelaufen.

**Schlüsselsicherung**: Der Release-Schlüssel (`.signing/neokit.keystore`) liegt bewusst
nicht im Repo. Am Test-PC ist eine Sicherung angelegt (`~/.keystores/`, Rechte 600,
Backup-Datei `neokit.keystore.backup-20261216`). Ohne diesen Schlüssel lässt sich die App
auf dem Radio nicht aktualisieren – die Datei also gut sichern (z. B. USB-Stick + eine
weitere Kopie). Neue Versionen werden immer mit demselben Schlüssel signiert.

## OBD2-Seite mit Graphen (Stand 17.12.2026, Issue #2)

| Punkt | Stand | Nachweis |
|---|---|---|
| Ring-Puffer + Leistungsschätzung (Protocol) | ✅ | `./gradlew --offline :protocol:test` → TrendTest + erweiterter fuelModel-Test, 0 Fehler |
| OBD2-Seite: Kacheln (Drehzahl, Leistung, Tempo, Last, Kühlmittel, Batterie) mit Graphen | ✅ gebaut | `:app:assembleDebug` grün; Darstellung am Radio **nicht geprüft** |
| Übrige Werte + Verbrauch-Zeile | ✅ gebaut | gleicher Build |
| Fehlercodes-Karte unverändert | ✅ | – |

**Paul muss am Radio prüfen (Pre-Release v0.10.0):** Tacho-Seite › OBD2 – passen die Kacheln und
Graphen auf seine Radios-Auflösung, sind Leistung und Verbrauch während der Fahrt plausibel?
