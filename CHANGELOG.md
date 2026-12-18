# Changelog – NeoKit (Radio-App)

Alle Änderungen in chronologischer Reihenfolge, neueste zuerst. Format orientiert sich an
Keep a Changelog; Versionen nach SemVer (`major.minor.patch`).

## 0.10.4 (19.12.2026)

- Musik im Dongle-Betrieb nicht mehr dauerhaft leise: Navi-Ducking nur noch, solange wirklich Navi-Ton ankommt (der Dongle meldete naviStart ohne Stop).

## [0.10.3] – 18.12.2026 (Pre-Release)

- Dongle-Bild: keine Artefakte mehr nach verlorenen Bildern (letztes gutes Bild bleibt stehen bis zum nächsten Vollbild); Decoder bekommt mehr Zeit, ohne das USB-Lesen zu bremsen.
- PC-Werkzeug `tools/pc/analyze.py` misst Tap→Bild-Latenz und Ton-Aussetzer.

## [0.10.2] – 18.12.2026 (Pre-Release)

- Dongle-Bild: USB-Lesen wartet nie mehr auf den Video-Decoder (eigener Decoder-Thread, Warteschlange max. 6 Bilder, Rückstand wird bis zum nächsten Keyframe verworfen). Behebt wachsende Verzögerung von Bild, Touch und Ton (bis 20 s).

## [0.10.1] – 17.12.2026 (Pre-Release)

**OBD2-Seite schöner, Batteriespannung genauer**
- Kacheln 3 × 2 in gleicher Höhe, passen auf einen Bildschirm: farbiger Punkt, Großzahl mit Einheit,
  Min–Max der letzten ~90 s, Graph mit Farbverlauf und Endpunkt. Farben je Wert; Kühlmittel kalt/warm/heiß,
  Batterie schwach/ok/lädt/„zu hoch?" färben die Kachel.
- Statuszeile kompakt mit farbigem Zustandspunkt; „Weitere Werte" zweispaltig.
- Batterie: wenn das Steuergerät PID 42 (Modulspannung) meldet, wird diese gelesen statt `ATRV`
  (misst der Adapter selbst; billige Adapter zeigen 1–2 V zu viel, Paul sah 16 V). Fallback `ATRV`.

## [0.10.0] – 17.12.2026 (Pre-Release)

**OBD2-Seite: Kacheln mit Graphen statt nur einer Liste**
- Die sechs wichtigsten Werte als Kacheln mit Großzahl und Verlaufs-Graph der letzten ~90 s
  (auto-skaliert): Drehzahl, Leistung (Schätzung), Geschwindigkeit, Motorlast, Kühlmittel, Batterie­spannung.
- Leistung aus dem Verbrauch geschätzt (× Energiegehalt × Wirkungsgrad; Benzin ~2,7 kW pro l/h,
  Diesel ~3,4, Diesel ohne gemeldete Kraftstoffrate keine Schätzung) – als „geschätzt" gekennzeichnet.
- Übrige Werte (Saugrohrdruck, Ansaugluft, Drosselklappe, Kraftstoffrate) kompakt als Zeilen,
  Verbrauch-Zeile immer sichtbar. Issue #2.

## [0.9.0] – 17.12.2026 (Pre-Release)

- Ton vom Handy über die GlassDrive-Verbindung (GlassDrive 2.9.0): eigener Wiedergabe-Thread, Audiofokus, Rückstau > 0,4 s wird verworfen.

## [0.8.2] – 17.12.2026 (Pre-Release)

- Einstellungen-Knopf in der unteren Leiste: rund und mittig statt gestreckt und oben angeklebt.

## [0.8.1] – 17.12.2026 (Pre-Release)

- Automatik: GlassDrive gewinnt schon bei der Anmeldung des Handys. Vorher warteten Radio und Handy
  aufeinander, wenn die NeoKit-Startseite offen war (kein Bild).
- Der Bild-Schalter zeigt immer den aktuellen Modus.

