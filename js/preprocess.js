// Beeldvoorbewerking vóór de tekstherkenning. Werkt op RGBA-pixels ({ data, width, height }),
// in de browser (ImageData) en in Node (benchmark). Schrijft het resultaat terug in data (grijs).
(function (root) {
  'use strict';

  function toGray(img) {
    const { data, width, height } = img;
    const g = new Float32Array(width * height);
    for (let i = 0, p = 0; p < g.length; i += 4, p++) g[p] = data[i] * 0.299 + data[i + 1] * 0.587 + data[i + 2] * 0.114;
    return g;
  }

  function writeGray(img, g) {
    const d = img.data;
    for (let i = 0, p = 0; p < g.length; i += 4, p++) { const v = g[p] < 0 ? 0 : g[p] > 255 ? 255 : g[p]; d[i] = d[i + 1] = d[i + 2] = v; d[i + 3] = 255; }
  }

  // Integraalbeeld voor snelle gemiddelden over een venster
  function integral(g, w, h) {
    const I = new Float64Array((w + 1) * (h + 1));
    for (let y = 0; y < h; y++) {
      let row = 0;
      for (let x = 0; x < w; x++) { row += g[y * w + x]; I[(y + 1) * (w + 1) + x + 1] = I[y * (w + 1) + x + 1] + row; }
    }
    return I;
  }
  function boxMean(I, w, h, x, y, r) {
    const x0 = Math.max(0, x - r), y0 = Math.max(0, y - r), x1 = Math.min(w, x + r + 1), y1 = Math.min(h, y + r + 1);
    const W = w + 1;
    return (I[y1 * W + x1] - I[y0 * W + x1] - I[y1 * W + x0] + I[y0 * W + x0]) / ((x1 - x0) * (y1 - y0));
  }

  // Contrast rekken met percentielen (negeert uitschieters zoals één glansvlek of een zwarte rand)
  function stretch(g, lowPct, highPct) {
    const hist = new Uint32Array(256);
    for (let i = 0; i < g.length; i++) hist[Math.max(0, Math.min(255, g[i] | 0))]++;
    const lo = lowPct * g.length, hi = highPct * g.length;
    let acc = 0, a = 0, b = 255;
    for (let v = 0; v < 256; v++) { acc += hist[v]; if (acc >= lo) { a = v; break; } }
    acc = 0;
    for (let v = 0; v < 256; v++) { acc += hist[v]; if (acc >= hi) { b = v; break; } }
    const range = Math.max(1, b - a);
    for (let i = 0; i < g.length; i++) g[i] = (g[i] - a) * 255 / range;
    return g;
  }

  // 1) Oud: grijs + min-max over het hele beeld
  function minmax(img) {
    const g = toGray(img);
    let min = 255, max = 0;
    for (let i = 0; i < g.length; i++) { if (g[i] < min) min = g[i]; if (g[i] > max) max = g[i]; }
    const r = Math.max(1, max - min);
    for (let i = 0; i < g.length; i++) g[i] = (g[i] - min) * 255 / r;
    writeGray(img, g);
  }

  // 2) Achtergrondcorrectie: deel elk pixel door de lokale achtergrond (groot venster).
  //    Glans, schaduw en ongelijk licht verdwijnen, de tekst blijft grijswaarde.
  function flatten(img, opts) {
    const { width: w, height: h } = img;
    const g = toGray(img);
    const r = Math.max(8, Math.round(Math.min(w, h) * ((opts && opts.radius) || 0.06)));
    // achtergrond = lokaal gemiddelde van de lichtste pixels: eerst een max-achtige schatting via gemiddelde + marge
    const I = integral(g, w, h);
    const out = new Float32Array(g.length);
    for (let y = 0; y < h; y++) {
      for (let x = 0; x < w; x++) {
        const bg = boxMean(I, w, h, x, y, r) + 1;
        out[y * w + x] = Math.min(1.25, g[y * w + x] / bg) * 204; // papier ~ 204-255
      }
    }
    stretch(out, 0.01, 0.6);
    writeGray(img, out);
  }

  // 3) Adaptieve drempel (Bradley): zwart als een pixel t% donkerder is dan zijn omgeving
  function adaptive(img, opts) {
    const { width: w, height: h } = img;
    const g = toGray(img);
    const r = Math.max(6, Math.round(Math.min(w, h) * ((opts && opts.radius) || 0.04)));
    const t = (opts && opts.t) || 0.15;
    const I = integral(g, w, h);
    const out = new Float32Array(g.length);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) out[y * w + x] = g[y * w + x] < boxMean(I, w, h, x, y, r) * (1 - t) ? 0 : 255;
    writeGray(img, out);
  }

  const api = { minmax, flatten, adaptive };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.Preprocess = api;
})(typeof window !== 'undefined' ? window : globalThis);
