# DC titles list

`app/src/main/assets/dc_titles.json` holds the titles of the DC collection (`data/DcTitles.kt`).

To refresh it:
1. Run each `b*.rq` against https://query.wikidata.org/sparql with `Accept: text/csv`, saving `b<N>.csv` beside it.
2. Run `node merge.js` (keeps films and series, drops games and episodes, one entry per IMDb id).
3. Fetch English labels for `list.json` into `named.json`.
4. Run `node cine.js`, which keeps only titles that Cinemeta can open.
5. Write the asset, newest first, as `{id, type, name, date}`.

Babylon 5 (tt0105946) is left out by hand because it is not DC. Kite Man: Hell Yeah! is added by hand because Wikidata does not link it to DC.
