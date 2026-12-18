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
- **Kein automatischer Wechsel des WLAN-Bands.** Bei „Handy verbunden, aber kein Bild“ (30 s ohne Bild, ein langer oder drei kurze Versuche ohne Bild) setzt die App nur den Dongle zurück (30 s allein). 2,4 GHz kommt ausschließlich vom Schalter „WLAN 5 GHz“ – Wunsch von Paul: möglichst immer 5 GHz. Grund gegen automatisches Ausweichen: nicht belegt, dass das Band am Radio die Ursache war.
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

## Startbildschirm
- **NeoKit ist ein Startbildschirm mit vier Seiten** (Bild von Android Auto, Klang, Apps, Tacho) in einer Activity; die bisherige App-Seite ist die erste Seite, damit USB-Start, Oberfläche und Diagnose unverändert bleiben. Der Launcher-Modus (als Standard-Startbildschirm wählbar) bleibt ein Schalter, und „Startbildschirm wählen“ führt zurück zur Systemauswahl, damit man das Radio nicht aussperrt.
- **Verspielter Look ohne Bild-Dateien:** Symbole sind selbst gezeichnet (`IconView`), Farben laufen als Farbverläufe, die Kleckse im Hintergrund wandern nur, solange ihre Seite sichtbar ist, und stehen bei Effektstufe „aus“ (schwaches Gerät) still. So bleibt die App klein und das Android-Auto-Bild ungestört.
- **Vorbild ist das Original von ESSGOO** (Internet-Recherche in Anleitungen, nicht am Gerät geprüft): Hauptseite mit Schnellstart-Leiste, Ausklapp-Leiste mit WLAN/Bluetooth/Helligkeit, eigene DSP-App, Autoeinstellungen, Themen. Übernommen sind Uhr, die DSP-App als eigener Knopf und die Schnellwahl über Favoriten; WLAN-, Bluetooth- und Bildschirm-Aus-Schalter stehen noch aus.
- **Kein Wischen über dem laufenden Bild**: Android Auto braucht die Ränder für seine eigenen Gesten. Dort führt der Griff am linken Rand zum Menü, sonst wischen oder die Leiste unten.
- **DSP/Klang:** Die Klang-App des Radios wird geöffnet statt nachgebaut. Sie ist auf diesen Radios fest im System und stellt den Chip im Auto ein (Internet-Recherche: auf MT8163-Geräten `com.tw.eq`, bei Junsun `com.ts.set.dsp`); ein Ersatz ohne Kenntnis der Schnittstelle wäre raten.
- **Standort nur für den Tacho**, abgefragt erst beim Öffnen der Tacho-Seite; der Standort bleibt im Gerät. Geschwindigkeit erscheint zusätzlich klein in der Kopfzeile der anderen Seiten.
- Keine Wetter-/Verkehrs-Dienste ohne Auftrag: Sie bräuchten Internet und Angaben an Dritte.

## Analyse der Original-App
- jadx-Download wurde vom Sicherheitsfilter abgelehnt; Analyse daher nur mit SDK-Werkzeugen (dexdump, aapt, strings).
- Die APK ist mit 360-Jiagu verpackt. **Kein Entpacken zur Laufzeit** (würde das Ausführen fremden, verschleierten Codes erfordern). Das Protokoll stützt sich deshalb auf eigene Mitschnitte und öffentliche Projekte.

## Bewusst offen gelassen
- **Bevorzugtes Handy:** Wie der Dongle gezielt ein bestimmtes Handy verbindet, ist nicht belegt. Die Auswahl wird gespeichert und protokolliert, aber nicht an den Dongle geschickt. Kandidaten (BoxSettings-Feld, SendFile) ungetestet.
- **Hersteller-Broadcasts für Lenkradtasten** (ESSGOO/FYT/Microntek-Namen in `KeyRouter`) sind nicht verifiziert; der Anlernmodus zeigt, was wirklich ankommt, und eigene Broadcast-Aktionen können ergänzt werden.
- **AA-Layout-Schwelle** (schmal/breit): nicht gemessen, daher keine automatische DPI-Anpassung dafür.
- Phase 7 (Dongle-Einstellungen/Firmware) und Phase 8 (CarPlay) nur auf Pauls Ansage.

