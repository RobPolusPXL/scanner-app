# Ronde Scanner voor Android (testversie)

Kotlin, CameraX en ML Kit. De tekstherkenning draait op het toestel; het model zit in de app.
De straatlijst komt uit `../data/straten.js`, dezelfde als de webapp.

- Bouwen: `./gradlew assembleRelease` (APK in `app/build/outputs/apk/release/`)
- Testen: `./gradlew testDebugUnitTest` (matching met de gevallen uit `../test/match.test.js`, plus de schermen)

`app/test.keystore` is een wegwerpsleutel voor testversies, niet voor de Play Store.

## Handschrift

`Handwriting.kt` leest handschrift op het toestel met PP-OCRv6 (PaddlePaddle, Apache 2.0) via ONNX Runtime:
`det.onnx` zoekt de regels, `rec.onnx` leest ze. Daarna wordt elke straat van de lijst gescoord tegen het handschrift.
Het draait naast ML Kit en enkel als er geen gedrukt adres gevonden is.

Meting op 24-12-2026 (`HandwritingBench`, pc met 2 kernen, ongeveer 0,1 s per kaartje):
- 150 kaartjes met echte handgeschreven regels (RIMES en IAM) als "straat" in een lijst van 569: 139 juist, 7 keuze, 4 niet gevonden, 0 fout
- 60 kaartjes met echt handschrift zonder straat: 0 valse straten
- 150 adressen in handschrift-lettertypes: 147 juist, 3 keuze, 0 fout
