# OBD2-Kopplung – Diagnose und Reparatur (16.12.2026)

**Auftrag**: Der klassische Bluetooth-ELM327-Stecker (Paul: Standard-Stecker, klassisches
Bluetooth, kein BLE, kein WLAN) erscheint in der In-App-Suche, die Kopplung schlägt aber fehl.
Repariert, mit Zustandsautomat, Tests, Kopplungs-Log und Release (Pre-Release, weil die
Kopplung am echten Radio noch nicht bestätigt ist).

---

## 1. Ist-Stand vor der Reparatur

Die OBD2-Anbindung kam aus Phase 10d (`protocol/`: Adapter-Abstraktion `ElmTransport`,
`ObdSession` mit Retry/Backoff, `MockElm327`). Der Mock testet das **Protokoll**, nicht die
Bluetooth-Kopplung – deshalb fiel der Kopplungsfehler nie auf.

Der Kopplungs-Weg in der App (`app/src/main/kotlin/app/neokit/ui/BtScanDialog.kt`, Stand
16.12. vormals):

1. Suche: eigene `startDiscovery()`, Liste aus gekoppelten + gefundenen Geräten (OBD-Namen
   mit ★ markiert), Android < 12 braucht Standort für die Suche.
2. Beim Antippen: **sofort** `onPicked(address)` (Adresse speichern, Session starten) und
   dann `createBond()` – mit dem **System-PIN-Dialog** als einzigem PIN-Weg.
3. Ein `ACTION_BOND_STATE_CHANGED`-Beobachter protokollierte nur den Bond-Zustand
   (Hinzugekommen am 15.12. nach Pauls „wrong code“-Meldung, Commit 93ff342/v0.6.4).
4. Der Verbindungsweg (`core/ObdManager.kt`, `BtTransport`): **ein einziger** sockets –
   `createRfcommSocketToServiceRecord(SPP)` (sicherer SPP-Socket), `cancelDiscovery()`
   davor, keine Zeitgrenze, kein Fallback, keine Gedächtnis.

Was fehlte (und fehlt dem alten Weg konsequent):

- keine Laufzeitanfrage/Prüfung der Android-12-Berechtigungen im Kopplungs-Pfad selbst
  (nur in der Suche),
- keine PIN-Strategie, kein `ACTION_PAIRING_REQUEST`-Handler, kein `setPin`/
  `setPairingConfirmation` – auf ROMs ohne (oder mit fehlschlagendem) System-Dialog
  lief der Bond in die Stille bzw. „wrong code“ (SSP-Prüfung der Adapter-Firmware),
- kein `cancelDiscovery()` vor dem Verbindungsaufbau erzwungen (nur ein `runCatching`),
- kein Aufräumen hängender Bonds (`removeBond`),
- kein Gedächtnis für den einmal funktionierenden Weg,
- keine Zeitgrenzen beim `connect()` (blockierte potentially den Session-Thread),
- Exceptions teils verschluckt (`runCatching` ohne Log).

## 2. Neue Architektur

```
Berechtigungen prüfen > Suche beenden > Auswahl > Koppeln mit PIN-Strategie
  > Bond-Zustand abwarten > Verbinden mit Fallback-Wegen > Adapter prüfen (ATZ) > Fertig
```

