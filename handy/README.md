# Radio-Brücke (Handy-App zu NeoKit)

Private Android-App für Pauls Handy. Verbindet sich per Bluetooth (RFCOMM) mit NeoKit auf dem Radio
und liefert Wetter (Open-Meteo) und Handy-Status. Gegenstück: `~/claude/autokit-neu` (Radio-App).

- Pfad: Die Vorgabe nannte `~/projects/handy-bruecke` (eigenes Repo). Auf Pauls Wunsch liegt die App im selben
  Repo wie NeoKit, als Modul `handy/` in `~/claude/autokit-neu` (gehört zusammen, geht nicht verloren).
- Protokoll: `docs/bruecke-protokoll.md`, Machbarkeit: `docs/transport.md`, Entscheidungen/Fortschritt: `docs/handy/`.
- Protokoll-Code kommt direkt aus dem Modul `:protocol` (gleiche Dateien wie das Radio, keine Kopie); Tests dort.
- Bauen: `./gradlew --offline :handy:assembleDebug` (minSdk 26, targetSdk/compileSdk 37).

## Einrichtung (Paul)
1. Radio und Handy in den Android-Bluetooth-Einstellungen koppeln.
2. Radio: Einstellungen › Handy-Brücke › „Brücke aktiv“.
3. Handy: App öffnen, Berechtigungen erlauben, „Radio wählen“.
4. Code vom Radio in der Handy-App eingeben (nur beim ersten Mal).
5. „Radio als Begleitgerät registrieren“ (automatischer Start) und „Akku-Optimierung ausschalten“.

Wetterdaten: Open-Meteo.com, CC BY 4.0 (kostenlos für private, nicht-kommerzielle Nutzung, < 10 000 Abrufe/Tag).
