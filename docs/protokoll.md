# CPC200-CCPA USB-Protokoll – Wissensstand

Jede Aussage hat eine **Quelle** und eine **Sicherheit**:

- Quellen: **[T]** eigener Test mit dem echten Dongle (Mitschnitte unter `tools/out/…`, nicht im Git), **[N]** node-CarPlay (rhysmorgan134/node-CarPlay, Branch `master`, nur gelesen), **[P]** pycarplay (electric-monk/pycarplay, nur gelesen), **[G]** eigenes Vorprojekt GlassDrive (`~/claude/glassdrive`, eigene frühere Tests), **[A]** Analyse von AutoKit.apk 2025.03.19.1126 (Strings/Symbole der nativen Bibliotheken, dexdump).
- Sicherheit: **bestätigt** (eigener Test zeigt es), **vermutet** (aus Fremdquelle/Indiz, nicht selbst geprüft), **offen** (unbekannt).

Kein fremder Code wurde übernommen; Fremdprojekte dienten nur als Nachschlagewerk für Feldbedeutungen.

## Testumgebung

| Was | Wert | Quelle |
|---|---|---|
| Dongle | USB 1314:1520 „Magic Communication Tec. / Auto Box“, bcdDevice 4.09, Seriennr. 0123456789FEDCBA | [T] bestätigt |
| Firmware | `2025.10.15.1127CAY` (SoftwareVersion-Nachricht) | [T] bestätigt |
| Box-Typ | BoxSettings: `boxType` YA, `productType` A15W, `hwVersion` YMA0-WN16-0003, `MFD` 20251015 | [T] bestätigt |
| Unterstützt | `supportLinkType` HiCar, CarPlay, AndroidAuto | [T] bestätigt |
| BT-/WLAN-Name | `AutoKit-7548` | [T] bestätigt |
| Handy | Nothing Phone (3a) Pro (A059P), Android 17, Google Android Auto 18.3 | [T] bestätigt |
| Host | Linux-PC mit pyusb (`tools/pc/neokit_pc.py`), Tablet Rebecco K30 (Android 15, Unisoc) als Ersatz für Radio/Emulator | – |

## AutoKit.apk (Original-App)

| Aussage | Quelle | Sicherheit |
|---|---|---|
| Paket `cn.manstep.phonemirrorBox`, Version 2025.03.19.1126, SHA-256 274ba987…3236 | [A] | bestätigt |
| Java-Teil ist mit 360-Jiagu verpackt (`com.stub.StubApp`, echte DEX verschlüsselt in `libjiagu*.so`) → Protokoll-Logik nicht statisch lesbar | [A] | bestätigt |
| USB über libusb (`libusb_wrap_sys_device`, JNI-Klasse `cn/manstep/phonemirrorBox/BoxInterface/BoxConnection`) | [A] | bestätigt (Symbole) |
| Mikrofon-Aufbereitung mit WebRTC AEC/NS/AGC (`libAudioProcess`) | [A] | bestätigt (Symbole) |
| Software-H.264-Decoder openH264 enthalten | [A] | bestätigt (Symbole) |
| Entpacken zur Laufzeit wurde bewusst **nicht** gemacht (siehe entscheidungen.md) | – | – |

## Transport

| Aussage | Quelle | Sicherheit |
|---|---|---|
| Interface 0, je ein Bulk-IN- und Bulk-OUT-Endpunkt | [T][N] | bestätigt |
| `set_configuration` schlägt bei zweitem Öffnen mit „Resource busy“ (errno 16) fehl, kann ignoriert werden | [T] | bestätigt |
| Der Dongle startet ohne Host neu und meldet sich neu am Bus an | [T] | bestätigt (beobachtet) |
| Lesen in 16-KB-Blöcken genügt; Nachrichten können über mehrere Blöcke gehen | [T] | bestätigt |
| PID 0x1521 als zweite Variante | [N] | vermutet |

## Rahmen (Header)

16 Byte, Little Endian: `magic 0x55AA55AA | länge (nur Nutzdaten) | typ | typ XOR 0xFFFFFFFF`.

