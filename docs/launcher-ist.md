# Launcher – Ist-Stand vor Phase 9 (12.12.2026, Commit 1422f30)

Gelesen: `ui/MainActivity.kt`, `ui/LauncherPages.kt`, `ui/Playful.kt`, `ui/Glass.kt`, `core/AppCatalog.kt`,
`core/GpsMeter.kt`, `core/Settings.kt`, `input/KeyRouter.kt`. Radio laut Diagnose-Export im Projektordner
(`docs/diagnose/neokit-diagnose-20261212-211255_021325.txt`): MT8163, 4 Kerne 1,5 GHz, 4 GB, **API 28** (ROM meldet „13“),
nur 32-Bit (armeabi-v7a), 1280×720 @160 dpi, Statusleiste oben 60 px, Decoder `OMX.MTK.VIDEO.DECODER.AVC`.

## Aufbau
- **Eine Activity** (`MainActivity`, singleTask, optional Startbildschirm über `HomeAlias`). Wurzel ist
  `SwipeFrame` (FrameLayout). Darin übereinander: `videoFrame` mit `SurfaceView` (Android Auto), `overlay`
  (Glas-Statusfeld/Menü), `handle` (Griff links, 28×96 dp), die Seiten-Views, `dockSlot` (Leiste unten).
- **Vier Seiten**, Index 0–3: 0 = Auto (das Video selbst, keine eigene View), 1 = Klang, 2 = Apps, 3 = Tacho.
  Seiten 1–3 baut `LauncherPages` (`sound()`, `apps()`, `speedometer()`), lazy in `pageView(i)`; sie bleiben im
  Baum und werden nach dem Wechsel `GONE`. Die Reihenfolge ist also Auto → Klang → Apps → Tacho (Paul beschreibt
  „App-Liste, DSP+Tacho, Android Auto“ – DSP und Tacho sind heute zwei getrennte Seiten).
- **Wechsel** `showPage(i)`: neue Seite blendet ein (Alpha 0,4→1 + Verschiebung, oder Alpha+Skalierung vom/zum
  Bild), alte blendet aus (200 ms) und wird `GONE`. Keine Hardware-Layer während der Animation.
- **Wischen**: `SwipeFrame` fängt waagrechte Züge > 28 dp ab, löst bei > 56 dp aus. Nur wenn `page != 0` oder
  Menü offen oder kein Bild läuft. **Über laufendem AA kein Wischen**; dort nur der Griff links (Tipp öffnet das
  Glas-Menü mit Knöpfen Klang/Apps/Tacho) oder die Zurück-Taste (öffnet das Menü). Leiste ist dann ausgeblendet.
- **Leiste** (`LauncherPages.Dock`): 4 Symbole + Zahnrad, farbiger Fleck gleitet (240 ms). Sichtbar außer über
  laufendem Bild.

## Android Auto auf der Seite
- `SurfaceView` wird nie versteckt, nur überdeckt → Decoder, Verbindung und Ton laufen beim Seitenwechsel weiter
  (Fläche bleibt angebunden). Beim Verlassen der Activity (andere App) wird die Fläche zerstört; der Dienst
  dekodiert in eine unsichtbare Ersatzfläche weiter und fordert beim Zurückkommen ein Keyframe an.
- `layoutVideo()`: Profilgröße (angefragt) + gelieferter Rahmen → `VideoFit` (Ausschnitt), Fläche = Wurzel minus
  Profil-Ränder. Leiste/Griff ändern die Fläche nicht (überdecken nur). Ist die Statusleiste sichtbar
  (`immersive` aus), ist die Wurzel kleiner als das Profil → Bild wird verkleinert; das wird nirgends angezeigt.
- Statusfeld (`overlay`) bei jedem Zustand ≠ Streaming: Zustandstext (`LinkService.stateText`), Handy, Dongle,
  Verbindungsart, letzter Fehler bei Backoff. Keine Schrittanzeige.
- Touch auf dem Bild geht ungefiltert an den Dongle (`onVideoTouch`).

## Klang / DSP
- Karte „DSP“ auf der Klang-Seite: öffnet die DSP-App normal im Vordergrund (`AppCatalog.open`). Paket:
  Einstellung `dspPackage` (Langdruck → Auswahl), sonst `com.tw.eq`, `com.ts.set.dsp`, `com.android.dsp`, sonst
  Name. Kein Rückweg außer der System-Home-Taste; die Seite nach der Rückkehr ist die zuletzt offene.
- Lautstärke (STREAM_MUSIC), Musiktasten (Media-Keys), Knöpfe zu Einstellungen.

## Tacho
- `GaugeView` (eine View, Canvas): Bogen 270°, Striche alle 20 km/h, Nadel, Zahl. Zeichnet nur bei geänderter
  Zahl neu (Aufruf 1×/s aus `tick()`). Farbe des Bogens wird nur beim ersten Aufruf gesetzt. Nur ein Design.
- Quelle `GpsMeter`: System-GPS, 500 ms, Strecke/Durchschnitt/Höchst; läuft nur bei sichtbarem Startbildschirm.

## App-Liste
- `AppCatalog.launchable()` synchron im UI-Thread bei jedem Aufbau; Symbole per `loadIcon` (Drawable-Cache im
  Speicher, keine Zielgröße, kein Plattencache). Raster aus LinearLayouts in einer ScrollView.
- Favoriten: Langdruck schaltet an/aus, Reihenfolge = Reihenfolge des Hinzufügens, nicht sortierbar.
- Kein Ausblenden. Keine Reaktion auf Installieren/Deinstallieren (nur beim nächsten Neuaufbau).
- `GlassIconView`: Glas-Kachel je Symbol, erzeugt bei jedem Zeichnen neue Farbverläufe.

## Kosten / Auffälligkeiten
- `rebuildLauncher()` baut alle Seiten neu bei **jedem** `onStart` (also nach jeder Rückkehr aus einer App) und bei
  Tag/Nacht – inkl. App-Liste und Symbole, im UI-Thread.
- Wandernde Farbkleckse laufen bei Effektstufe „reduziert“ (Radio: „Automatisch“ → reduziert) als Dauer-Animation
  → die sichtbare Seite wird jedes Bild neu gezeichnet. Unschärfe (Blur) nur bei „voll“ ab API 31 – passt.
- Keine Messung von Bildzeiten beim Seitenwechsel; Startzeit nur als Zeitmarke `ACTIVITY_VISIBLE`.
- Tasten: `KeyRouter` kennt App-Aktionen Tag/Nacht und „NeoKit-Menü“, kein Seitenwechsel.
