# Handy-Brücke – Transport-Machbarkeit (Phase 11a)

Stand 14.12.2026. Messwerte, die noch fehlen, sind als **offen** markiert.

## Reihenfolge und Ergebnis

### 1. RFCOMM mit eigener UUID (gewählt)
- Radio = Server (`listenUsingRfcommWithServiceRecord`, gesichert, nur gekoppelte Geräte), Handy = Client.
- Begründung für diese Rollen: Das Radio ist immer an, wenn das Auto läuft, und kennt „sein“ Handy; das Handy verbindet sich aktiv, sobald es das Radio in Reichweite meldet. Ein RFCOMM-Server braucht keine Werbung/Scans, die Kopplung gibt Verschlüsselung und Geräte-Vertrauen dazu.
- Die Test-Oberfläche ist in beide Apps eingebaut statt in getrennte Mini-Apps (gleicher Code wie im Betrieb, weniger doppelte Pflege):
  - Handy: App „Radio-Brücke“ › Transport-Test (20× Ping, Trennen + neu, Zähler, Uhrzeit fürs Foto),
  - Radio: Diagnose › Startbildschirm › „Brücke Test“ und „Bluetooth“.
- Messung K30 (Server, Android 15) ↔ Nothing Phone (3a) Pro (Client, Android 17), 14.12.2026 21:26–21:37, ca. 1 m Abstand:
  - Erstverbindung mit Kopplungs-Code: RFCOMM steht nach < 1 s, READY nach Code-Eingabe (17,8 s inkl. Tippen).
  - RTT (20 Pings, JSON-Rahmen): min 36 / Ø 115 / max 203 ms.
  - Wiederverbindung nach absichtlichem Trennen: 1 177 ms bis READY (gespeichertes Geheimnis, kein Code).
  - 10-min-Heartbeat: 10:38 min ohne Abbruch, 21 Heartbeats, größte Lücke 15 s, Verkehr ≈ 4 KB je Richtung.
  - Testdaten (Wetter) kamen am Tablet an und standen im Widget („Handy (Testdaten)“).
  - Akku am Handy: in 10 min nicht messbar (batterystats ordnet zu grob zu) – **offen**, längerer Lauf nötig.
- Am Radio: **offen**. Größtes Risiko: Viele Android-Radios haben ein eigenes Bluetooth-Modul für Freisprechen/Musik, das nicht über den Android-Bluetooth-Stack läuft. Dann fehlt ein nutzbarer `BluetoothAdapter`, und RFCOMM ist am Radio unmöglich. Die Diagnose-Zeile „Bluetooth“ zeigt das direkt an („kein BluetoothAdapter …“).

### 2. BLE GATT (nicht gebaut, Begründung)
- Wird nur nötig, wenn RFCOMM am Radio scheitert, der Android-Stack aber BLE kann.
- Rolle: **Handy = GATT-Server (Peripheral), Radio = GATT-Client (Central)**. Ältere Radio-SoCs (MT8163, Android 9) können oft nicht werben (`isMultipleAdvertisementSupported = false`, in der Diagnose sichtbar), Handys können es seit Android 5 fast immer. Das Radio scannt nur, solange die Brücke aktiv ist.
- Daten passen: Wetter ≈ 600 Byte JSON, mit MTU 185 in 4 Paketen.
- Nachteil: eigene Kopplung über BLE-Bonding, langsamer Verbindungsaufbau, mehr Code (Fragmentierung). Darum erst bauen, wenn der Radio-Test es verlangt.

### 3. Reiner Cache-Fallback (vorhanden)
- Das Radio zeigt immer den letzten Wetter-Stand mit Alter („vor 40 Min“, ab 90 Min „veraltet“) und „keine Verbindung zum Handy“.
- Hat das Radio selbst Internet (z. B. Hotspot), holt es das Wetter direkt von Open-Meteo (Einstellungen › Wetter).

### Weitere Wege (nur beschrieben, nicht gebaut)
- **SIM im Radio / LTE-Stick**: Radio hat dann selbst Internet → direkter Abruf schon eingebaut. Kosten: Datentarif.
- **Handy-Hotspot / Auto-WLAN-Router**: Radio im WLAN des Handys → ebenfalls direkter Abruf. Achtung: Der CPC200-Dongle nutzt das WLAN des Handys bereits für Wireless Android Auto; ein Hotspot gleichzeitig ist auf vielen Handys nicht möglich.
- **Über den Dongle**: Der CPC200 hat keinen dokumentierten Datenkanal für fremde Apps – verworfen.

## Auto-Start am Handy (CompanionDeviceManager)
- Nothing Phone (3a) Pro, Android 17 (API 37): Funktion „Begleitgerät“ vorhanden (Feature `companion_device_setup`) – Test mit dem Radio **offen**.
- Android 12+: Radio als Begleitgerät registrieren → System meldet „in Reichweite“ → App darf den Vordergrund-Dienst aus dem Hintergrund starten.
- Android 8–11: Start nach Neustart und bei Bluetooth-Verbindung zum Radio (`ACL_CONNECTED`).
- Akku-Optimierung muss für die App aus sein (Knopf in der App).

## Fehlschläge / Beobachtungen
- Erste Handy-Screenshots: Inhalt lag unter der Statusleiste (edge-to-edge ab target 35) → behoben.
- Bluetooth-Tethering (Android-eigenes Internet über BT): am Radio schaltet sich „Internetzugriff“ wieder aus, wenn am Handy das BT-Tethering nicht an ist (am Handy war es beim Versuch aus). Ob der Radio-Stack PAN kann: **offen**. Deshalb zusätzlich Internet über die Brücke (Phase 11+).
