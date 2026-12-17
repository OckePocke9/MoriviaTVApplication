const fs = require('fs');
const list = require('./named.json').filter(o => o.imdb !== 'tt0105946');
const extra = [{ imdb: 'tt19853518', kind: 'series', date: '2024-07-18', name: 'Kite Man: Hell Yeah!' }];
const all = list.concat(extra.filter(e => !list.some(o => o.imdb === e.imdb)));
async function meta(o) {
  for (const type of [o.kind, o.kind === 'movie' ? 'series' : 'movie']) {
    try {
      const r = await fetch(`https://v3-cinemeta.strem.io/meta/${type}/${o.imdb}.json`, { headers: { 'User-Agent': 'MoriviaTV/0.1' } });
      if (!r.ok) continue;
      const j = await r.json();
      if (j.meta && j.meta.name) return { type, m: j.meta };
    } catch (e) {}
  }
  return null;
}
(async () => {
  const out = []; let i = 0;
  async function worker() { while (i < all.length) { const o = all[i++]; const got = await meta(o); if (got) out.push({ ...o, cineType: got.type, cname: got.m.name, poster: !!got.m.poster, rel: got.m.releaseInfo || got.m.year || '', released: (got.m.released || '').slice(0, 10) }); else out.push({ ...o, missing: true }); } }
  await Promise.all(Array.from({ length: 8 }, worker));
  fs.writeFileSync('cine.json', JSON.stringify(out));
  const ok = out.filter(o => !o.missing);
  console.log('total', out.length, 'in cinemeta', ok.length, 'missing', out.length - ok.length, 'typeflip', ok.filter(o => o.cineType !== o.kind).length);
  console.log('movies', ok.filter(o => o.cineType === 'movie').length, 'series', ok.filter(o => o.cineType === 'series').length);
  console.log('missing:', out.filter(o => o.missing).map(o => o.imdb + ' ' + o.name).join(' | '));
})();