## Launcher-Optimierung (Phase 9)
- **Seitenwechsel über laufendem AA:** Kantenzone statt Wischen über das Bild. Der vorhandene Griff links
  (28×96 dp) ist die Zone: Tippen = Menü, Ziehen vom Griff weg (> 48 dp, waagrecht oder senkrecht) = nächste
  Seite. Alles außerhalb geht unverändert an AA, also kein Fehlbedienen von AA durch Wischen. Ohne Wischen:
  sichtbare Leiste unten (auf allen Seiten außer über dem Live-Bild), Menü-Knöpfe und neue Tastenaktionen
  „Nächste/Vorherige Startseite“ (Lenkrad, umlaufend). Eine untere Seitenleiste über AA wurde verworfen: sie
  hätte AA-Bedienelemente unten verdeckt oder die Fläche verkleinert.
- **AA-Fläche:** Overlays verkleinern das Bild nie; `checkArea` vergleicht Fenster mit echter Displaygröße
  und Profil und zeigt Abweichungen (z. B. sichtbare Statusleiste) in der Diagnose.
- **Statusschritte:** „Dongle verbindet …“ / „Handy verbindet …“ + Zeile „Dongle ✓ · Handy … · Bild –“.
- **Kein Neuaufbau bei jeder Rückkehr:** Seiten werden nur neu gebaut, wenn sich ein Design-Schlüssel ändert
  (Tag/Nacht, Effekte, Akzent, Hintergrund, Sprache, Tacho, DSP, Favoriten/Ausgeblendet). Favoriten/Ausblenden
  bauen nur die App-Seite neu.
- **Messung:** Bildzeiten 450 ms ab jedem Seitenwechsel (Choreographer), ruckelig = > 1,5 Bildperioden der
  echten Bildrate (Radio 51,6 Hz). Startzeit = Prozessstart bis erster Frame des Startbildschirms.
- **DSP:** Stufen 1–3 testet die App selbst (siehe dsp-einbettung.md). Keine festen Paketnamen mehr; ohne
  Auswahl fragt die DSP-Karte nach der App.
- **Tacho:** Schnittstelle `GaugeDesign`, drei Klassen (Analog, Digital, Minimal) in einer Canvas-View,
  `RedrawGate` (nur bei Wertänderung, ≤ 30/s, nicht wenn unsichtbar). Leuchten (Blur-Maske/Schatten) nur bei
  Effektstufe „voll“.
- **Symbole:** einheitliche abgerundete Quadrat-Maske; adaptive Icons mit eigenem Hintergrund, alte Icons auf
  Kachel in aufgehellter Eigenfarbe, fehlende als Monogramm. Einmal auf Zielgröße gerendert, Cache im Speicher
  (8 MB) und als PNG im Cache-Ordner (je App-Version). Icon-Packs: weggelassen – keine Pakete auf dem Radio
  bekannt, Aufwand (appfilter.xml parsen) nicht „billig“.
- **Ausblenden:** NeoKit und `com.android.settings` nie ausblendbar (`AppLists.canHide`).
- **Icon-Packs (nachträglich, auf Pauls Wunsch):** Standardformat `appfilter.xml` (ADW/Nova/Go), Auswahl in
  Einstellungen › Design. Vom Pack nicht abgedeckte Apps: Hintergrund/Maske/Skalierung des Packs; hat das Pack
  keine (z. B. Arcticons), das einfarbige Themen-Symbol der App (Android 13+), sonst Graustufen.
  Aquarell-Modus (Standard an): Pack-Symbol auf Aquarell-Flecken (überlagerte Pigment-Kreise mit dunklerem Rand +
  Papierkörnung), Farbe aus dem Original-Symbol oder pro App per Langdruck › „Farbe wählen“ (11 Pigmente).
  Test-Pack am Tablet: Arcticons 15.4.7 von F-Droid (Open Source, Entwickler-Signatur geprüft, minSdk 21 →
  läuft auch am Radio mit API 28).