## [0.8.0] – 17.12.2026 (Pre-Release: wartet auf Pauls Radio-Bestätigung)

**Ein Schalter für das Bild: Automatik / Android Auto / CarPlay / GlassDrive**
- Auf der Warte-Karte, der GlassDrive-Karte und in den Einstellungen (ersetzt „Bild“ und „Handy-Art“).
- Automatik: Dongle und GlassDrive warten beide; das erste Handy mit Bild gewinnt, das andere wird
  für die Fahrt abgeschaltet. Trennt sich das Handy, warten wieder beide.
- Fix: GlassDrive gewollt und beide liefen → bisher wurde GlassDrive gestoppt statt des Dongles.

## [0.7.0] – 17.12.2026 (Pre-Release: wartet auf Pauls Radio-Bestätigung)

**GlassDrive besser eingebunden**
- Radio-Knopf in GlassDrive (Handy ≥ 2.6.0) öffnet den NeoKit-Launcher; der Stream läuft weiter.
- Im GlassDrive-Modus heißt der erste Tab „GlassDrive“ und führt zurück zum Handy-Bild
  (vorher: leere Android-Auto-Seite).
- Lenkradtasten (Weiter, Zurück, Play/Pause, Home, Zurück-Taste) gehen ans Handy, solange GlassDrive
  streamt; vorher landeten sie beim nicht vorhandenen Dongle.

## [0.6.9] – 17.12.2026 (Pre-Release: wartet auf Pauls Radio-Bestätigung)

