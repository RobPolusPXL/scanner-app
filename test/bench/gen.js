// Genereer testadressen met verwachte ronde (grondwaarheid uit de matcher op de schone tekst)
const fs = require('fs'), vm = require('vm');
const REPO = require('path').resolve(__dirname, '../..');
const c = { window: {} }; vm.runInNewContext(fs.readFileSync(REPO + '/data/straten.js', 'utf8'), c);
const { createMatcher, titleCase } = require(REPO + '/js/match.js');
const m = createMatcher(c.window.STRATEN_RAW);
let seed = 7; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
const pick = (a) => a[Math.floor(rnd() * a.length)];
const names = ['Dhr. Jan Peeters', 'Mevr. Els Janssens', 'Fam. Maes', 'Dhr. K. Willems', 'Mevr. A. Claes', 'Fam. Wouters-Goossens', 'De heer T. Mertens', 'Mevr. Lies Jacobs', 'Dhr. Bart Hermans', 'T.a.v. Sofie Aerts', 'Fam. Vandenbroeck', 'Mevr. I. Vanhoyland'];
const pcs = ['3580 Beringen', '3581 Beverlo', '3582 Koersel', '3583 Paal', '3580 BERINGEN', '3582 KOERSEL'];
const out = [];
const list = m.list.filter((s) => s.entries[0].round.startsWith('Res'));
while (out.length < 60) {
  const st = pick(list), e = pick(st.entries);
  let n;
  if (e.ranges.length) { const r = pick(e.ranges); n = r.lo + Math.floor(rnd() * (r.hi - r.lo + 1)); if (r.parity !== null && n % 2 !== r.parity) n = n < r.hi ? n + 1 : n - 1; }
  else n = 1 + Math.floor(rnd() * 120);
  const lines = [];
  if (rnd() < 0.25) lines.push('Klantnummer ' + (10000 + Math.floor(rnd() * 89999)));
  lines.push(pick(names));
  const bus = rnd() < 0.15 ? ' bus ' + (1 + Math.floor(rnd() * 4)) : '';
  lines.push(titleCase(st.name).replace(/ I /, ' I ') + ' ' + n + bus);
  lines.push(pick(pcs));
  const r = m.analyze(lines.join('\n'));
  if (r.status !== 'sure') continue;
  out.push({ id: out.length, lines, round: r.entry.round, street: st.display, number: n });
}
fs.writeFileSync('addresses.json', JSON.stringify(out, null, 1));
console.log(out.length, 'adressen', out.slice(0, 3).map((x) => x.lines.join(' / ') + ' -> ' + x.round));
