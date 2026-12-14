# Handy-Brücke – Protokoll v1 (Phase 11b)

Gemeinsamer Code: `protocol/src/main/kotlin/app/neokit/bridge/` (Json, Messages, Link, Session, OpenMeteo).
Die Handy-App (`~/claude/handy-bruecke`) bekommt eine Kopie über `tools/sync-bridge.sh` – Änderungen nur hier.

## Transport
RFCOMM, eigene Service-UUID `6f6b2a10-5e1c-4c55-9a8e-6e656f6b6974`, Name „NeoKit-Bridge“.
Radio = Server (`listenUsingRfcommWithServiceRecord`, gesichert → nur gekoppelte Geräte, verschlüsselter Link), Handy = Client.

## Rahmen
`[4 Byte Länge, big endian][UTF-8 JSON]`, Länge 2 … 65 536. Unmögliche Länge → Verbindung wird neu aufgebaut.
Kaputtes JSON in gültigem Rahmen → Nachricht verworfen, Verbindung bleibt.

## Nachricht
```json
{"v":1, "t":"weather", "ts":1797278400000, "d":{ … }}
```
`v` Protokollversion, `t` Typ, `ts` Zeitstempel (ms, Absender-Uhr), `d` Nutzdaten.
Unbekannte Typen werden ignoriert (neue Funktionen brechen ältere Apps nicht).

**JSON statt CBOR:** Nachrichten sind klein und selten (≤ 1 KB, Minuten-Takt), JSON ist im Log und beim Testen lesbar und braucht keine Bibliothek (eigener 120-Zeilen-Parser mit Tiefen- und Längengrenze). CBOR würde einige Bytes sparen, aber eine Abhängigkeit oder deutlich mehr eigenen Code kosten.

| Typ | Richtung | Inhalt |
|---|---|---|
| hello | beide | ver, id (zufällige Geräte-ID), name, nonce (16 Byte) |
| pair | Handy→Radio | proof = HMAC(Code, "pair", Nonces) |
| pair_ok | Radio→Handy | secret (32 Byte, neu), proof = HMAC(Code, "ok", Nonces) |
| auth | beide | mac = HMAC(Geheimnis, "P"/"R", Nonces) |
| heartbeat | beide | – (alle 15 s, wenn sonst nichts gesendet wurde) |
| ping / pong | beide | sent (für RTT) |
| position | Radio→Handy | lat, lon auf 0,01° gerundet (≈ 1 km) |
| weather | Handy→Radio | at, temp, code (WMO), wind, day, src, hours[t,temp,code,rain] |
| phone_status | Handy→Radio | battery, charging, net, android, app |
| error | beide | msg |

## Sicherheit
- Nur gekoppelte Bluetooth-Geräte (gesicherter RFCOMM-Kanal); das Radio nimmt danach nur noch das erste erfolgreich gekoppelte Handy (MAC) an.
- Erste Verbindung: Radio zeigt einen 6-stelligen Code, das Handy beweist ihn per HMAC über beide Zufalls-Nonces (der Code selbst geht nie über die Leitung). 3 falsche Versuche → neuer Code.
- Danach bestätigt jede Sitzung beide Seiten mit dem gemeinsamen 32-Byte-Geheimnis (HMAC-SHA256 über frische Nonces → keine Wiederholung alter Anmeldungen).
- Geheimnis auf beiden Seiten mit einem AES-Schlüssel aus dem Android-Keystore verschlüsselt gespeichert.
- Logs enthalten keine Positionen, Codes oder Geheimnisse (Handy-Log maskiert zusätzlich alles, was wie eine Koordinate aussieht).

## Zustände
`HELLO → (PAIRING | AUTH) → READY → CLOSED`. Zeitgrenzen: Anmeldung 20 s, Kopplung 5 min (Code eintippen), READY ohne Nachricht 45 s → getrennt.
Neu verbinden mit Wartezeit 1, 2, 4 … 30 s; beim Handy zusätzlich Pause, solange das System das Radio als „außer Reichweite“ meldet.

## Tests
`protocol/src/test/kotlin/app/neokit/bridge/BridgeTest.kt`: JSON (Rundweg, Müll), Rahmen (geteilt, kaputt, zu lang), Wetter, Kopplung + Wiederverbindung, falscher Code und neuer Code nach 3 Fehlern, gefälschte Sitzung, Versionskonflikt, Heartbeat/Zeitüberschreitung/Ping, Backoff, echte Open-Meteo-Antwort, zwei Sitzungen über Pipes.