| Baustein | Datei | Aufgabe |
|---|---|---|
| Zustandsautomat (rein, testbar) | `protocol/src/main/kotlin/app/neokit/obd/BtPair.kt` | `ObdPairFlow` mit `BtPairGateway`-Schnittstelle; PIN-Liste 1234/0000/6789 + eigene PIN; Socket-Pfade sicher/unsicher/Kanal-1; Backoff; `onState`-Callback für den Status-Bildschirm |
| Android-Gateway | `app/src/main/kotlin/app/neokit/core/BtPairAndroid.kt` | Public-APIs + Reflection für die versteckten Methoden (`removeBond`, `createRfcommSocket(1)`); `ACTION_PAIRING_REQUEST`-Receiver beantwortet die Anfrage in der App; Watchdog-Threads mit Zeitgrenze; jede Exception vollständig im Log (Tag `obdpair`) |
| Gedächtnis | `core/PairMemory.kt` | Funktionierender Weg (PIN + Socket) pro Adapter-MAC in den Einstellungen |
| Such-Registry | `core/PairRegistry.kt` | Name/Klasse/Bond der gefundenen Geräte für den Automaten |
| Status-Bildschirm | `core/PairStatus.kt` + `ui/SettingsActivity.kt` | Live-Zustand + letzte Fehlerursache in den OBD2-Einstellungen; „Alte Kopplung löschen“-Knopf |
| Log-Export | `ui/Export.kt` | Abschnitt „== OBD-Kopplung ==“ im Voll-Report (USB-Stick, ohne adb) |
| Verbindungsweg der Session | `core/ObdManager.kt` (`BtTransport`) | dieselbe Fallback-Reihenfolge + Gedächtnis + Zeitgrenze wie der Automat |
| Geräte-Test | `app/src/androidTest/.../BtPairDeviceTest.kt` | fährt den Automaten im App-Prozess gegen echte Geräte/Emulator |

Der Automat läuft **im Hintergrund-Thread**; die UI bekommt das Ergebnis als deutsche
Meldung mit nächster Handlung (`PairFailReason.de` + `.nextAction`). BLE- und WLAN-Varianten
sind unberührt: es gibt keinen BLE-OBD-Transport im Code, und `TcpTransport` wurde nicht
angetastet (der WLAN-Emulator `tools/elm_emu.py` testet ihn weiter).

## 3. Die acht Ursachen-Hypothesen – geprüft am 16.12.2026

Geprüft mit: Code-Lesung, Manifest/javap (`android-37.0`), Unit-Tests (FakeGateway),
Geräte-Test auf K30 (Android 15) und A059P (Android 17) gegen den PC-Emulator
(`tools/elm_bt_emu.py`), BlueZ-Beobachtung am Arch-PC. **Nichts davon ist ohne das Radio
endgültig belegbar** – die Reparatur deckt alle acht ab, die echten Belege stehen je Hypothese.

### 3.1 Berechtigungen Android 12+ – *abgedeckt, auf Testgeräten wirksam*

- **Manifest**: `BLUETOOTH_CONNECT` und `BLUETOOTH_SCAN` (mit `neverForLocation`) sind
  vorhanden, `targetSdk = 35`. Für Android < 12: `BLUETOOTH`/`BLUETOOTH_ADMIN` (maxSdk 30)
  plus `ACCESS_FINE_LOCATION`/`COARSE` für die Suche. Der alten Suche war damit der
  Berechtigungs-Weg nie kaputt – **aber der Kopplungs-Pfad prüfte sie nie selbst**.
- **Behoben**: der Automat fragt `missingPermissions()` zuerst und bricht mit eigener
  Meldung („Berechtigung fehlt …“) ab, **bevor** er koppelt (Unit-Test
  `missingPermissionAbortsBeforeAnyBonding`). Die App erklärt den manuellen Weg
  (Einstellungen → Apps → NeoKit → Berechtigungen), falls die Radio-ROM den Dialog
  nicht zeigt; der Berechtigungs-Dialog der App wird jetzt protokolliert
  (gewährt/verweigert – beantwortet „erschienen die Dialoge überhaupt?“).
- **Beleg am Gerät**: Geräte-Test auf K30 (SDK 35): nach `pm grant`
  `missing=[]`, Lauf durchgelaufen; ohne Grant bricht der Automat vor dem Bond ab.

### 3.2 PIN-Kopplung / „wrong code“ – *abgedeckt, App-Antwort belegt am Gerät*

