# Benchmark tekstherkenning

Synthetische camerabeelden van vensterbrieven (glans, schaduw, blur, ruis, JPEG) om voorbewerking en matching te meten.

1. `node gen.js` → `addresses.json` (adressen + verwachte ronde)
2. `python3 render.py` → `img/` + `meta.json` (3 niveaus glans per adres)
3. `npm i pngjs@7 tesseract.js@5.1.1`, `lang/nld.traineddata.gz` ernaast
4. `node bench.js minmax,flatten:radius=0.03 6`

Resultaat 4 december 2026 (180 beelden / aparte validatieset van 120):
- oud (minmax): 150/180 en 97/120 groen-juist, zware glans 38/60 en 21/40
- nieuw (flatten r=0.03 + postcode via plaatsnaam): 179/180 en 115/120, zware glans 59/60 en 35/40
- in beide gevallen 0 keer een foute groene ronde