| Aussage | Quelle | Sicherheit |
|---|---|---|
| Aufbau wie oben, Prüfwort = `typ ^ 0xFFFFFFFF` | [T][N][P] | bestätigt |
| Nach Lese-Fehlern kann man über das Magic resynchronisieren | [T] (Parser-Tests + Mitschnitte) | bestätigt |

## Nachrichtentypen

| Typ | Name | Richtung | Inhalt | Quelle | Sicherheit |
|---|---|---|---|---|---|
| 1 | Open | → und ← | 7×u32: Breite, Höhe, FPS, Format(5), PacketMax(49152), BoxVersion(2), PhoneMode(2); Dongle sendet es als Bestätigung zurück | [T][N] | bestätigt |
| 2 | Plugged | ← | phoneType (5 = Android Auto, 3 = CarPlay), optional wifi (1) | [T][N] | bestätigt für (5,1) |
| 3 | Phase | ← | u32; beobachtet 7 (Verbindungsaufbau), 8 (läuft) | [T] | bestätigt (Bedeutung vermutet) |
| 4 | Unplugged | ← | leer | [T][N] | bestätigt |
| 5 | Touch | → | action(14 down/15 move/16 up), x, y (0..10000), flags | [N][T] | bestätigt (Tippen auf Play/Pause in AA wirkt) |
| 6 | Video | ← | 20 Byte Kopf + H.264 Annex-B | [T] | bestätigt, siehe unten |
| 7 | Audio | ↔ | 12 Byte Kopf (decodeType, volume float, audioType) + PCM, 1 Byte Befehl oder 4 Byte Lautstärke-Dauer | [T][N] | bestätigt für PCM/Befehle, Lautstärke vermutet |
| 8 | Command | ↔ | u32 Code | [T][N] | bestätigt |
| 9 | LogoType | → | u32 | [N] | vermutet, nicht genutzt |
| 0x0A/0x0C/0x0D/0x0E | BtAddress/BtPin/BtDeviceName/WifiDeviceName | ← | Text | [T][N] | bestätigt für 0x0D/0x0E |
| 0x0F | DisconnectPhone | → | leer | [N] | vermutet |
| 0x12 | BtPairedList | ← | `MAC` + Name, durch `|` getrennt | [T] | bestätigt |
| 0x14 | ManufacturerInfo | ← | | [N] | vermutet, nicht beobachtet |
| 0x15 | CloseDongle | → | leer | [N] | vermutet |
| 0x17 | MultiTouch | → | je Finger: x float, y float (0..1), action (0 up, 1 down, 2 move), id | [N][T] | bestätigt für 1 Finger; Gesten mit 2 Fingern ungetestet |
| 0x19 | BoxSettings | ↔ | JSON | [T][N] | bestätigt |
| 0x2A | MediaData | ← | u32 Untertyp + Daten: 1 = JSON (Titel, App, Zeit), 2 = PNG-Albumcover | [T] | bestätigt |
| 0x99 | SendFile | → | u32 Namenslänge, Name (mit 0), u32 Datenlänge, Daten | [N][G] | Format bestätigt (Dongle verarbeitet Init weiter); Wirkung einzelner Dateien offen |
| 0xAA | Heartbeat | → | leer, alle 2 s | [N][T] | bestätigt (ohne Heartbeat kein Test gemacht) |
| 0xCC | SoftwareVersion | ← | Text | [T] | bestätigt |
| 35 | ? | ← | MAC-Text des Handys, kurz vor Verbindung | [T] | offen |
| 36 | ? | ← | MAC-Text des Handys, zusammen mit Plugged | [T] | offen |
| 37, 38 | ? | ← | leer | [T] | offen |
| 163 | ? | ← | Base64-Block nach Phase 8 | [T] | offen |

## Befehle (Typ 8)

