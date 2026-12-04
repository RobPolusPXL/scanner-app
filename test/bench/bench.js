// Benchmark: node bench.js <variant[,variant]> [psm] [filter]
const fs = require('fs'), vm = require('vm'), path = require('path');
const { PNG } = require('pngjs');
const Tesseract = require('tesseract.js');
const REPO = require('path').resolve(__dirname, '../..');
const c = { window: {} }; vm.runInNewContext(fs.readFileSync(REPO + '/data/straten.js', 'utf8'), c);
delete require.cache[require.resolve(REPO + '/js/match.js')];
const { createMatcher } = require(REPO + '/js/match.js');
const P = require(REPO + '/js/preprocess.js');
const m = createMatcher(c.window.STRATEN_RAW);
const meta = JSON.parse(fs.readFileSync(__dirname + '/meta.json'));
const variants = (process.argv[2] || 'minmax').split(',');
const psm = process.argv[3] || '6';
const only = process.argv[4] ? new RegExp(process.argv[4]) : null;
(async () => {
  const worker = await Tesseract.createWorker('nld', 1, { langPath: __dirname + '/lang', cachePath: __dirname + '/cache' });
  await worker.setParameters({ tessedit_pageseg_mode: psm, preserve_interword_spaces: '1',
    tessedit_char_whitelist: 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyzÀÂÄÉÈÊËÏÎÔÖÛÜÙàâäéèêëïîôöûüùç0123456789 -/.,\'' });
  for (const v of variants) {
    const [name, ...kv] = v.split(':');
    const opts = Object.fromEntries(kv.map((x) => x.split('=')).map(([k, val]) => [k, parseFloat(val)]));
    const stats = { sure_ok: 0, sure_wrong: 0, doubt_has: 0, doubt_no: 0, none: 0, ms: 0, n: 0 };
    const per = { licht: [0, 0], matig: [0, 0], zwaar: [0, 0] };
    const fails = [];
    for (const it of meta) {
      if (only && !only.test(it.file)) continue;
      const png = PNG.sync.read(fs.readFileSync(__dirname + '/' + it.file));
      const img = { data: png.data, width: png.width, height: png.height };
      const t0 = Date.now();
      if (P[name]) P[name](img, opts);
      const buf = PNG.sync.write(png);
      const { data } = await worker.recognize(buf);
      stats.ms += Date.now() - t0; stats.n++;
      const r = m.analyze(data.text || '');
      let k;
      if (r.status === 'sure') k = r.entry.round === it.round ? 'sure_ok' : 'sure_wrong';
      else if (r.status === 'doubt') k = r.choices.some((ch) => ch.res.sure && ch.res.entry.round === it.round) ? 'doubt_has' : 'doubt_no';
      else k = 'none';
      stats[k]++;
      per[it.level][1]++; if (k === 'sure_ok') per[it.level][0]++;
      if (k !== 'sure_ok') fails.push(`${it.file} ${k} verwacht ${it.street} ${it.number} -> ${(r.street && r.street.display) || '-'} ${r.number ?? ''} ${r.reason || ''} | ${(data.text || '').replace(/\n/g, ' / ').slice(0, 90)}`);
    }
    console.log(`\n== ${v} psm${psm}: groen-juist ${stats.sure_ok}/${stats.n}  groen-FOUT ${stats.sure_wrong}  oranje-met-juiste ${stats.doubt_has}  oranje-zonder ${stats.doubt_no}  niets ${stats.none}  gem ${Math.round(stats.ms / stats.n)} ms`);
    console.log('   per niveau (groen-juist):', Object.entries(per).map(([k, [a, b]]) => `${k} ${a}/${b}`).join('  '));
    fs.writeFileSync(__dirname + `/fails-${v.replace(/[:=]/g, '_')}-psm${psm}.txt`, fails.join('\n'));
  }
  await worker.terminate();
})();