- **Alt**: nur der System-Dialog. Pauls Befund (15.12.): der Android-Dialog zeigt
  „wrong code“ – die Adapter-Firmware beantwortet die SSP-Bestätigung nicht korrekt
  (bei ELM327-Klonen normal); der Dialog kann auf manchen ROMs auch ganz ausbleiben.
  Der alte Weg konnte dem System-Dialog nicht widersprechen.
- **Behoben**: PIN-Strategie `1234 → 0000 → 6789`, danach Eingabefeld für eine eigene PIN
  (Knopf „Eigene PIN eingeben“ bei `PIN_ALL_WRONG`). `AndroidBtPair` registriert einen
  `ACTION_PAIRING_REQUEST`-Receiver und **beantwortet die Anfrage in der App**:
  `setPin(kandidat)` bei PIN-Varianten, `setPairingConfirmation(true)` bei
  `PAIRING_VARIANT_PASSKEY_CONFIRMATION` – nur für Adressen, die NeoKit selbst koppelt.
  Reihenfolge und Treffer stehen im Kopplungs-Log.
- **Beleg am Gerät (K30)**: `PIN '1234' … direkt gesetzt`; der Receiver sprang an
  (`Kopplungsanfrage bei 74:13:EA:BD:CE:40 … Variant=2`); bei hängendem Bond wurde er
  nach der nächsten PIN gefragt (`0000`, `6789`); am Ende die eigene Meldung
  „Alle bekannten PINs … wurden abgelehnt“ (Unit-Test `allPinsWrongEndsInOwnMessage`;
  `firstPinRefusedSecondWorks` zeigt den Fall „PIN 1 abgelehnt, PIN 2 klappt“).

### 3.3 Suche läuft noch beim Koppeln/Verbinden – *behoben, bei jedem Versuch belegt*

- **Behoben**: der Automat ruft `cancelDiscovery()` vor `createBond()` und vor **jedem**
  Verbindungsaufbau (Automat + Gateway + `BtTransport`); Unit-Test
  `discoveryIsCancelledBeforeBonding` prüft die Reihenfolge.
- **Beleg am Gerät**: im Log steht vor jedem Verbindungsversuch
  `cancelDiscovery: Suche beendet`.

### 3.4 Verklemmter Bond-Zustand – *behoben, hängende Bonds am Gerät behandelt*

- **Behoben**: `waitBond` erkennt „koppelt seit > 10 s“ (`BondWait.STUCK`) und „zurück zu
  nicht gekoppelt“ (ablehnt); der Automat räumt dann mit `removeBond()` auf und beginnt
  mit der nächsten PIN. „Alte Kopplung löschen“ gibt es als Knopf in den Einstellungen
  (entfernt Bond + Gedächtnis + Registry + Status). Nach einem Fehlschlag räumt der
  Automat automatisch auf (Versuch 2+ bei `BONDING`).
- **Beleg am Gerät (K30)**: dreimal „Bond hängt seit 10 s – als hängend melden“,
  Aufrufversuch, PIN-Rotation. **Beleg (A059P)**: ein alter Bond vom 15.12.-Experiment
  wurde korrekt erkannt („Bereits gekoppelt – Kopplung übersprungen“) – genau der
  Verklemmtheits-Fall aus der Aufgabenstellung.
- **Randbefund**: `removeBond()` ist per Reflection auf Android 15 **und** 17 erreichbar
  (Geräte-Test: `public=JA`); während `BONDING` liefert es aber `false` – der Automat
  wartet deshalb und fragt die nächste PIN. Auf Pauls älterer Android-Version ist der
  Aufruf unproblematisch.

### 3.5 ROM-Eigenheiten des ESSGOO – *nicht ohne Radio belegbar, daher komplett abgedeckt*

- Eigener Bluetooth-Dienst, blockierter System-Dialog oder geteilter Chip – statt zu
  raten: die Reparatur ist bewusst **unabhängig vom System-Dialog** gebaut
  (App-Receiver, eigene PIN-Eingabe, eigene Meldungstexte, manueller Berechtigungs-Weg)
  und protokolliert jeden Schritt, damit der Log-Export (USB-Stick) die ROM-Antworten
  zeigt. Ob das Radio ein eigener Dienst hat, bleibt Pauls Test (Abschnitt 5).