| Code | Bedeutung | Quelle | Sicherheit |
|---|---|---|---|
| 1 / 2 | startRecordAudio / stopRecordAudio (Dongle → Host) | [T] | bestätigt (Assistent-Taste in AA) |
| 7 / 15 | Mikrofon Radio / Dongle | [N], Dongle meldet 7 zurück | 7 bestätigt (Radio-Mikro wird angefordert); 15 ungetestet |
| 12 | Keyframe anfordern | [N][T] | **bestätigt**: IDR mit SPS/PPS kommt ~0,5 s später (2× reproduziert) |
| 16 / 17 | Nacht / Tag (zusammen mit SendFile `/tmp/night_mode`) | [N][T] | bestätigt: AA schaltet laut Handy-Log live um (siehe unten); optisch ist AA ohnehin dunkel |
| 18, 19, 502, 505 | vom Dongle gesendet, Bedeutung unbekannt (18 kurz nach Videostart, 19 nach Open bei laufender Sitzung) | [T] | offen |
| 23 | Audio nicht ans Auto übertragen | [N] | vermutet |
| 24 / 25 | WLAN 2,4 / 5 GHz | [T] | **bestätigt**: mit 25 meldet der Dongle `"WiFiChannel":36`, mit 24 `"WiFiChannel":6`; über 2,4 GHz kam das erste Video 1,7 s nach Plugged (je 1 Messung, `tools/out/band24`) |
| 100/101, 104/105, 106, 113/114 | links/rechts, Auswahl, zurück, hoch/runter | [N] | vermutet, ungetestet |
| 200–205 | 200 Home, 201 Play, 202 Pause, 203 Play/Pause, 204 Weiter, 205 Zurück | [N] | 202 bestätigt (Musik pausiert), Rest ungetestet |
| 300 / 301 | Anruf annehmen / auflegen | [N] | vermutet |
| 500 | requestVideoFocus | [T][N] | bestätigt (vom Dongle) |
| 1000 | wifiEnable | [T] | bestätigt (vom Dongle) |
| 1001 | autoConnectEnable | [T] | bestätigt (vom Dongle) |
| 1002 | wifiConnect (Host fordert Verbindung zum Handy an) | [T][N] | **bestätigt: ohne 1002 sucht der Dongle nie nach dem Handy** (Mitschnitt cap2) |
| 1003 / 1004 / 1005 | scanningDevice / deviceFound / deviceNotFound | [T] | bestätigt |
| 1007 / 1008 | btConnected / btDisconnected | [T] | bestätigt |
| 1009 | wifiConnected | [T] | bestätigt |

## Initialisierung

Reihenfolge (übernommen nach [N], vom Dongle akzeptiert [T]):
`SendFile /tmp/screen_dpi` → `Open` → `/tmp/night_mode` → `/tmp/hand_drive_mode` → `/tmp/charge_mode` → `/etc/box_name` → `BoxSettings {mediaDelay, syncTime, androidAutoSizeW/H}` → Befehle wifiEnable(1000), 5G/2,4G, Mikrofon, audioTransferOff(23) → `/etc/android_work_mode = 1`; ~1 s später `wifiConnect (1002)`.

| Aussage | Quelle | Sicherheit |
|---|---|---|
| Dongle antwortet nach < 1,1 s mit wifiEnable, Namen, Paired-Liste, Version, BoxSettings, Open-Echo | [T] cap1, cap3 | bestätigt |
| Ohne wifiConnect (1002) kein Scan nach dem Handy | [T] cap2 | bestätigt |
| Nach wifiConnect: scanningDevice → Plugged nach ~3,5 s → Phase 7 → Phase 8 → erstes Video nach ~5,3 s | [T] cap3 | bestätigt (1 Messung) |
| Neues `Open` mit **gleicher** Größe bei verbundenem Handy (App-Neustart): Sitzung läuft weiter, Bild sofort | [T] App über PC-Brücke, 3× | bestätigt |
| Neues `Open` mit **anderer** Größe bei verbundenem Handy: kurz altes Video, dann Unplugged; danach antwortet jeder wifiConnect nach ~0,3 s mit deviceNotFound (1005) | [T] probe1/2, App | bestätigt (mehrfach) |
| In diesem Zustand helfen weder wifiConnect-Wiederholung (2,5 min) noch erneutes Senden der Init-Sequenz | [T] App | bestätigt |
| Ohne Host (kein Heartbeat, Interface frei) meldet sich der Dongle nach ~9 s vom USB ab und ~4 s später neu an (zyklisch alle ~12 s) | [T] lsusb/Kernel-Log | bestätigt |
| Nach so einer Neuanmeldung findet der Dongle das Handy wieder (Plugged ~3 s nach Open) | [T] recov3, App | bestätigt (3×) → App macht bei Profilwechsel einen „Dongle-Reset“ (15 s Pause) |
| `/etc/box_name` statt `/tmp/box_name` | [N] | vermutet; Wirkung ungetestet |
| `android_work_mode` = 1 nötig für Android Auto | [N][G] | vermutet; Gegentest offen |
| BoxSettings `syncTime` in Sekunden | [N] | vermutet |