## Phase 10 – Fahrerassistenz-Seiten (14.12.2026)
- **Sonnenstand**: eigene Umsetzung der NOAA-Näherung (Auf-/Untergang bei Zenit 90,833°, bürgerliche Dämmerung 96°), zwei Iterationen. Geprüft gegen timeanddate.com für Berlin (21.06./21.12.2026), Abweichung ≤ 2 min. Position: GPS-Fix, sonst letzte gespeicherte Position (auf 0,01° gerundet, alle 10 min gesichert), sonst feste Uhrzeiten (Tag ab 7:00, Nacht ab 19:00, 30 min Übergang).
- **Übergang**: „Nacht-Anteil“ 0…1 mit Smoothstep durch die bürgerliche Dämmerung; Thema schaltet bei 0,5, Helligkeit folgt stufenlos (Schritte alle 250 ms). Versatz verschiebt beide Zeiten.
- **Helligkeit**: Systemhelligkeit nur mit WRITE_SETTINGS **und** wenn die ROM sie nicht selbst regelt (adaptive Helligkeit aus, Schreibtest mit Rücklesen nach 2 s). Sonst Fallback: nur das NeoKit-Fenster wird gedimmt. Auf dem K30 (adaptive Helligkeit an) greift der Fallback.
- **Manuelles Umschalten** (Mond/Sonne oben rechts) gilt bis zum nächsten Sonnen-Wechsel.
- **Trip-Rechner**: Tempo aus OBD2 bevorzugt (wenn < 3 s alt), sonst GPS. Gegen Phantom-km: GPS zählt erst ab 3 km/h und Genauigkeit ≤ 30 m, Sprünge > Tempo·Zeit·1,5 + 5 m werden verworfen, Lücken > 5 s nicht überbrückt. Speichern atomar alle 5 s.
- **Reichweite**: Tankinhalt (eingetragen) minus Strecke seit Eintrag × Verbrauch (OBD-Mittel, sonst eingestellter Wert); immer als „Schätzung“ beschriftet.
- **Beschleunigung**: Start = Losrollen (aus den ersten zwei Messwerten zurückgerechnet, nicht vor den letzten Stillstand-Wert); Ziel linear interpoliert. Abbruch bei Tempoverlust > 8 km/h, Lücke > 2,5 s oder > 60 s. Bedienung nur im Stand; Sicherheitshinweis beim ersten Öffnen und bei jedem Start.
- **OBD2 nur lesend**: erlaubt sind nur AT-Befehle und die Modi 01/03/04/07 (Liste im Code, alles andere wird verweigert). Modus 04 (Fehler löschen) nur nach doppelter Bestätigung **und im Stand**. Keine Codierung.
- **Verbrauch**: PID 5E wenn vorhanden; sonst Benzin über Luftmasse (MAF/14,7/745 g/l) oder Saugrohrdruck (Liefergrad 0,85); Diesel ohne 5E → keine Schätzung.
- **Polling**: schnelle Werte jede Runde, langsame jede 10. Runde. Runde ≥ 250 ms solange OBD-Werte sichtbar sind, sonst ≥ 1 s. 3 Zeitüberschreitungen → neu verbinden (Wartezeit 1…30 s); beim Beenden `ATLP`.
- **Simulator**: Simulator-Werte zählen nie in Trips; der Timer darf sie nutzen, Ergebnisse heißen „Simulator“ und zählen nicht als Bestwert.
- **Widgets**: eigenes Raster 6×3 statt Android-AppWidgets (keine Host-Rechte nötig). Mini-Player über Media-Sessions (braucht „Zugriff auf Benachrichtigungen“; NeoKit liest keine Benachrichtigungen). Aktualisierung 1×/s nur bei sichtbarer Seite.
- **Wetter**: Widgets lesen nur den Cache (weather.json). Quelle Handy-Brücke (Phase 11) oder – falls das Radio selbst Internet hat (validiertes Netz) – direkt Open-Meteo, höchstens alle 30 min, Position auf 0,01° gerundet.
- **Texte**: neue Texte über `tr(de, en)` im Code statt strings.xml (weniger Doppelpflege).
- **Commit**: 10a–10e wurden verzahnt entwickelt (gemeinsame Dateien); daher ein Commit für Phase 10 statt fünf, die einzeln nicht bauen würden.