### 3.6 Falscher Verbindungsweg – *behoben; auf dem Emulator alle drei Wege belegt*

- **Behoben**: `SECURE → INSECURE → CHANNEL1` (fester Kanal 1 per Reflection), mit
  Zeitgrenze pro Weg, Gedächtnis (der einmal funktionierende Weg zuerst) und vollem
  Exception-Log je Weg.
- **Beleg am Gerät**: gegen den PC-Emulator scheiterten alle drei Wege ab – der Emulator
  hat keinen SDP-Eintrag (dieses BlueZ 5.88 erlaubt keine lokale Registrierung:
  `/var/run/sdp` fehlt, L2CAP-PSM-1 antwortet nicht; `tools/elm_sdp_reg.c` ist für
  Systeme mit SDP-Server) **und** `createRfcommSocket(int)` ist auf Android 15+17 per
  Hidden-API blockiert (`NoSuchMethodException`, Geräte-Test). Der Automat ging damit
  sauber durch: drei Versuche, alle Wege im Log, am Ende „Der Socket zum Adapter ließ sich
  auf keinem der drei Wege öffnen“ (Unit-Tests `firstSocketPathFailsSecondWorks` etc.).
- **Für Pauls echten Adapter**: der adapter bewirbt sein SPP per SDP, der sichere Weg
  geht damit normal; Kanal 1 ist die Reserve für Klone – auf älteren Android-Versionen
  (Radio) funktioniert die Reflection vermutlich, am Radio zu bestätigen.

### 3.7 Threading und Zeitgrenzen – *behoben*

- **Behoben**: `connect()` startet in einem Watchdog-Thread mit Join-Timeout; läuft er
  ab, wird der Socket geschlossen (der blockierte `connect()` endet damit) und der nächste
  Weg probiert. Der gesamte Automat läuft außerhalb des UI-Threads; die Bond-Wartezeit
  pollt mit Zeitscheiben (250 ms) statt zu blockieren. Reihenfolge erzwungen durch den
  Automaten: Berechtigung > Suche beenden > Koppeln (PIN) > gekoppelt abwarten >
  Verbinden > Adapter prüfen.
- **Beleg am Gerät**: Log zeigt pro Versuch die Dauer (`nach 1885 ms`, `nach 2527 ms` …)
  und die Backoff-Wartezeiten (1 s / 2 s / 4 s).

### 3.8 Android 12+: SecurityException-Verschluckung – *behoben*

- **Alt**: `runCatching { createBond() }.getOrDefault(false)` und ähnliche Aufrufe warfen
  die Exception aus dem Fenster raus – auf Android 12+ (`SecurityException` bei fehlender
  `BLUETOOTH_CONNECT`) war das der Fall, der Nutzer sah nur „es passiert nichts“.
- **Behoben**: jeder Aufruf im Gateway loggt die **vollständige Exception-Kette**
  (`fullException`, bis zu 4 Ursachen); der Automat bricht vor dem Bond ab, wenn die
  Berechtigung fehlt (also kein `SecurityException`-Pfad mehr); Unit-Tests decken die
  Abbruch-Pfade. Der Geräte-Test lief über beide Geräte ohne verschluckte Fehler.

### 3.9 Adapter ohne Pairing (Nachtrag 0.6.7) – *behoben*

**Befund**: Paul meldete nach 0.6.6, dass die App *Car Scanner* mit demselben Stecker am Radio
verbindet, NeoKit aber nicht. Code-Lesung: `ObdManager.BtTransport` verlangt keinen Bond, aber
der Kopplungs-Automat brach nach gescheiterter PIN-Runde mit `continue` ab und hat **nie
verbunden**. Viele ELM327-Klone nehmen SPP-Verbindungen ohne Pairing an – genau so verbindet
Car Scanner.