## „Handy verbunden, aber kein Bild“ (12.12.)

| Aussage | Quelle | Sicherheit |
|---|---|---|
| Normal: erstes Video 1,5–4 s nach Plugged (Phase 7 → 505 → requestVideoFocus → wifiConnected → Phase 8 → Video) | [T] cap3, recov1/3, Brücke 13:32–13:36, 14:27 | bestätigt |
| Am Radio (Dongle direkt am Android-USB, MT8163): USB und Initialisierung klappten (alle Antworten da, 0 Resyncs, 0 USB-Fehler), Handy wurde per BT gefunden, `Plugged` und `wifiConnected` kamen – aber nie Phase 7, 505 oder Video. Der Dongle beendete den Versuch nach 63 bzw. 90 s selbst, der nächste blieb gleich stecken (3×). Diagnose `neokit-diagnose-20261212-211255` | [T] Diagnosebericht | bestätigt (was der Dongle meldete); **Ursache offen** – am PC nicht reproduziert, Handy-Log vom Radio-Test fehlt |
| Handy-Log (Brücke, 14:30): nach BT-Verbindung öffnet Android Auto RFCOMM zum Dongle, tauscht die WLAN-Zugangsdaten (5 GHz, Kanal 36) und verbindet erst dann das WLAN. Dabei: „Failed to find network within PT7S“ und „Connected to network FRITZ!Box … while expected AutoKit-7548“ – Phase 7 kam erst 15 s nach Plugged | [T] Handy-Logcat | bestätigt (1 Mitschnitt) |
| Am PC danach (14:30–14:36, alte und neue App gleich): 4 Versuche mit `Plugged → Phase 7 → 505 → Befehl 19 → Unplugged` nach 5–21 s ohne Video. Ab 14:38 antwortete der Dongle auf die Initialisierung nicht mehr, kurz danach war er vom PC getrennt | [T] `tools/out/stall-e4`, `e2e-bridge-143607`, `info-check5g` | bestätigt (beobachtet); Ursache **offen** |
| Nach dem Stromkreis (Dongle ca. 25 min vom USB) antwortete der Dongle wieder normal und das Handy war nach 3,8 s angemeldet | [T] `tools/out/info-1504` | bestätigt (1×) |
| Dongle-Reset mit 15 s Pause reichte nicht: danach sechsmal `deviceNotFound` (0,3 s je Antwort). Erst nach weiteren ~29 s ohne Host fand er das Handy wieder. Mit 30 s Pause: Handy 6,7 s nach dem neuen Open, Bild nach 7,9 s | [T] `stall-e7`, `stall-e8`, `stall-e10` | 15 s zu kurz: 1×; 30 s reicht: 1× |
| `deviceNotFound` kann auch auftreten, ohne dass die App je ein `Unplugged` gesehen hat (Sitzung endete, während kein Host da war): am 12.12. 15:06 über 2 min lang. Die App setzt den Dongle deshalb nach 6 solchen Antworten zurück (höchstens zweimal) | [T] `stall-e5` (alte Zählung) | bestätigt (beobachtet); die neue Regel am echten Dongle ausgelöst, aber nicht bis zum Erfolg beobachtet (`stall-e7`: Regel griff, Ende war nicht mehr aufgezeichnet) |
| Folgerung für die App (`StallPolicy`): 30 s nach Plugged kein Bild, ein Versuch ≥ 10 s ohne Bild oder 3 kurze ohne Bild = Hänger → Dongle-Reset (30 s). Das WLAN-Band wird nie automatisch gewechselt (Wunsch von Paul: immer 5 GHz, wie eingestellt) | [T] `stall-e10` mit Test-Haken (`--ei stallms 800`) | bestätigt: Hänger erkannt, 30 s Pause, neues Open mit 5 GHz, Handy gefunden, Bild 38 s nach dem Hänger |
| Neues Open mit gleicher Größe nach nur ~4 s ohne Host (kein Stromkreis des Dongles): Sitzung läuft weiter, Bild sofort | [T] `stall-e9` | bestätigt (1×) |