## Phase 11 und Nachträge (14.12.2026)
- **Ein Repo**: Handy-App liegt auf Pauls Wunsch als Modul `handy/` im NeoKit-Repo (privat auf GitHub: powl999/autokit-neu); sie nutzt `:protocol` direkt. APKs beider Apps hängen an GitHub-Releases, damit sie nicht verloren gehen.
- **Transport**: RFCOMM, Radio = Server, Handy = Client (Begründung und Alternativen in `transport.md`), Protokoll in `bruecke-protokoll.md`.
- **Kopplungs-Code**: Fehlversuche zählen über Verbindungen hinweg (`Pairing`-Zustand im Radio), nach 3 Fehlern neuer Code.
- **Icon-Pack**: Option (a) – einmaliger Import der Pack-Icons für alle installierten Apps als PNG in NeoKit (`files/iconpack`), danach kann die Pack-App weg. Später installierte Apps: bei Linien-Packs graues/monochromes Eigen-Icon, sonst normale Kachel; Import kann jederzeit wiederholt werden, solange das Pack installiert ist. Kein Mitliefern aller ~50 000 Icons (+70 MB).
- **Standard-Widgets**: Uhr, Mini-Player, Mini-Tacho, Wetter, Trip, Sonne, App-Verknüpfungen; neu auch „Richtung und Höhe“. In der Bearbeitung „Standard“ setzt die Anordnung zurück.
- **Internet über Bluetooth**: keine eigene Weiterleitung in der App – Android kann das selbst (Bluetooth-Tethering am Handy, „Internetzugriff“ am Radio). Beide Apps erklären die Schritte; das Radio erkennt das Internet (validiertes Netz) und holt das Wetter dann direkt. Eine eigene Proxy-Weiterleitung über die Brücke würde nur NeoKit selbst helfen und wäre langsamer.

### Internet über die Brücke (14.12.2026)
- Radio: eigener `VpnService` (10.111.0.2/24, Route 0/0, DNS 10.111.0.1) mit eigenem Mini-IPv4-Stack (`protocol/.../net/TunStack.kt`): TCP wird lokal beendet und als Byte-Strom über Binär-Frames (`Mux`) zum Handy gereicht; DNS (UDP 53) wird als Paket weitergegeben. Kein UDP sonst, kein ICMP, kein IPv6 (AAAA-Fragen werden lokal leer beantwortet).
- Handy: `Relay` baut die echten Verbindungen; Loopback/Any/Multicast verboten, max. 96 Ströme. Nur über die authentifizierte Brücke, nur wenn am Handy „Internet fürs Radio teilen“ an ist (Standard aus).
- Radio startet das VPN nur, wenn es kein eigenes validiertes Netz hat; prüft alle 30 s.
- Grund statt Bluetooth-PAN: PAN wurde vom Radio-Stack abgelehnt (Schalter springt zurück), der VPN-Weg braucht nur RFCOMM.
- Gemessen (K30 ↔ Nothing 3a Pro): 3 MB in 39 s ≈ 77 KB/s (~0,6 MBit/s), Prüfsumme identisch; HTTP-Seiten per Name und IP. Bekannt: Bei privatem DNS (DoT) kommen IPv6-Adressen durch – Apps mit IPv4-Fallback gehen, `nc` nimmt nur die erste Adresse.

### Ohne Dongle: ZLink (14.12.2026)
- NeoKit baut kein eigenes Android Auto/CarPlay ohne Dongle (bräuchte Google-/Apple-Zertifikate bzw. Apple-Auth-Chip). Stattdessen wird die vorinstallierte, vom Radiohersteller lizenzierte App (ZLink) gestartet.
- Erkennung über den App-Namen („zlink“/„z-link“) oder Paketnamen, kein geratener fester Paketname; feste Wahl über `zlinkPkg` möglich.
- Modi: aus / Knopf auf der Auto-Seite bei „Kein Dongle gefunden“ (Standard) / automatisch öffnen nach 10 s ohne Dongle, einmal pro Systemstart (BOOT_COUNT).
- Getestet auf dem K30 mit den Einstellungen als Ersatz-App (Knopf, Auto-Start, kein zweites Öffnen im selben Start). Mit echtem ZLink ungetestet – auf dem Radio prüfen.

### OBD-Adapter koppeln ohne Radio-BT-Einstellungen (14.12.2026)
- Paul: die Bluetooth-Einstellungen des Radios (CarBT) koppeln den ELM327 nicht. Neu: „Adapter suchen und koppeln …“ öffnet die System-Geräteauswahl (Companion Device Manager, „Gerät auswählen“), danach `createBond()` mit System-PIN-Dialog. Ohne CDM: klassischer AOSP-Gerätepicker. Auf dem Gerät **ungetestet**.
- (15.12.) Eigene Adapter-Suche wie OBD-Apps (Car Scanner): `BtScanDialog` mit `startDiscovery()`, Liste gekoppelt + gefunden, OBD-Namen oben (★), Koppeln per `createBond()`. Android < 12: Standort-Berechtigung + Standort an (Android-Vorgabe für BT-Suche), ab 12: BLUETOOTH_SCAN (neverForLocation). System-Geräteauswahl bleibt als Alternative. Am K30 getestet (Liste erscheint, kein Absturz); Koppeln mit echtem ELM327 und Radio (Android 9) ungetestet.

