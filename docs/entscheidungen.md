# Entscheidungen

Offene Punkte aus dem Auftrag, selbst entschieden. Jede Entscheidung mit Grund; änderbar.

## Name und Paket
- **App-Name „NeoKit“**, Paket `app.neokit`. Kurz, neutral, keine Verwechslung mit AutoKit/Carlinkit-Marken.
- Eigener Signaturschlüssel `.signing/neokit.keystore` (nicht im Git, Passwort in `.signing/signing.properties`). Debug und Release sind gleich signiert, damit Updates ohne Deinstallation gehen. **Schlüssel sichern** – ohne ihn kein Update über die installierte App.

## Sprache
- Oberfläche **Deutsch als Standard** (`values/`), Englisch in `values-en/`. Umschaltbar in Einstellungen → Oberfläche → Sprache (Deutsch / English / System), unabhängig von der Radio-Sprache.
- Code-Kommentare kurz Englisch, Dokumente Deutsch.
- Geräteinfo-Export und Diagnose-Bericht sind fest Deutsch (sie sind für Paul, nicht für Endnutzer).

## Projekt- und Git-Struktur
- Projektordner **`~/claude/autokit-neu`** (auf Pauls Hinweis von `~/projects/autokit-neu` dorthin verschoben, wie die anderen Projekte). Build-Caches wurden beim Umzug gelöscht und neu erzeugt.
- Ein Git-Repo im Projektordner, Branch `main`. Lokale Git-Identität „Paul <paul@neokit.local>“ nur in diesem Repo, damit keine echte Mailadresse in die Historie gelangt.
- Ein Commit pro Phase (Phasen 0–3 sind ausnahmsweise in einem Commit zusammengefasst, siehe fortschritt.md).
- Zusätzlich zur vorgegebenen Struktur ein Gradle-Modul **`protocol/`** (reines Kotlin/JVM, keine Android-Abhängigkeit): Protokoll, Zustandsautomat, Profile, Tastenzuordnung, Mock-Dongle. Grund: Unit-Tests laufen ohne Gerät, und Phase 8 (CarPlay) kann dort ergänzt werden, ohne die App anzufassen. Liegt im Projektordner, verletzt also nicht „nichts außerhalb anlegen“.
- `tools/.cache/` (APK, Entpacktes) und `tools/out/` (Mitschnitte mit privaten Daten wie MAC-Adressen und Songtiteln) sind **nicht im Git**.
- Gradle nutzt den vorhandenen Cache `~/.gradle` (Build-Werkzeug, keine Projektdateien). Der Gradle-Wrapper wurde aus dem eigenen Vorprojekt GlassDrive kopiert (Gradle 9.5.0).

## Technik
- **Keine AndroidX-, AppCompat- oder Compose-Abhängigkeiten.** Oberfläche aus normalen Android-Views, programmatisch gebaut. Grund: schneller Kaltstart und wenig RAM auf schwachen Radios, kleine APK (~3 MB inkl. 3 ABIs + Testvideo).
- minSdk 26, **targetSdk 35** (Android 15): neuestes Ziel, dessen Verhalten auf dem Testtablet tatsächlich geprüft werden kann; compileSdk 37.
- Hot-Path komplett nativ (C++17, `native/`): USB-Lesen per `USBDEVFS_BULK` auf dem Dateideskriptor von `UsbDeviceConnection`, Rahmen-Parser, H.264 über `AMediaCodec` direkt auf die Surface, Audio über AAudio. Java/Kotlin sieht nur Steuer-Nachrichten. Keine Java-Heap-Kopien für Video/Audio.
- Statt libusb (wie AutoKit) direkt usbdevfs: keine Fremdbibliothek, gleiche Wirkung.
- AAudio mit Usage/Content-Type erst ab API 28 (Funktionen per `dlsym`, damit die Bibliothek auf API 26/27 lädt); darunter AudioTrack-Fallback aus Kotlin. Einstellung „AudioTrack erzwingen“ als Notschalter.
- Decoder bleibt bei Surface-Wechsel erhalten (`setOutputSurface` auf eine unsichtbare ImageReader-Surface), weil Android Auto kaum Keyframes schickt (siehe protokoll.md).
- Zustandsautomat ist rein (keine Threads, keine Zeit), alle Effekte führt der Dienst auf einem eigenen Thread aus; Ereignisse, die während eines Effekts entstehen, werden eingereiht.
- Reconnect: Backoff 0,5 / 1 / 2 / 4 / 8 / 10 s; Zähler wird nach 20 s stabiler Verbindung zurückgesetzt. Handy-Suche: wifiConnect wiederholt nach 1, 8, 8, 15, 15, dann alle 30 s.
- Stille-Timeout (Dongle schickt nichts mehr) standardmäßig **aus**, weil der Dongle ohne Handy lange schweigen darf und Heartbeats nur in eine Richtung gehen. Einstellbar.
- **Automatisch auf 2,4 GHz ausweichen, wenn das Handy angemeldet ist, aber kein Bild kommt** (`StallPolicy`): gemessen ist, dass das Handy langsamer und seltener ins 5-GHz-Netz des Dongles findet als ins 2,4-GHz-Netz; ob das die Ursache am Radio war, ist offen. Nur 5 → 2,4 GHz, nie umgekehrt erzwungen; die app setzt den Schalter „WLAN 5 GHz“ nicht zurück, sondern merkt sich die Ausweichlösung und zeigt sie in den Einstellungen und in der Diagnose an. Änderbar, falls sich 2,4 GHz im Auto als zu störanfällig fürs Bild erweist.
- Glas-Effekte: Stufe automatisch nach Gerät: Low-RAM-Gerät oder < 1,6 GB RAM → „aus“; Android 12+ mit ≥ 3,5 GB RAM und ≥ 8 Kernen → „voll“; sonst „reduziert“. „Aus“ gilt zugleich als „schwaches Gerät“ (Profilvorschlag dann max. 720p/25 fps). Echtes Blur (RenderEffect) nur ab Android 12 und nur auf Hintergrund-Deko, nie über dem Video.
- Kein Wake-Lock: Bildschirm bleibt nur während des Streamings per `FLAG_KEEP_SCREEN_ON` an. Kein Polling: Diagnose aktualisiert nur, solange sie sichtbar ist.

