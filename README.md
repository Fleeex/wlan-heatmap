# WLAN Heatmap

Android-App, die eine **WLAN-Heatmap** deiner Wohnung oder deines Hauses erstellt. Der **Grundriss wird automatisch** aus Kamerabild und Bewegungssensoren (Gyroskop/Beschleunigungssensor) erfasst – du musst nichts zeichnen oder vermessen.

> Status: frühes Gerüst (v0.1). Die Architektur steht, der Code ist noch nicht auf einem echten Gerät getestet.

## So funktioniert es

1. **Tracking:** [ARCore](https://developers.google.com/ar) kombiniert Kamerabild und IMU (Gyroskop + Beschleunigung) zu einer Positions- und Orientierungsschätzung des Handys in Metern.
2. **Grundriss:**
   - Alle Messungen fließen in **eine kumulierte Wanddichte** (`plan/WallEvidence.kt`): Tiefenpunkte in Wandhöhe (0,8–2,2 m) und die Kanten Boden↔Wand bzw. Decke↔Wand aus dem KI-Modell erhöhen die Wandwahrscheinlichkeit ihrer Zelle; Strahlen, die ungehindert hindurchgehen (Kamera → Treffer), senken sie wieder (Geister, Möbelfehler).
   - Aus der geglätteten Dichte (`plan/WallDensityExtractor.kt`) holt eine Hough-Transformation die stärksten Kämme; jede Wand wird per gewichteter Ausgleichsgerade **auf das Dichtemaximum** gelegt, ihre Länge ergibt sich aus dem Bereich, in dem die Dichte hoch bleibt.
   - Danach **Rechtwinkel-Glättung**, **Zusammenführen** doppelter Wände und **Ecken schließen** (`plan/FloorPlanBuilder.kt`). Ohne Messungen dienen die erkannten ARCore-Wandebenen als Ersatz (`ar/WallExtractor.kt`).
   - Das KI-Modell (SegFormer-B0 auf ADE20K, ONNX Runtime, `nn/`) erkennt Wand, Boden, Decke und Möbel; verdeckte Wandfüße erzeugen keine Punkte, Tiefenpunkte auf Möbeln werden verworfen.
   - **Rohdaten-Export:** „Speichern“ schreibt die Wandbeweise (Treffer/freier Raum je Zelle) mit in die JSON-Datei, damit Gewichte und Schwellen offline abgestimmt werden können.
   - **Manuell nachhelfen:** Fadenkreuz auf eine **Boden- oder Deckenecke** richten (Umschalter) → „Ecke setzen“ → am Ende „Abschließen“. Der Strahl durch das Fadenkreuz wird mit der Boden- bzw. Deckenebene geschnitten; die Deckenhöhe wird automatisch erkannt oder über „Deckenhöhe“ (auf die Decke zeigen) gemessen. Die Ecken werden zu einem rechtwinkligen Raum geglättet.
3. **Messung:** Alle 0,5 m Bewegung wird RSSI (dBm) und Linkgeschwindigkeit des verbundenen WLANs gespeichert (`wifi/WifiSampler.kt`).
4. **Heatmap:** Die Messpunkte werden per Inverse-Distance-Weighting interpoliert und rot → gelb → grün über den Grundriss gelegt (`heatmap/Heatmap.kt`).
5. **Export:** Scan als JSON speichern (Messpunkte + Wände).

## Bedienung

1. App starten, Kamera- und Standortberechtigung erteilen (Android verlangt Standort für WLAN-Infos).
2. Tab **Scan**: Handy aufrecht halten, langsam durch alle Räume gehen und dabei die Wände filmen.
3. Tab **Heatmap**: Ergebnis ansehen. Dunkle Linien = Wände, weiße Punkte = Messpunkte, blauer Punkt = eigene Position. Mit zwei Fingern zoomen/verschieben, Antippen zeigt den geschätzten dBm-Wert an der Stelle. Farblegende oben rechts, Maßstab unten links.
4. **Speichern & teilen**: legt den Scan als JSON ab (inkl. Rohdaten der Wanderkennung) und öffnet das Teilen-Menü.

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