## 15.12.2026 – OBD2-Kopplung „wrong code“ (Paul-Test am Radio/K30)

- **Symptom**: Der OBD2-Adapter lässt sich nicht koppeln; der Android-Bluetooth-Dialog auf dem
  Radio/K30 zeigt immer „wrong code“. Der Adapter ist **nicht** am Handy gekoppelt (Paul geprüft).
- **Befund**: „wrong code“ ist kein NeoKit-Text, sondern kommt aus dem Android-Pairing-Stack:
  die SSP-Prüfung schlägt fehl, weil die Adapter-Firmware die Bestätigung nicht korrekt
  beantwortet – bei ELM327-Klone der Normalfall. NeoKit kann den System-Dialog nicht
  überschreiben; `createBond()` ist der einzige Public-Weg.
- **Geändert** (`ui/BtScanDialog.kt`): Koppelversuch mit Ergebnis-Check (`createBond()` liefert
  Boolean; `false` = sofortige Info-Box mit Repair-Hinweis), Beobachter auf
  `ACTION_BOND_STATE_CHANGED`, der jeden Schritt in den Log schreibt („Kopple / bonding /
  gekoppelt / nicht gekoppelt“) – damit der nächste Testlauf im Log-Export echte Zahlen hat.
  Bereits gekoppelte Geräte werden nicht doppelt gekoppelt; „koppelt gerade schon“ (z. B. vom
  Handy gestartet) wird nur beobachtet.
- **Was Paul am Gerät tun muss**: alten Adapter-Bond auf K30/Radio entfernen (Android-Bluetooth-
  Einstellungen → Gerät entkoppeln), dann über „Adapter suchen und koppeln …“ neu versuchen;
  fragt der Dialog einen Code ein, 1234 oder 0000 eingeben. Bleibt „wrong code“: Log-Export
  schicken (Zeilen „Koppelstatus“) – dann ist die Ursache Adapter-Firmware und der Ausweg geht
  über den WLAN-Transport oder einen anderen Adapter.
- **Offen**: Koppeln mit echtem Adapter weiterhin am Gerät prüfen (der PC hat keinen Adapter).

## 16.12.2026 – OBD2-Kopplung: Zustandsautomat statt verzetteltem Code (Auftrag „unter allen Umständen“)

Pauls Befund (Adapter wird gefunden, Kopplung schlägt fehl) ist dokumentiert in
`docs/obd-kopplung.md` (alle acht Hypothesen mit Prüfergebnis); die Reparatur:

- **Architektur**: Der Kopplungs-Ablauf ist ein testbarer Zustandsautomat im `protocol/`-Modul
  (`ObdPairFlow` + `BtPairGateway`-Schnittstelle, reine Kotlin-Logik, keine Android-Imports).
  Die Android-Seite (`core/BtPairAndroid.kt`) implementiert das Gateway mit den Public-APIs;
  die beiden im SDK versteckten Methoden (`removeBond`, `createRfcommSocket(int)`) gehen per
  Reflection mit Fallback und vollständigem Exception-Log. Begründung: der Automat muss ohne
  Gerät testbar sein (FakeGateway-Unit-Tests), die Android-Teile sind dünn und debugierbar.
- **Kopplungsanfrage in der App beantworten** (`ACTION_PAIRING_REQUEST`-Receiver: `setPin` /
  `setPairingConfirmation`), statt dem System-Dialog zu vertrauen – der zeigt auf manchen ROMs
  „wrong code“ oder gar nichts. Nur für Adressen, die NeoKit selbst koppelt.
  **Belegte Randbefunde am Gerät**: `createRfcommSocket(int)` ist auf Android 15+17 per
  Hidden-API blockiert (der Kanal-1-Weg ist dort tot), `removeBond()` ist auf beiden
  erreichbar (während BONDING liefert es `false`). Auf Pauls älterer Version vermutlich anders –
  mit dem Geräte-Test messbar.
