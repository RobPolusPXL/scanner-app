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

Versie 0.3 (24-12): sneller groen bij handschrift
- één beeld volstaat bij een duidelijke lezing (kost < 0,6 en geen straat met een andere ronde binnen 0,6), nooit bij een gesplitste straat
- een tweede beeld moet dezelfde straat en ronde geven, niet hetzelfde huisnummer
- een regel die buiten beeld doorloopt wordt een keuze als er een langere straat op eindigt (Heidestraat / Muizenheidestraat)
- 356 nieuwe kaartjes, elk scherp, onscherp, bewogen en half in beeld (1424 beelden): 718 groen na één beeld, 0 fout; 6 verkeerde lezingen (0.2: 9), die alleen groen worden als een tweede beeld dezelfde fout maakt

Versie 0.4 (24-12): afkortingen O.L.(V.), Burg., Past. en P. (Pater) bij gedrukte post en handschrift