**Fix**: Nach gescheiterter Kopplung werden alle Verbindungswege trotzdem versucht (der
„unsicher“-Weg `createInsecureRfcommSocketToServiceRecord` ist genau dafür da). Erfolg wird mit
PIN „?“ gemerkt; der nächste Lauf überspringt die PIN-Runde im ersten Versuch. Scheitert auch
die Verbindung, bleibt die Kopplungs-Ursache (z. B. PIN_ALL_WRONG → „Eigene PIN eingeben“)
erhalten. Unit-Tests 16–18. **Wichtig**: Car Scanner vorher ganz schließen – ein Adapter nimmt
nur eine Verbindung gleichzeitig an.

## 4. Echtgerät-Test 16.12.2026 – was belegt ist, was nicht

Geräte: **K30_EEA (Android 15)** und **A059P (Android 17)**, beide per WLAN-ADB am
Arch-PC; Gegenstelle: `tools/elm_bt_emu.py` (RFCOMM-Kanal 1, Alias „OBDII“, discoverable
on). Ablauf pro Gerät: APK + Test-APK manuell installiert, `pm grant` für
`BLUETOOTH_CONNECT`/`BLUETOOTH_SCAN`, dann `am instrument` (der Automat läuft im
App-Prozess – keine UI nötig; `connectedDebugAndroidTest` umgeht die kaputte
UiTestAutomationBridge des K30 damit implicit).

**Belegt (bei beiden Geräten):**

1. Suche findet den Adapter (`Suche gestartet: true`, ~0,6 s bis `Adapter gefunden=true`),
   Name „OBDII“ und Klasse laufen über die Registry in den Automaten.
2. Der Automat fährt die vollständige Kette: Berechtigungen → Suche beenden → Auswahl →
   `createBond()` → `setPin` direkt → Receiver antwortet auf die Kopplungsanfrage
   (`Variant=2`, protokolliert) → Bond-Beobachtung mit Zeitstempeln.
3. Hängende Bonds werden erkannt (10 s), aufgeräumt versucht, mit der nächsten PIN
   weitergemacht; nach allen Versuchen die eigene kategorisierte Meldung
   (`PIN_ALL_WRONG` bzw. `CONNECT_FAILED`) – kein Crash, keine verschluckte Exception.
4. Vor jedem Verbindungsversuch `cancelDiscovery()`; pro Weg die Dauer und die
   vollständige Exception im Log; Backoff 1 s/2 s/4 s sichtbar.
5. Ein bereits gekoppelter Adapter wird nicht doppelt gekoppelt („Bereits gekoppelt –
   Kopplung übersprungen“); ein unbekannter Adapter am Auswahl-Schritt → `DEVICE_GONE`
   mit eigener Meldung.
6. Reflection-Befund: `removeBond()` auf Android 15+17 erreichbar,
   `createRfcommSocket(int)` auf beiden **blockiert** (Hidden-API) – der Kanal-1-Weg
   ist auf modernen Versionen tot, auf älteren (Pauls Radio) vermutlich verfügbar.

**Nicht belegbar mit diesem Setup (steht im Pre-Release-Text):**

- Das **Koppeln completes** gegen einen echten Adapter: der PC-Emulator hat keinen
  BlueZ-Agent – der Bond bleibt deshalb „koppelt“ hängen. Ein echter ELM327-Adapter
  beantwortet die SSP-Prüfung selbst – dort läuft der Bond durch.
- Der **erfolgreiche SPP-Socket**: der Emulator hat keinen SDP-Eintrag (dieses BlueZ
  erlaubt keine lokale Registrierung), der sichere Weg kann am Emulator daher nie
  gelingen. Pauls Adapter bewirbt sein SPP per SDP.
- **Kanal 1 auf Pauls Radio** (Android 9/12, unbestätigt): dort muss die Reflection
  laufen – mit dem Geräte-Test (`channelOneReflection`) messbar, sobald das Radio
  an den Test-PC kommt oder Paul den Test in der App fährt.