## Logging
- Ring im Speicher (3000 Zeilen) plus Datei `files/logs/neokit.log` (rotiert bei 1 MB, eine Vorgängerdatei), gebündelt geschrieben.
- Standard: Zustandswechsel, Dongle-Nachrichten außer Video/Audio-PCM/Heartbeat, Fehler, Zeitmarken. „Ausführliches Log“ in den Einstellungen für mehr.
- Export über Datei-Dialog (USB-Stick möglich) oder direkt in „Download/“. Kein adb nötig.

## Testen
- **Emulator ersetzt durch das Tablet Rebecco K30** (Android 15, Unisoc): Auf dem PC fehlt `/dev/kvm` (Modul nicht geladen) und es sind keine Emulator-Images installiert. Beides würde Änderungen außerhalb des Projektordners erfordern → bei Paul nachfragen. Bis dahin: API-26-Kompatibilität nur über Lint (`NewApi` als Fehler) geprüft, **nicht auf einem API-26-Gerät**.
- Mock-Dongle (im `protocol`-Modul) läuft in der App über einen Socket-Paar-Transport mit Testvideo (`assets/mock/mock.h264`, 1280×720, 8 s) und Testtönen; dieselbe Klasse wird in Unit-Tests genutzt.
- PC-Brücke: `tools/pc/neokit_pc.py bridge` + `adb reverse tcp:7788 tcp:7788` gibt der App den echten Dongle über den PC (Transport „PC-Brücke“). So lässt sich die App am echten Dongle testen, ohne den Dongle an das Tablet umzustecken.
- Test-Hook nur in Debug-Builds: `am start -n app.neokit/.ui.MainActivity --es transport mock|bridge|usb`.

## Analyse der Original-App
- jadx-Download wurde vom Sicherheitsfilter abgelehnt; Analyse daher nur mit SDK-Werkzeugen (dexdump, aapt, strings).
- Die APK ist mit 360-Jiagu verpackt. **Kein Entpacken zur Laufzeit** (würde das Ausführen fremden, verschleierten Codes erfordern). Das Protokoll stützt sich deshalb auf eigene Mitschnitte und öffentliche Projekte.

## Bewusst offen gelassen
- **Bevorzugtes Handy:** Wie der Dongle gezielt ein bestimmtes Handy verbindet, ist nicht belegt. Die Auswahl wird gespeichert und protokolliert, aber nicht an den Dongle geschickt. Kandidaten (BoxSettings-Feld, SendFile) ungetestet.
- **Hersteller-Broadcasts für Lenkradtasten** (ESSGOO/FYT/Microntek-Namen in `KeyRouter`) sind nicht verifiziert; der Anlernmodus zeigt, was wirklich ankommt, und eigene Broadcast-Aktionen können ergänzt werden.
- **AA-Layout-Schwelle** (schmal/breit): nicht gemessen, daher keine automatische DPI-Anpassung dafür.
- Phase 7 (Dongle-Einstellungen/Firmware) und Phase 8 (CarPlay) nur auf Pauls Ansage.
