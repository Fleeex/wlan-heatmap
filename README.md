# WLAN Heatmap

Android-App, die eine **WLAN-Heatmap** deiner Wohnung oder deines Hauses erstellt. Der **Grundriss wird automatisch** aus Kamerabild und Bewegungssensoren (Gyroskop/Beschleunigungssensor) erfasst – du musst nichts zeichnen oder vermessen.

> Status: frühes Gerüst (v0.1). Die Architektur steht, der Code ist noch nicht auf einem echten Gerät getestet.

## So funktioniert es

1. **Tracking:** [ARCore](https://developers.google.com/ar) kombiniert Kamerabild und IMU (Gyroskop + Beschleunigung) zu einer Positions- und Orientierungsschätzung des Handys in Metern.
2. **Grundriss:**
   - Mit **ARCore Depth** (wenn das Gerät es kann) werden Tiefenpunkte in Wandhöhe (0,8–2,2 m über dem Boden) in eine Draufsicht-Karte eingetragen (`ar/DepthCollector.kt`, `plan/OccupancyGrid.kt`).
   - Darauf läuft eine RANSAC-Linienerkennung, danach **Rechtwinkel-Glättung** (Hauptachsen des Gebäudes), **Zusammenführen** doppelter/kollinearer Wände und **Ecken schließen** (`plan/FloorPlanBuilder.kt`).
   - Ohne Tiefensensor dienen die erkannten vertikalen ARCore-Ebenen als Ersatz (`ar/WallExtractor.kt`).
   - **Manuell nachhelfen:** Fadenkreuz auf eine Wandecke richten → „Ecke setzen“ → am Ende „Abschließen“. Die Ecken werden zu einem rechtwinkligen Raum geglättet.
3. **Messung:** Alle 0,5 m Bewegung wird RSSI (dBm) und Linkgeschwindigkeit des verbundenen WLANs gespeichert (`wifi/WifiSampler.kt`).
4. **Heatmap:** Die Messpunkte werden per Inverse-Distance-Weighting interpoliert und rot → gelb → grün über den Grundriss gelegt (`heatmap/Heatmap.kt`).
5. **Export:** Scan als JSON speichern (Messpunkte + Wände).

## Bedienung

1. App starten, Kamera- und Standortberechtigung erteilen (Android verlangt Standort für WLAN-Infos).
2. Tab **Scan**: Handy aufrecht halten, langsam durch alle Räume gehen und dabei die Wände filmen.
3. Tab **Heatmap**: Ergebnis ansehen. Dunkle Linien = Wände, weiße Punkte = Messpunkte.

## Updates

Die App prüft beim Start das GitHub-Release `latest` und zeigt oben ein Banner, wenn ein neuerer Build vorliegt (Button „Update suchen“ für manuelle Prüfung). „Laden“ → „Installieren“ startet die normale Android-Installation über die bestehende App. Beim ersten Mal muss Android erlauben, dass diese App Apps installieren darf.

Technik: Die CI vergibt `versionCode = GITHUB_RUN_NUMBER` und schreibt `build=<Nummer>` in die Release-Notiz; alle Builds sind mit `app/wlanheatmap.keystore` signiert, nur dann akzeptiert Android ein Update über die vorhandene Installation. Für eine echte Veröffentlichung sollte der Keystore stattdessen als GitHub-Secret hinterlegt werden.

## Voraussetzungen

- Android 8.0+ (minSdk 26), Gerät mit [ARCore-Unterstützung](https://developers.google.com/ar/devices)
- Android Studio (aktuelle Version), JDK 17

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