## Video

| Aussage | Quelle | Sicherheit |
|---|---|---|
| Kopf: Breite, Höhe, flags (=3), Zeitstempel in ms (+~33 pro Bild), 0 – danach genau eine Access Unit (Annex-B) | [T] cap3 | bestätigt |
| Erste Nachricht enthält SPS+PPS+IDR | [T] | bestätigt |
| Android Auto schickt kaum Keyframes (2 IDR in 120 s) → Decoder darf beim Surface-Wechsel nicht neu erzeugt werden | [T] cap3 | bestätigt |
| 1280×720@30 angefordert → 1280×720 geliefert, ~26 Bilder/s im Mittel, max. 45 KB, Ø 1,9 KB pro Bild | [T] cap3 | bestätigt |
| 800×480 (120 dpi) angefordert → 800×480 geliefert | [T] probe1 | bestätigt |
| 1024×600 → Rahmen 1280×720; 1280×800 → 1920×1080; 1920×720 → 1920×1080; 1920×1080 → 1920×1080 (je 160 dpi) | [T] probe3 | bestätigt (je 1 Messung) |
| Regel: AA sendet nur 800×480 / 1280×720 / 1920×1080, den kleinsten Standardrahmen, der die angefragte Größe enthält | [T] probe3 | bestätigt für die 6 gemessenen Größen; andere Größen vermutet |
| AA zeichnet seine Oberfläche **mittig in der angefragten Größe**, der Rest des Rahmens ist schwarz (z. B. 1024×600 bei x 128, y 60 im 1280×720-Rahmen) | [T] Standbilder probe3 | bestätigt → App schneidet die Mitte aus |
| Touch bei ausgeschnittenem Bild: Position **innerhalb der sichtbaren Fläche**, geteilt durch die **Rahmengröße** (1280×800 in 1920×1080: Pause-Knopf links unten und „Report“ rechts oben treffen; Bezug auf ganzen Rahmen oder auf Fläche/Fläche trifft nicht) | [T] App über Brücke | bestätigt (2 Ziele, je mehrfach) |
| Geteiltes Layout (Karte + Medienkarte) mit Leiste **seitlich** bei 1024×576, 1024×600, 1066×640, 1083×609 und 1280×720 dp; Leiste **unten** bei 853×480 dp (1280×720 @240) und 1083×677 dp (1280×800 @189) | [T] Standbilder | bestätigt → die Lage hängt nicht nur von der Breite ab, offenbar auch vom Seitenverhältnis |
| Genaue Schwelle seitlich/unten (zwischen 853 und 1024 dp) und ob unter ~800 dp ein einspaltiges Layout kommt | – | **offen** |

## Audio

| Aussage | Quelle | Sicherheit |
|---|---|---|
| decodeType → Format: 1/2 44,1 kHz Stereo, 3 8 kHz Mono, 4 48 kHz Stereo, 5 16 kHz Mono, 6 24 kHz Mono, 7 16 kHz Stereo | [N] | 4 und 2 bestätigt [T], Rest vermutet |
| Medien: audioType 1, 48 kHz Stereo, Pakete 15360 Byte (80 ms) | [T] cap3 | bestätigt |
| Navigation: audioType 2 mit naviStart/naviStop | [N] | vermutet (im Test keine Ansage ausgelöst) |
| Befehle (1-Byte-Nutzlast) 1 outputStart … 13 (siehe `AudioCmd`) | [N] | mediaStart/outputStart bestätigt [T] |
| Mikrofon zum Dongle: Audio-Nachricht decodeType 5, volume 0, audioType 3, 16 kHz Mono PCM | [N][T] | Senden bestätigt (265 KB in 8,5 s, keine Fehler); ob der Assistent Sprache versteht: ungetestet |
| Assistent: siriStart, outputStart, inputConfig (audioType 1, decode 5) → Befehl 1; Ende → Befehl 2 | [T] | bestätigt |