- Die **ESSGOO-ROM-Eigenheiten** (H1-Dialog, H5-Dienst): erst mit dem Radio-Test
  (Abschnitt 5) aussagekräftig.

**Reproduzieren:** `tools/elm_bt_emu.py 1` am PC starten, `printf "discoverable on\nexit\n" | bluetoothctl`,
auf dem Gerät `pm grant app.neokit android.permission.BLUETOOTH_CONNECT` (+ `_SCAN`),
APK + Test-APK installieren, dann `adb shell am instrument -w -e class
app.neokit.obd.BtPairDeviceTest app.neokit.test/androidx.test.runner.AndroidJUnitRunner`.

## 5. Was Paul am Radio tun muss (Bestätigung des Pre-Release)

1. Release-APK (v0.6.7) installieren (gleicher Signaturschlüssel wie bisher → Update
   funktioniert; Datei im GitHub-Release v0.6.7, Prüfsumme in der Release-Datei).
2. Zündung an, Adapter in den OBD-Stecker, Bluetooth am Radio an.
3. NeoKit → Einstellungen → OBD2: „Bluetooth“ wählen → **„Adapter suchen und koppeln …“**.
   Erscheint der Berechtigungs-Dialog nicht: Einstellungen → Apps → NeoKit →
   Berechtigungen → Bluetooth-Berechtigung manuell erlauben (steht auch in der App).
4. „OBDII“/„V-LINK“/„Vgate“-Eintrag antippen. Der Automat koppelt jetzt in der App
   (PIN 1234/0000/6789 automatisch, danach „Eigene PIN eingeben“-Knopf) und verbindet
   mit Fallback-Wegen; der Status steht unter „Kopplungs-Status“ in den OBD2-Einstellungen.
5. Schlägt die Kopplung fehl: **„Alte Kopplung löschen“** (entfernt Bond + Gedächtnis;
   geht auch ohne Adapter-Auswahl und auf Radios ohne System-Bluetooth-Menü – die App
   bietet dann alle gekoppelten Geräte zum Löschen an) und erneut versuchen – bei
   „wrong code“-Dialogen ist der neue App-Weg genau dafür da.
6. Log-Export: Einstellungen → „Voll-Report exportieren“ auf den USB-Stick; der
   Abschnitt „== OBD-Kopplung ==“ enthält Zustand + alle `obdpair`-Zeilen (keine
   Fahrzeugdaten). Mit dem Report kann ich die Ursache am Radio endgültig belegen und
   den Release hochstufen.

## 6. BlueZ-Befund des Test-PCs (für künftige Emulator-Arbeiten)

- `bluetoothctl list`: Controller `74:13:EA:BD:CE:40` (cachyos-x8664), bluez 5.88,
  `bluetoothd` läuft, D-Bus-Socket vorhanden.
- **Keine lokale SDP-Registrierung möglich**: libbluetooths `sdp_connect(BDADDR_ANY,
  BDADDR_LOCAL)` läuft über den Unix-Socket `/var/run/sdp` (im Quelentext von bluez
  master belegt) – der fehlt; ein L2CAP-Connect auf die eigene MAC an PSM 1 liefert
  `EHOSTDOWN`. `sdptool`/`hciconfig` sind nicht installiert. `tools/elm_sdp_reg.c`
  (registriert den SPP-Record wie `sdptool add_sp`) bleibt für Systeme mit SDP-Server
  nutzbar, compilation: `gcc -O2 -o tools/.cache/elm_sdp_reg tools/elm_sdp_reg.c -lbluetooth`.
- RFCOMM-Loopback auf demselben Adapter funktioniert nicht (`EHOSTDOWN` beim Connect
  auf die eigene MAC) – der Emulator wird deshalb immer gegen ein zweites Gerät getestet.
- `discoverable on` muss gesetzt sein, damit Android den Emulator findet
  (180 s Timeout; vor dem Test erneut setzen).