**OBD2: drei Fehler aus Pauls Diagnose (Issue #1)**
- Kanal-1-Verbindung ging nie: die versteckte Methode `createRfcommSocket(int)` wurde mit `Integer`
  gesucht → immer „auf dieser ROM nicht verfügbar“. Viele ELM327-Klone brauchen genau diesen Weg.
- Hängende Kopplung („koppelt“) wird jetzt mit `cancelBondProcess` abgebrochen; vorher blieb der
  Bond hängen, `createBond` wurde abgelehnt und jeder Socket brach nach Millisekunden ab.
- Nur noch eine Kopplung zur Zeit (vorher liefen zwei Automaten parallel).
- Absturz behoben: Ergebnis-Dialog nach geschlossener Seite (BadTokenException).

## [0.6.8] – 16.12.2026 (Pre-Release: wartet auf Pauls Radio-Bestätigung)

**GlassDrive: Handy wirft sich nicht mehr selbst raus** – Das Handy probiert WLAN und Wi-Fi Direct
gleichzeitig. NeoKit hat bisher schon beim bloßen Verbindungsaufbau der zweiten Verbindung die
laufende geschlossen. Jetzt ersetzt eine neue Verbindung die alte erst, wenn sie sich mit dem
richtigen Kopplungscode angemeldet hat. Gegenstück am Handy: GlassDrive 2.2.1.

- Getestet: K30 + Pauls Handy (GlassDrive 2.2.1) über WLAN, Bild steht, erstes Bild ~0,6 s nach Anmeldung.

## [0.6.7] – 16.12.2026 (Pre-Release: wartet auf Pauls Radio-Bestätigung)

**OBD2 verbindet jetzt auch, wenn der Adapter das Pairing ablehnt** – Paul meldete: Car Scanner
kommt mit dem Stecker am Radio hin, NeoKit nicht. Ursache: Nach gescheiterter PIN-Runde hat
NeoKit nie versucht zu verbinden. Viele ELM327-Klone brauchen aber gar kein Pairing.

- Scheitert die Kopplung, versucht NeoKit trotzdem alle Verbindungswege (auch „ohne Pairing“).
- Klappt das, merkt sich NeoKit „dieser Adapter braucht kein Pairing“ und überspringt die
  PIN-Runde beim nächsten Mal (spart bis zu ~30 s).
- Scheitert auch die Verbindung, bleibt die ursprüngliche Meldung (z. B. „alle PINs falsch“ mit
  „Eigene PIN eingeben“) erhalten; die Details nennen PINs und Verbindungswege.
- Meldung und Status sagen „verbunden“ statt „gekoppelt“, wenn kein Bond entstand.
- 3 neue Unit-Tests (jetzt 18 für den Kopplungs-Automaten).

## [0.6.6] – 16.12.2026 (Pre-Release: wartet auf Pauls Radio-Bestätigung)

**Aufräumen und Kopplung gehen jetzt ohne System-Bluetooth-Einstellungen** – Pauls
ESSGOO-Radio hat kein Bluetooth-Menü, die alte Kopplung ließ sich dort nicht löschen.

- **„Alte Kopplung löschen“**: funktioniert auch ohne gewählten Adapter – dann werden alle
  gekoppelten Geräte zum Löschen angeboten (Auswahl-Dialog). Lässt die ROM einen Bond nicht
  entfernen, kommt eine ehrliche Meldung mit Log-Export-Hinweis (USB-Stick); Gedächtnis und
  Status werden auf jeden Fall geleert.
- **„Bluetooth-Einstellungen öffnen“**: auf Radios ohne System-Menü kein Absturz mehr, sondern
  ehrliche Meldung – Suchen, Koppeln, Löschen und Status gehen alle in dieser App.
- **Android-Geräteauswahl (Alternative)**: gibt jetzt Rückmeldung, wenn auf dem Radio kein
  Geräte-Picker existiert (statt Stille).

## [0.6.5] – 16.12.2026 (Pre-Release: Kopplung am Radio noch zu bestätigen)

**OBD2-Kopplung über klassischen Bluetooth-ELM327 repariert.** Der Adapter wurde in der
Suche gefunden, die Kopplung schlug aber fehl (Paul, ESSGOO-Radio). Diagnose und alle
Prüfwege: `docs/obd-kopplung.md`.

### Behoben / Neu
- **Kopplungs-Zustandsautomat** (`protocol/.../BtPair.kt`): testbarer Ablauf
  Berechtigungen → Suche beenden → Auswahl → Koppeln mit PIN-Strategie → Bond abwarten →
  Verbinden mit Fallback-Wegen → Adapter prüfen (ATZ) → Fertig. 15 Unit-Tests mit
  gefälschtem Bluetooth-Gerät (u. a. Berechtigung fehlt, PIN 1 abgelehnt/PIN 2 klappt,
  alle PINs falsch, Suche aktiv, Zeitablauf, Bond hängt, Socket-Weg 1 fällt aus,
  Adapter antwortet mit Müll, Gerät verschwindet, Gedächtnis zuerst, Wachsende Wartezeiten).
- **PIN-Strategie in der App**: 1234 → 0000 → 6789, danach „Eigene PIN eingeben“.
  Die Kopplungsanfrage wird **in der App beantwortet** (`ACTION_PAIRING_REQUEST`-Receiver:
  `setPin` / `setPairingConfirmation`) – der System-Dialog („wrong code“ auf manchen
  ROMs) ist damit nicht nötig, soweit Android es zulässt.
- **Verbindung mit Fallback-Wegen**: sicherer SPP-Socket → unsicherer Socket → Socket auf
  festem Kanal 1 (per Reflection), jeweils mit Zeitgrenze (Watchdog-Thread) und
  `cancelDiscovery()` davor; der einmal funktionierende Weg wird **pro Adapter gemerkt**
  (Gedächtnis) und beim nächsten Mal zuerst genommen.
- **Aufräumen**: hängende Bonds (BONDING > 10 s) werden erkannt, entfernt
  (`removeBond` per Reflection) und mit der nächsten PIN fortgeführt; Knopf
  **„Alte Kopplung löschen“** in den Einstellungen (Bond + Gedächtnis + Status).
- **Kopplungs-Log + Status-Bildschirm**: jeder Schritt (Berechtigungen, Suchergebnisse
  mit Name/Adresse/Klasse/Bond, Bond-Übergänge mit Zeitstempel, Kopplungsanfragen und
  die Antwort der App, Verbindungsversuche mit Methode/Dauer/vollständiger Exception,
  Adapter-Antwort) landet im Log (Tag `obdpair`); Statuszeile in den OBD2-Einstellungen;
  Abschnitt „== OBD-Kopplung ==“ im Voll-Log-Export (USB-Stick, ohne adb). Keine
  Standort- oder Fahrzeugdaten im Kopplungs-Log.
- **Klare deutsche Fehlermeldungen**: jede Ursache hat eigenen Text mit nächster
  Handlung („Berechtigung fehlt“, „PIN abgelehnt, nächste PIN wird versucht“,
  „Adapter antwortet nicht – Zündung an?“ …). Keine allgemeine „Fehler“-Meldung mehr,
  keine verschluckten Exceptions (vollständige Exception-Ketten im Log).
- **Berechtigungs-Weg für Android 12+**: der Automat prüft `BLUETOOTH_CONNECT`/
  `BLUETOOTH_SCAN` vor dem Koppeln und bricht mit eigener Meldung ab; Hinweis auf den
  manuellen Weg über die App-Einstellungen, falls die Radio-ROM den Dialog nicht zeigt.
  Der Berechtigungs-Dialog der App wird protokolliert (gewährt/verweigert).
- **Gerätetest** (`app/src/androidTest/.../BtPairDeviceTest.kt`): fährt den Automaten im
  App-Prozess gegen echte Geräte – läuft auf K30 (Android 15) und A059P (Android 17).
  Befund: `createRfcommSocket(int)` (Kanal-1-Trick) ist auf beiden modernen Versionen
  per Hidden-API blockiert, `removeBond()` erreichbar.
- **Werkzeug** (`tools/elm_bt_emu.py`): ELM327-Emulator über klassisches Bluetooth
  (RFCOMM, Alias „OBDII“) für Kopplungstests am PC; `tools/elm_sdp_reg.c` für Systeme
  mit SDP-Server. Grenzen im Docstring dokumentiert (dieses BlueZ 5.88 erlaubt keine
  lokale SDP-Registrierung).

### unchanged / unberührt
- WLAN-Transport (`TcpTransport`) und Mock-Simulator unverändert; es gibt keinen
  BLE-OBD-Transport, also auch nichts kaputt zu machen.
- OBD bleibt nur lesend (Fehlercodes löschen weiterhin erst nach doppelter Bestätigung).

**Hinweis zum Release**: Pre-Release, weil die Kopplung am echten Radio (und mit Pauls
echtem Adapter) noch nicht bestätigt ist. Nach Pauls Bestätigung hochstufen:
`gh release edit v0.6.5 --prerelease=false`.

## [0.6.4] – 16.12.2026

- OBD-Kopplung: `createBond()` mit Ergebnis-Check (Bei ablehnt: Repair-Hinweis) und
  Bond-Beobachter, der jeden Koppelschritt in den Log schreibt (Kontext: Pauls
  „wrong code“-Meldung aus dem Android-Dialog beim ESSGOO-Radio/K30).

## [0.6.3] – 15.12.2026

- OBD: eigene Bluetooth-Suche für den Adapter (wie OBD-Apps): gekoppelte + gefundene
  Geräte, OBD-Namen zuerst, Standort-Hinweis für Android < 12.

## [0.6.2] – 15.12.2026

- Fix: Absturz bei OBD › Bluetooth auf dem Radio (Android 9).

## [0.6.1] – 15.12.2026

- OBD: Adapter über die System-Geräteauswahl suchen und koppeln (Alternative zur eigenen Suche).

## [0.6.0] – Phase 11 (14.12.2026)

- Handy-Brücke (RFCOMM Radio ↔ Handy), GlassDrive (eigene Phone-UI auf dem Radio),
  OBD2-Grundausstattung (ELM327-Transport-Abstraktion, ObdSession mit Retry, Mock),
  Wetter, Auto-Dimmung, Launcher-Optimierungen – siehe `docs/fortschritt.md` und
  `docs/entscheidungen.md`.