## Medien-Infos

| Aussage | Quelle | Sicherheit |
|---|---|---|
| MediaData Untertyp 1: JSON mit `MediaAPPName`, `MediaSongName`, `MediaArtistName`, `MediaSongPlayTime` …, jede Sekunde | [T] | bestätigt |
| MediaData Untertyp 2: PNG-Albumcover (~80 KB) | [T] | bestätigt |

## Nebenwirkung

Beim Verbinden startet Android Auto auf dem Handy die Musik-App (Spotify) automatisch. Das PC-Tool sendet deshalb mit `--pause-media` nach mediaStart den Befehl 202 (Pause). [T] bestätigt.

## App-Messwerte (K30-Tablet, Unisoc, Android 15, über PC-Brücke)

| Wert | Ergebnis | Quelle |
|---|---|---|
| Decoder | c2.unisoc.avc.decoder, Low-Latency-Modus angenommen | [T] |
| Bildrate | 28,5–30 fps bei 1280×720 | [T] Diagnose |
| Decode-Latenz (Eingang → Ausgabe) | Ø 9,6–13 ms, max. 15–31 ms | [T] Diagnose |
| Erstes Bild nach erstem Videopaket | 25–150 ms | [T] Zeitmarken |
| App-Start → Bild, Handy schon verbunden | ~1,8 s | [T] Zeitmarken |
| Profilwechsel (andere Auflösung) → Bild | ~27 s (davon 15 s Dongle-Reset) | [T] |
| Audio | 1 Aussetzer in ~6 MB Musik, Puffer 130 ms | [T] Diagnose |
| Ende-zu-Ende-Latenz (Handy → Radio-Bild) | **nicht gemessen** | – |

Gilt für das Tablet über die PC-Brücke (USB → PC → adb → Tablet), nicht für das ESSGOO-Radio mit direkt angestecktem Dongle.

## Android Auto am Handy (Log des Handys während Verbindung über Dongle, 12.12.)

| Aussage | Quelle | Sicherheit |
|---|---|---|
| Dongle meldet sich bei AA als `manufacturer=AutoBox, model=Universal, headUnitProtocolVersion=1.1, headUnitMake=f1x, headUnitModel=OpenAuto Autoapp` | [T] Handy-Logcat (GH.WIRELESS.SETUP) | bestätigt |
| AA lehnt Template-Apps ohne Play-Store ab: `CAR.VALIDATOR Package DENIED; failed all other checks [in.melo]` (2× = Melo Screen + Full screen), obwohl laut Paul „Unbekannte Quellen“ an ist; Melos Medien-Teil wird angenommen; Template-Apps aus dem Play Store (Blitzer.de, Wetter) erscheinen | [T] | bestätigt; Ursache (Kopfgerät-Kennung vs. Entwickler-Kopfgerät DHU) **offen** |
| Tag/Nacht: AA steht auf „car“ und folgt dem Tag/Nacht-Sensor, den der Dongle meldet. `/tmp/night_mode` beim Start → AA `night=true` bei Sitzungsbeginn; während der Sitzung Datei + Cmd 16/17 → AA schaltet live um (`updateDayNightMode(source=SENSOR)`, < 1 s) | [T] Handy-Log CAR.SENSOR | bestätigt (12.12., je 1×) |
| Fahrsperre (Listen in Spotify) tritt am Prüfstand nicht auf (12 Wischer) | [T] | bestätigt; wie der Fahrzustand im Auto entsteht: **offen** |
| Dongle meldet AA die Sensoren `[13, 10, 1]` = DRIVING_STATUS, NIGHT_DATA, LOCATION (`CAR.GAL … SensorSourceService`); AA fragt zusätzlich 2/6/7 (Kompass, Tank, Handbremse) an → „not supported“. Laut OpenAuto-Quelltext (dessen Kennung der Dongle trägt) wird DRIVING_STATUS immer UNRESTRICTED gemeldet | [T] Handy-Log; OpenAuto `src/autoapp/Service/SensorService.cpp` (development) | bestätigt (Sensorliste); was der Dongle für DRIVING_STATUS/LOCATION wirklich sendet: **offen** – nächster Schritt: Fahrsperre im Auto mit Handy-Log |
