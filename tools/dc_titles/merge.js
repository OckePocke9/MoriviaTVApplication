const fs = require('fs');
const MOVIE = new Set('Q11424 Q202866 Q506240 Q24862 Q17517379 Q20650540 Q98807719 Q127402430 Q1261214 Q129086536 Q7751682'.split(' '));
const SERIES = new Set('Q5398426 Q117467246 Q117467240 Q1259759 Q526877 Q113480583'.split(' '));
const BAD = new Set('Q21191270 Q7889 Q116048824 Q21664088 Q29197 Q3252662 Q79766755 Q99079902 Q112144412 Q24634210 Q1869909 Q47544035 Q18011171 Q113629797 Q24856 Q13593818 Q149010 Q240862 Q2620972 Q21484471'.split(' '));
const items = {};
for (const f of fs.readdirSync('.').filter(f => /^b\d+\.csv$/.test(f))) {
  for (const line of fs.readFileSync(f, 'utf8').split(/\r?\n/).slice(1)) {
    if (!line.trim()) continue;
    const [item, imdb, type, date] = line.split(',');
    const q = item.replace('http://www.wikidata.org/entity/', ''), t = type.replace('http://www.wikidata.org/entity/', '');
    const it = items[q] ||= { q, imdb, types: new Set(), date: null };
    it.types.add(t);
    if (date && (!it.date || date < it.date)) it.date = date;
  }
}
const out = [];
for (const it of Object.values(items)) {
  if ([...it.types].some(t => BAD.has(t))) continue;
  const kind = [...it.types].some(t => SERIES.has(t)) ? 'series' : [...it.types].some(t => MOVIE.has(t)) ? 'movie' : null;
  if (!kind) continue;
  out.push({ q: it.q, imdb: it.imdb, kind, date: (it.date || '').slice(0, 10) });
}
const byImdb = {}; for (const o of out) if (!byImdb[o.imdb] || (o.date && o.date < byImdb[o.imdb].date)) byImdb[o.imdb] = o;
const list = Object.values(byImdb);
fs.writeFileSync('list.json', JSON.stringify(list));
console.log('movies', list.filter(o => o.kind === 'movie').length, 'series', list.filter(o => o.kind === 'series').length, 'nodate', list.filter(o => !o.date).length);
