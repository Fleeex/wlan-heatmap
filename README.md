# Gebäudeplan (Repo: wlan-heatmap)

Android-App, die **Gebäudepläne automatisch erstellt**: Wohnung oder Haus mit dem Handy abgehen, die App erfasst Wände, Räume, Türen und Fenster aus Kamera, Tiefensensor, Bewegungssensoren und einem KI-Modell. Die **WLAN-Signalstärke** wird nebenbei gemessen und kann als Heatmap-Ebene über den Plan gelegt werden.

> Status: Testphase. Läuft auf ARCore-Geräten, Algorithmen werden an echten Scans abgestimmt.

## Funktionen

- **Projekte & Etagen:** mehrere Projekte (Gebäude), je Projekt beliebig viele Etagen; alles wird automatisch gespeichert.
- **Räume:** Boden- oder Deckenecken anpeilen → „Raum fertig“. Ecken werden an die gemessene Wanddichte angepasst, falsch gesetzte Ecken entfernt, rechte Winkel und 45°-Wände ausgerichtet, schräge Wände bleiben schräg. Räume lassen sich benennen.
- **Automatische Wände:** aus Tiefenbild und KI-Kanten (Wanddichte, Hough-Transformation, Kamm-Test).
- **Türen & Fenster:** automatisch, wenn die KI sie im Bild erkennt und der Tiefensensor sie auf einer Wand verortet; oder von Hand (beide Seiten am Boden anpeilen).
- **Maße & Flächen:** Wandlängen, Raumfläche, Umfang, Gesamtfläche, Öffnungsbreiten.
- **Weiterscannen:** Beim erneuten Öffnen einer Etage richtet sich die neue AR-Sitzung automatisch am gespeicherten Plan aus (Abgleich der Wanddichte). Bei symmetrischen Räumen schlägt die App Lösungen vor („Passt“ / „Anderer“).
- **Export:** PDF (A4, Normmaßstab 1:20 … 1:1000 mit Schriftfeld), PNG, DXF (CAD, Ebenen WAENDE/TUEREN/FENSTER/MASSE/RAEUME, Meter), SVG; optional mit WLAN-Heatmap.
- **WLAN-Ebene:** Signalstärke je Position, Heatmap mit Legende, Antippen zeigt dBm.

## Bedienung

1. Oben Projekt und Etage wählen (Tipp auf den Projektnamen öffnet die Projektliste).
2. Tab **Scannen**: Werkzeug wählen (Bodenecke, Deckenecke, Tür, Fenster), Fadenkreuz ausrichten, „Setzen“. Zwischendurch an den Wänden entlanggehen, damit die automatische Erkennung Daten sammelt.
3. Tab **Plan**: Ebenen ein-/ausblenden, Räume antippen (umbenennen, löschen), „Export“.

## Updates

Die App prüft beim Start das GitHub-Release `latest` und zeigt oben ein Banner, wenn ein neuerer Build vorliegt (Button „Update suchen“ für manuelle Prüfung). „Laden“ → „Installieren“ startet die normale Android-Installation über die bestehende App. Beim ersten Mal muss Android erlauben, dass diese App Apps installieren darf.

Technik: Die CI vergibt `versionCode = GITHUB_RUN_NUMBER` und schreibt `build=<Nummer>` in die Release-Notiz; alle Builds sind mit `app/wlanheatmap.keystore` signiert, nur dann akzeptiert Android ein Update über die vorhandene Installation. Für eine echte Veröffentlichung sollte der Keystore stattdessen als GitHub-Secret hinterlegt werden.

## Voraussetzungen

- Android 8.0+ (minSdk 26), Gerät mit [ARCore-Unterstützung](https://developers.google.com/ar/devices)
- Android Studio (aktuelle Version), JDK 17

## KI-Modell

Das Modell (`segformer_ade_b0.onnx`, ~15 MB) liegt nicht im Repo, sondern wird per `scripts/fetch_model.sh` geladen (die CI macht das automatisch). Ohne Modell läuft die App weiter, nur ohne KI-Erkennung. Quelle: [Xenova/segformer-b0-finetuned-ade-512-512](https://huggingface.co/Xenova/segformer-b0-finetuned-ade-512-512), abgeleitet von NVIDIAs SegFormer – dessen Lizenz erlaubt nach meinem Kenntnisstand nur nicht-kommerzielle Nutzung; vor einer Veröffentlichung prüfen.

## Bauen

Den Gradle-Wrapper legt Android Studio beim ersten Öffnen an (oder `gradle wrapper --gradle-version 8.9`).

```bash
gradle testDebugUnitTest
gradle assembleDebug
```

## Projektstruktur

```
app/src/main/java/app/wlanheatmap/
├── MainActivity.kt        Compose-UI, Tabs, Berechtigungen
├── ScanViewModel.kt       Sampling-Logik, State, JSON-Export
├── ar/                    ARCore-Session, Kamerahintergrund (OpenGL), Wand-Extraktion
├── wifi/                  RSSI/Linkspeed auslesen
├── heatmap/               Interpolation + Farbskala (reine Kotlin-Logik, unit-getestet)
├── model/                 Datenklassen
└── ui/                    ScanScreen, HeatmapScreen
```

## Bekannte Grenzen / Roadmap

- [ ] Wandfragmente zu geschlossenen Räumen zusammenführen (Linien-Snapping, Rechtwinkligkeit)
- [ ] ARCore Depth API für genauere Wände nutzen
- [ ] Mehrere Etagen, mehrere Scans speichern und vergleichen
- [ ] Gerätegeschwindigkeit messen (iperf/Download-Test) statt nur RSSI
- [ ] Heatmap als PNG/PDF exportieren
- [ ] Driftkorrektur bei langen Scans (Loop Closure)

Hinweis: Glatte weiße Wände haben wenig Textur; ARCore erkennt sie dann schlecht. Gutes Licht und ein paar Möbel/Bilder im Blickfeld helfen.

## Lizenz

MIT