- **Gedächtnis pro Adapter** (PIN + Socket-Weg in den Einstellungen, `PairMemory`): der einmal
  funktionierende Weg wird zuerst probiert – ELM327-Klone varyen je Gerät im SSP-Verhalten.
- **BlueZ-Befund am Arch-PC**: keine lokale SDP-Registrierung möglich (`/var/run/sdp` fehlt,
  L2CAP-PSM-1 tot) – der BT-Emulator (`tools/elm_bt_emu.py`) hat damit keinen SDP-Eintrag und
  testet die Fallback-Kette/Fehlerbehandlung, nicht den erfolgreichen SPP-Pfad. Der Erfolg
   bleibt dem echten Adapter (Paul) vorbehalten → **Pre-Release-Politik**: Releases bleiben
   Pre-Release, bis Paul die Kopplung am Radio bestätigt (aktuell v0.6.7;
   `gh release edit v0.6.7 --prerelease=false`).
- **Kein AndroidX in der App**: die Geräte-Tests brauchen `androidx.test` – seitdem
  `android.useAndroidX=true` (die App selbst importiert kein AndroidX, APK unverändert).

## 17.12.2026 – OBD2-Seite: Kacheln mit Graphen und Leistungsschätzung (Issue #2)

- **Sechs Werte als Kacheln** statt Zeilen: Drehzahl, Leistung, Geschwindigkeit, Motorlast,
  Kühlmittel­temperatur, Batterie­spannung – Großzahl plus Graph der letzten ~90 s (Ring-Puffer
  `Trend` im Protocol-Modul, auto-skaliert, von Hand gezeichnet). Grund: auf einen Blick lesbar
  während der Fahrt; Zeilen muss man lesen, Graphen zeigen den Verlauf.
- **Leistungsschätzung aus dem Verbrauch**: kW ≈ Kraftstoff pro Stunde × Energiegehalt ×
  Wirkungsgrad (Benzin: ~32 MJ/l, ~30 % → 2,7 kW pro l/h; Diesel: ~35,7 MJ/l, ~35 % → 3,4).
  Aufbauend auf dem bestehenden `FuelModel` (Verbrauch über PID 0x5E oder MAF/Speed-Density),
  als „geschätzt" beschriftet. Grund: OBD2 hat keinen Leistung-PID; die Motorlast ist nur
  relativ zur Drehzahl-Maximum und ergibt keinen Absolutwert. Diesel ohne Kraftstoffrate → keine Schätzung.
- **Graphen von Hand gezeichnet** (Canvas, Fläche + Linie), keine Chart-Library – aus demselben
  Grund wie der Rest der App: kleine APK, schneller Start auf schwachen Radios.
- 18.12. (0.10.2): Dongle-Bild ~20 s verzögert (Paul im Auto mit GlassDrive-Dongle-Modus). Ursache: der eine USB-Lesethread rief `video().submit` direkt auf, und `queue()` wartete bis 20 ms auf einen freien Decoder-Eingang. Mehr Bilder als der MT8163 schafft ⇒ Lesen langsamer als Liefern, der Dongle puffert, Bild UND Ton (gleiche USB-Strecke) laufen immer weiter hinterher. Jetzt: Lesethread übergibt nur in eine Warteschlange (max. 6 Bilder), eigener Feeder-Thread wartet auf den Decoder; läuft die Warteschlange voll, wird bis zum nächsten Keyframe verworfen und einer angefordert. Latenz kann sich so nicht mehr aufstauen.
- 18.12. (0.10.3): Artefakte im Dongle-Bild. Handy-Strom am PC fehlerfrei dekodiert ⇒ Radio-Seite. `submitNow` verwarf ein Bild, wenn der Decoder 20 ms keinen Eingang frei hatte, und dekodierte weiter ⇒ Artefakte bis zum nächsten IDR; jede Keyframe-Anforderung wird vom Dongle als Fokus-Wechsel ans Handy gegeben (Fahrt-Log: 108 Wechsel in 30 s, danach Abbruch). Jetzt: Feeder wartet bis 150 ms (blockiert USB nicht mehr), bei Verlust letztes gutes Bild halten bis zum Keyframe statt kaputt weiterdekodieren; Decoder nach 10 Fehlschlägen neu. `tools/pc/analyze.py`: Tap→Bild-Latenz, Video-Takt, Audio-Unterläufe aus einer PC-Aufnahme.
