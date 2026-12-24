# Ronde Scanner voor Android (testversie)

Kotlin, CameraX en ML Kit. De tekstherkenning draait op het toestel; het model zit in de app.
De straatlijst komt uit `../data/straten.js`, dezelfde als de webapp.

- Bouwen: `./gradlew assembleRelease` (APK in `app/build/outputs/apk/release/`)
- Testen: `./gradlew testDebugUnitTest` (matching met de gevallen uit `../test/match.test.js`, plus de schermen)

`app/test.keystore` is een wegwerpsleutel voor testversies, niet voor de Play Store.
