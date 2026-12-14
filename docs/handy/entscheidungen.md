# Entscheidungen – Handy-App

- **Ordner**: zuerst eigenes Repo `~/claude/handy-bruecke`; auf Pauls Wunsch (14.12.) ins NeoKit-Repo als Modul `handy/` verschoben, damit App und APK nicht verloren gehen.
- **Keine AndroidX/Bibliotheken**: wie im Radio-Projekt; Oberfläche aus einfachen Views, JSON mit eigenem Parser.
- **Gemeinsamer Code**: Modul `:protocol` (vorher Kopie per Skript, entfällt mit dem gemeinsamen Repo).
- **targetSdk 37**: aktuelle Plattform (Pauls Handy läuft mit Android 17 / API 37).
- **Vordergrund-Dienst Typ `connectedDevice`**: hält die Bluetooth-Verbindung; Benachrichtigung zeigt den Zustand.
- **Auto-Start**: CompanionDeviceManager (Android 12+: Anwesenheit des Radios beobachten, darf Dienst aus dem Hintergrund starten; ab Android 16 über `ObservingDevicePresenceRequest`). Fallback: Neustart und `ACL_CONNECTED` zum gewählten Radio.
- **Akku**: solange das System „Radio außer Reichweite“ meldet, wird nur alle 5 min versucht; sonst 1…30 s Wartezeit. Wetter nur bei verbundenem Radio: neue Position, alle 20 min oder nach > 10 km.
- **Position**: Standard ist die grobe Position vom Radio (≈ 1 km). Der eigene Handy-Standort (grob, letzter bekannter) nur, wenn Paul den Schalter einschaltet.
- **Open-Meteo**: Bedingungen am 14.12.2026 geprüft (open-meteo.com/en/terms, /licence): frei für private, nicht-kommerzielle Apps ohne Werbung/Abo; < 600/min, 5 000/h, 10 000/Tag; Daten CC BY 4.0 mit Hinweis „Open-Meteo.com“ neben den Daten (App-Fuß und Radio-Widget).
- **Geheimnis**: mit AES-Schlüssel aus dem Android-Keystore verschlüsselt; `allowBackup=false`.
- **Nicht gebaut** (laut Vorgabe): Benachrichtigungen, Kalender, Musik. Erweiterbar über neue Nachrichtentypen; unbekannte Typen werden ignoriert.
