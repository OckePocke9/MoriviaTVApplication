# Morivia plugin format, version 1

A plugin repository is a folder on a web server with a `manifest.json` and one JavaScript file per provider.
In Morivia: Settings → Content & discovery → Plugins → Add a repository. Type the folder's or the manifest's
address, or `owner/repository` for a GitHub repository with `manifest.json` in its root.

## manifest.json

```json
{
  "format": "morivia-plugins",
  "name": "Example repository",
  "version": "1.0.0",
  "description": "What is in it",
  "providers": [
    {
      "id": "example",
      "name": "Example",
      "version": "1.0.0",
      "description": "Optional",
      "types": ["movie", "series"],
      "script": "providers/example.js"
    }
  ]
}
```

`script` is relative to the manifest. Limits: manifest 256 KB, script 1 MB.

## Provider script

```js
module.exports = {
  // Optional. Return anything to be passed on as request.item, or null when the title is not there.
  search: async function (request) { return { page: "https://example.org/" + request.imdbId }; },

  // Required. Return a list of streams.
  streams: async function (request) {
    const answer = await fetch(request.item.page);
    return html.select(await answer.text(), "a.video").map(function (a) {
      return { url: a.attr.href, name: "Example", quality: "1080p", description: a.text };
    });
  }
};
```

`request`: `type` ("movie" or "series"), `imdbId` (or null), `id`, `title`, `year`, `season`, `episode`.

A stream: `url` (http or https) or `infoHash` (with optional `fileIdx`), and optionally `name`, `description`,
`quality`, `size`, `headers` (sent by the player), `group` (the same value on the next episode keeps the same release).

## What a script can use

- `await fetch(url, { method, headers, body })` → `{ ok, status, url, headers, text(), json() }`. Answers up to 4 MB.
  Addresses on the home network are refused, except the repository's own server.
- `html.select(text, cssSelector)` → `[{ text, html, attr }]`
- `btoa`, `atob`, and ordinary JavaScript. `console.log` does nothing.

Each run gets a fresh engine with 64 MB of memory and 20 seconds. There is no access to files or to the app's data.

Torrent results follow the app's rule: they are only listed when P2P is allowed or a debrid account is connected.
