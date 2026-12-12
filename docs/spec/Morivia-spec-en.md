# Morivia TV: feature specification (English)

Version 1, 4 December 2026. Written for building Morivia TV from scratch in a new, empty project.

## 0. How to use this document

- This document describes **what the app does**: screens, behaviour and the public services it talks to. It contains no source code, class names or code structure from any earlier app. Build every part from this description and from the public documentation linked here.
- **Clean room.** The person or session that writes the new code should work only from this document, the public docs, and Oscar's own Morivia assets (section 14). Do not open the old project folder (`C:\workspace\Morivia TV`) while writing new code. The old app stays untouched until the new one can do everything.
- **No trace of the old base.** The new app must not contain the old project's name anywhere: not in code, package names, resources, strings, preference names, user agents, URLs, servers or bundled libraries. Section 13 lists what must be replaced and with what.
- **Test plan:** build one area at a time (section 15). Test each area in the Google TV emulator (`Morivia_TV` AVD) before starting the next. Nothing goes to the Streamer or GitHub until Oscar says so.
- Platform: Android TV / Google TV (Google TV Streamer is the main device), D-pad remote only. Minimum Android 7 (API 24), target the newest Android. Kotlin, Jetpack Compose for TV.
- App ID stays `com.morivia2.tv` and the same signing key, so the new app updates the installed one. Version name 0.1; versionCode continues upward (+1 per test build).
- All user-facing text is translatable. The app ships in English plus the 39 languages Morivia already has (section 14.6).

---

## 1. Start, accounts and profiles

### 1.1 Loading screen (locked design, Oscar's own)
- Shown on every cold start while the app prepares. Full-screen backdrop in the theme of the profile used last (Original until a profile has been used), a large Morivia "M" symbol, the word "Morivia" in Plus Jakarta Sans Bold under it, and a spinner low on the screen.
- The system splash shows no symbol (blank), so the loading screen is the first thing seen.
- While it shows, the app warms up: restores the last profile, loads settings, and starts fetching Home content, so Home appears instantly afterwards.

### 1.2 Sign-in pages (locked design, Oscar's own)
- Start menu with three choices: **Sign In**, **Continue without account**, **Sign Up**. Behind them, a slowly gliding wall of popular film posters (same order every visit).
- **Sign In (QR):** shows a fresh QR code and short code at once; a countdown from 05:00 to 0; when it reaches 0 the code can never sign in and a new one can be requested. Scanning opens a Morivia web page on the phone where the user signs in and approves the TV. The TV signs in automatically when approved.
- **Sign In with email and password** on the TV (on-screen keyboard), as an alternative.
- **Sign Up:** email + password form, creates a Morivia account.
- **Continue without account:** local guest mode. Everything works locally; nothing syncs.
- **Sign out:** signs out at once, shows nothing until the sign-in menu appears, and puts focus on Sign In (account) or Continue without account (guest).
- Focus always returns to the button you came from.

### 1.3 Who's watching (profile picker; Oscar's own design)
- Shown after sign-in and at every start when there is more than one profile, and from "Switch profile" in the app.
- Up to six profiles fit across. Each tile shows the profile picture (or initials) in that profile's own theme colour, and the name. Locked profiles show a lock.
- The page background and the Morivia symbol follow the profile in focus. "Add Profile" keeps the active profile's theme.
- Selecting a locked profile asks for its 4-digit PIN.
- **Profile editor:** name, picture (from an avatar gallery, or initials), theme, PIN lock on/off and change PIN, delete profile. New profiles start in Original.
- Each profile has its own: theme, add-ons, plugins, library, watch history, progress, Continue Watching, settings, tracking accounts (Trakt, Simkl, MDBList) and Home layout. A setting can be copied from another profile ("copy profile setup").
- Primary profile: the first profile; only it can see Account and Profiles settings.

### 1.4 Experience mode
- On first setup the user picks **Essential** (focused: add-ons, playback basics, Trakt, account) or **Advanced** (every setting). Switchable any time in Settings; switching never changes saved values, it only hides or shows pages.
- Essential setup flow: playback basics (manual source choice or autoplay first source; autoplay next episode; allow P2P sources), preferred subtitle and audio language, then "Install one add-on to start streaming".

---

## 2. Navigation

- Fixed rail on the left: 72 dp column of icons. Pressing Left (or Back on a page's first column) unfolds it to about 196 dp with names and the active profile at the top; Right folds it.
- Tabs in this order: **Home, Search, Discover, Movies, Series, Live TV, Library, Settings**.
- Back from a tab goes to Home; Back on Home asks/exits.
- Every screen remembers focus and scroll when you come back to it.

---

## 3. Home

- **Hero** at the top: a rotating set of featured titles (from chosen "hero catalogs"), large backdrop, the title's logo image (or name), type · genre · year · age rating · rating, short description, and buttons **Go to Movie/Series** (accent capsule), **Info (i)** and **Next (>)**. Page dots show position. Optional trailer autoplay after a delay, muted backdrop video.
- **Continue Watching** row: titles in progress with a progress bar, plus "Next Up" episodes (the next unwatched episode of a series you watch), badges like "S2, E6", "Next", "New Episode", "New Season", "Airs Today/Tomorrow", "Upcoming". Options on long press: **Play manually** (choose source), **Go to details**, **Start from beginning**, **Remove**.
  - Next Up rules: continue from the furthest watched episode (option), show or hide unaired next episodes (option), new episodes reappear when they release, a time window decides how old progress may be (option).
- **Catalog rows** from installed add-ons and collections, in the user's chosen order, each with "See All".
- Poster long-press menu: **Go to details**, **Add to/Remove from library** (or **Manage Lists** when a tracking service is connected), **Mark as watched/unwatched**.
- Layout options (Settings → Layout): poster or landscape cards, card size, show poster labels, show add-on name, show catalog type, hide unreleased titles, blur unwatched episode art, fullscreen hero backdrop, focused-item gradient, show/hide hero, show/hide Continue Watching.
- **Showcase** (screensaver): after idle time, a full-screen slideshow of backdrops from your catalogs with title and logo; any key returns.

## 4. Search and Discover

- **Search:** on-screen keyboard and voice search. Results grouped: Top Result, Movies, Series, people, plus results from media servers, cloud (debrid) library and channels. Searches all installed add-ons that support search, and TMDB.
- **Discover:** browse by type (Movies/Series), genre, and source (add-on catalogs, TMDB lists: Trending, Popular, Top Rated, Recent, Most Voted). Filter by year, genre, sort.
- **Movies** and **Series** tabs: browse pages for one type, rows by genre and catalog.

## 5. Detail page (movie or series)

- Large backdrop, logo, metadata line (year, runtime, age rating, genres, status), description ("Read more"), ratings (TMDB, IMDb, Rotten Tomatoes, Metacritic, Trakt, Letterboxd etc. via MDBList; choose order and which to show).
- Buttons: **Play/Resume** (accent), **Trailer**, **Add to library / Manage Lists**, **Mark watched**, **Rate** (stars 1–10, synced to Trakt/Simkl), **Shuffle episode** (series).
- **Series:** season tabs, episode list with thumbnails, titles, runtime, air date, watched mark and progress; episode menu: play, choose source, mark watched/unwatched, mark season watched/unwatched, mark previous seasons watched, open episode comments. Specials season. Blur unwatched thumbnails (spoiler protection) option. **Episode ratings** heat-map of every episode's rating.
- **Episode shuffle:** pick a random episode (unwatched only or all), shows it with art hidden to avoid spoilers, "Play episode", "Shuffle again", "Stop shuffle".
- Rows: **Cast & crew** (creator, director, writer, actors with photos → person page), **More like this** (from TMDB, Trakt or Simkl, chosen in settings), **Collection** (e.g. film series in release order), **Production companies / networks** with logos (→ company/network page), **Comments/Reviews** from Trakt (spoilers hidden until opened), **Parental guide** (nudity, violence, profanity, frightening; severity), **Trailers**.
- **Person page:** photo, biography, filmography grid. **Company/network page:** its titles, sortable (popular, top rated, recent).
- Data comes from the add-on's metadata, optionally enriched by TMDB (artwork, basic info, details, credits, productions, networks, episodes, season posters, trailers, more like this, collections; each part switchable; TMDB language selectable).

## 6. Streams (source picker) and autoplay

- Pressing Play asks every installed add-on and enabled plugin (and media servers, cloud library) for streams of that title/episode, in parallel, showing results as they arrive.
- Stream list grouped/filterable by add-on (chips), with quality (4K, 1080p…), HDR/DV, codec, size, source/release name, seeders when given, language flags.
- **Filters & sorting:** by resolution, quality type, size limits, language, exclude keywords, regex.
- **Autoplay modes:** Manual (always show list), First stream, Smart match (regex match), with presets (e.g. "WEB sources", "BluRay quality", "English"). Scope: all sources, add-ons only, plugins only, allowed add-on/plugin lists. Timeout for waiting on sources. Number of sources to try on failure and time allowed for one source to start.
- **Reuse last link** for a title (with a cache duration) and **reuse binge group** (keep the same release group for the next episode, with fallback).
- **Preload next episode's sources** near the end of an episode.
- **P2P (torrent) streams:** shown only if P2P is allowed; first use shows a consent notice about peer-to-peer.
- **Debrid "prepare links":** when a source needs resolving by a connected debrid service, the app asks that service for a playable link (may add the item to that account); how many links to prepare up front.
- **Choose player:** internal player, external player app, or ask every time.

## 7. Player

### 7.1 Engines
- Default internal player built on **AndroidX Media3 (ExoPlayer)**. Second internal engine **libmpv** for formats/features ExoPlayer can't handle; on certain playback errors the app offers "Switch to MPV player". Choose default engine in settings.
- **External player:** send the stream to another installed player app; the app stays alive and records progress when it can.

### 7.2 Controls (Morivia design)
- Overlay with title, episode info, clock, progress bar with time, seek by D-pad (with seek preview when available), play/pause, skip ±10 s, next episode.
- Buttons: **Sources** (side panel to switch stream without leaving), **Episodes** (side panel with season tabs), **Subtitles**, **Audio**, **Speed** (0.25×–2×), **Aspect ratio** (Normal, Stretch, Fit width, Fit height, Crop, Slight zoom, Cinema zoom), **Chapters** (when the file has them; chapter title shown), **More** (open in external player, stream info, report issue, switch engine), **Watch party**.
- **Pause screen:** dimmed frame with title, description, cast chips, after a short pause.
- **Loading overlay** with backdrop and status text while a stream starts (optional details).
- **Stream info overlay:** file name, size, codec, resolution, frame rate, bitrate, audio channels, sample rate, language, source and add-on.
- **"Are you still watching?"** after N episodes in a row without input.
- **Post-play / Up Next:** near the end, card for the next episode with countdown (threshold by percentage or minutes before end) and autoplay next; for films, recommendations ("Recommended for you").
- **Skip segments:** buttons Skip Intro, Skip Recap, Skip Credits/Ending, Skip to post-credits, from chapter markers and from public skip databases (IntroDB for series, AniSkip and Anime-Skip for anime). Optional automatic skipping. Optional sending of your own intro/outro times to IntroDB.
- **Content warnings** at start from the parental guide (option).
- **Playback error dialog:** message, Retry, Try another source, Switch to MPV, Report issue, Go back.

### 7.3 Subtitles
- Sources: embedded tracks, add-on subtitles (e.g. OpenSubtitles via a subtitle add-on), files from the media server.
- Preferred and secondary preferred language, forced subtitles, show only preferred languages, strip SDH (hearing-impaired cues).
- **Delay** adjust (±, with "sync line" helper), **Auto sync**: match an add-on subtitle to the embedded subtitle's timing (tolerance, thorough search option). **Sync to audio**: on-device speech recognition model (downloaded on request, ~MB size shown) aligns a subtitle to the speech.
- **Style:** font (default, serif, monospace, or import from phone), size, bold, text colour/opacity, outline on/off/colour/width, background colour/opacity, corner roundness, drop shadow, vertical offset, HDR text colour and brightness, live preview, reset.
- **Advanced rendering:** full ASS/SSA styling with **libass**, render resolution and mode (overlay or video effect).

### 7.4 Audio
- Preferred audio language (device, original, or a chosen language); track list with codec and channels.
- Audio delay (remembered per output device option), night mode (light/medium/strong dynamic compression), skip silence, amplification, downmix to stereo (centre/LFE levels, keep original), number of channels, decoder priority (device decoders only / prefer device / prefer app), tunneled playback, FFmpeg software audio decoders for formats the device lacks.

### 7.5 Video, HDR and display
- **Frame-rate matching** (switch the TV's refresh rate to the video) and **resolution matching**, each switchable.
- **Dolby Vision handling:** Auto (detect display), HDR10 base layer, convert DV7 → DV8.1, pass through, always strip DV; convert DV5 → DV8.1; strip HDR10+ metadata.
- True black bars, dim player controls on HDR.
- **Buffers and network:** custom buffer durations, memory budget, disk cache for VOD with size, parallel connections and chunk size; reset to default.
- Hardware decoding options for MPV, Hi10P software fallback.

### 7.6 Diagnostics
- Playback stats overlay; last playback diagnostics (device, display, decoder, DV decisions, buffers, first frame time, rebuffers); stream speed test of the last stream; network speed test (latency + download).
- Optional crash reports (Sentry, off by default, asks consent) and playback issue reports (only to a Morivia-owned endpoint).

## 8. Library and tracking

### 8.1 Library
- Library tab shows lists from the chosen source: **Local** (on this device/account), **Trakt**, **Simkl**, **MDBList**.
- Lists: Watchlist, custom lists, and for Simkl: Watching, Plan to Watch, On Hold, Completed, Dropped.
- Filter by type, genre, year, watched/unwatched; sort by provider order, title A–Z/Z–A, added, year, rating.
- **Manage Lists:** create, edit (name, description, privacy), reorder, delete lists; add/remove a title from several lists at once.
- Sync button with status.

### 8.2 Trakt (https://trakt.docs.apiary.io)
- Connect with device code (QR + code on trakt.tv/activate). Disconnect (with confirmation).
- Scrobble start/pause/stop while watching; sync watched history and playback progress both ways; Continue Watching from Trakt progress (with a window setting); watchlist and personal lists (read/write/reorder); ratings; comments for titles and episodes; related titles; stats (movies, shows, episodes, watched hours).
- Choose which source feeds Watch Progress and Library, and the "More like this" source.

### 8.3 Simkl (https://simkl.docs.apiary.io)
- Connect with PIN/QR. Sync lists (watching, plan to watch, on hold, completed, dropped), watched history, progress, scrobbles; "Sync now"; "How syncing works" help; related titles and artwork.
- Anime ID preference (IMDb, MyAnimeList, Kitsu, TVDB).

### 8.4 MDBList (https://mdblist.com/api ; login via MDBList OAuth or API key)
- Connect account or enter API key. Ratings from many sites on detail and hero (choose which and their order). Watch tracking updates. Library lists from MDBList (choose which appear; Watchlist always).

## 9. Content sources

### 9.1 Add-ons (Stremio add-on protocol: https://github.com/Stremio/stremio-addon-sdk/blob/master/docs/protocol.md)
- Install by URL (manifest), remove, reorder, refresh. A fresh install has no add-ons: the app never installs one by itself, and it fetches nothing from an add-on the viewer has not added.
- Add-ons supply catalogs (Home rows), metadata, streams and subtitles.
- **Catalog order:** reorder Home catalogs, pin to top, disable on Home, or follow add-on order.
- **Manage from phone:** the TV runs a small local web page; scanning the QR on the phone opens it to add/remove/reorder add-ons, repositories and collections; the TV asks to **Confirm** or **Reject** the changes.

### 9.2 Plugins (JavaScript providers)
- Add plugin **repositories** by URL or short code; each repository lists **providers** (scrapers) that can be enabled, tested and grouped by repository; a global on/off. Providers run sandboxed JavaScript (QuickJS engine) and return streams like add-ons.
- Morivia defines its own plugin format and documents it (see 13.3).

### 9.3 Media servers
- **Jellyfin** (https://api.jellyfin.org) and **Emby** (https://dev.emby.media): sign in with server address + user (password only used to sign in, or Quick Connect code). **Plex** (https://developer.plex.tv): link with a code at plex.tv/link, choose server and Plex Home user, warns about relay quality limits and unreachable servers. **Silo** (self-hosted): address, then approve this TV with a code from phone/computer.
- Pick which libraries show in Home rows, search and stream results; "use add-on metadata" option; import watch progress and watched marks; refresh libraries; sign in again; remove server.

### 9.4 Debrid / cloud services (experimental)
- **Real-Debrid** (https://api.real-debrid.com), **Premiumize** (https://www.premiumize.me/api), **TorBox** (https://api.torbox.app, docs via TorBox's Postman collections and SDKs): connect by device code in browser or API key; disconnect.
- **Cloud library:** browse and play files already in connected accounts, search, refresh, choose provider.
- **Resolve playable links** for stream results via the chosen account (section 6).

### 9.5 Live TV
- Channels from the public iptv-org playlists for the TV's country (https://github.com/iptv-org/iptv). Categories, All channels, Favorites, Recently watched, search channels, guide view, "LIVE" badge; play in the player.

### 9.6 TMDB (https://developer.themoviedb.org/docs)
- Metadata enrichment (section 5), discover lists, person/company/network/collection pages, trending, images (image.tmdb.org), "Powered by TMDB" attribution as TMDB's terms require.
- **TMDB lists in Collections:** use TMDB lists, discover filters, watch region and watch providers (quick providers, provider IDs, excluded providers) to build rows.

## 10. Collections

- User-made **collections** that appear as Home rows or folders: combine catalogs from several add-ons and TMDB sources into one row or a tabbed folder.
- Editor: title, backdrop image, pin above catalogs, focus glow, view mode (rows/grid/tabs), "combine all catalogs into one tab", folders inside a collection (add, edit, title).
- Import/export as JSON (paste, from file, from URL; validate; confirm), export to Downloads.

## 11. Watch party

- Watch together with friends: **Start watch party** creates a party code (and QR); others **Join** with the code.
- Shows members and their state (watching, buffering, loading, choosing a source, watching something else, offline); host can remove members, end for everyone, choose who controls playback (only host / everyone).
- Keeps everyone in sync (shared clock): "You're 12 s behind – Catch up", "Back in sync", pause for all, "Waiting for everyone", reconnecting, party ended. Switching title asks "Switch the party?". Option "Share my stream" so others use the same source.
- Needs a realtime backend (section 13.1).

## 12. Settings (Morivia's own Settings page)

Left list of sections, grouped:
- **You:** Account (email, sign out, devices linked to the account, delete data), Profiles (manage), Watch party.
- **Look:** Appearance (14 themes, black background, black cards, startup splash, app icon follows theme), Layout (Home layout, cards, hero catalogs, sidebar, detail page options, Continue Watching options, episode options, season posters).
- **Watch:** Content & discovery (add-ons, catalog order, collections, plugins, media servers, TMDB lists, Discover location, search options), Playback (player, stream selection, autoplay, up next, skip segments, player interface, subtitles, audio, video/HDR, network/buffers).
- **Services:** Integrations (TMDB enrichment, MDBList ratings, debrid, Anime-Skip client ID), Tracking (Trakt, Simkl, MDBList, sources, anime ID preference).
- **System:** Advanced (diagnostics, crash reports, caches, network tests, DV diagnostics, fast horizontal navigation, focus scrolling, hardware image decoding, clear Continue Watching cache), About (version, check for updates, update channel stable/beta, auto-install notice, optimise after install, licences & attributions with QR to source, privacy policy), Experience mode.
- **App updates:** checks GitHub releases of Oscar's own repository (https://docs.github.com/en/rest/releases), shows release notes, downloads in the background, installs only when the viewer chooses.

---

## 13. What replaces the old base (nothing from it may remain)

### 13.1 Account, sync and watch party backend
The old app used a third-party account server. The new app needs **Morivia's own**. Recommendation: a **Morivia project on Supabase's free tier** (https://supabase.com/docs), owned by Oscar's account, with these parts:
- **Auth:** email + password sign-up/sign-in; TV QR sign-in (TV creates a short-lived code; phone opens a small Morivia web page, e.g. on GitHub Pages, signs in and approves; TV polls until approved; code expires after 5 minutes).
- **Tables (row-level security per user):** profiles (name, avatar, theme, PIN hash, lock), per-profile settings blob, add-ons, plugins/repositories, home catalog order, collections, library items, watched items, watch progress (with delta cursors for fast sync), media server links, connected-service tokens (encrypted), linked devices.
- **Sync behaviour:** push on change, pull on start and periodically; delta pulls by cursor; deletions propagate; guest mode never syncs; "copy profile setup" copies one profile's setup to another.
- **Watch party:** Supabase Realtime channels for party state, presence and a server clock; party codes.
- **Avatars:** a public storage bucket with Morivia's own avatar images.
- **Cost:** the free tier is enough for a personal app and costs nothing; note that free projects pause after long inactivity and must be resumed in the dashboard. Oscar must never be charged: keep billing off.
- Alternative if no server is wanted: local-only profiles, with Trakt/Simkl as the only sync. Watch party and QR sign-in then go away.

### 13.2 Player, decoders and subtitles
| Need | Old app used | New app uses (open source) |
|---|---|---|
| Main player | patched Media3 builds bundled as files | **AndroidX Media3** from Google Maven (Apache 2.0) https://developer.android.com/media/media3 |
| Second engine | prebuilt MPV wrapper | **libmpv** via mpv-android (https://github.com/mpv-android/mpv-android); check its licence (GPL/LGPL build) before shipping |
| Software audio decoders | prebuilt FFmpeg extension | Media3 **FFmpeg decoder extension** built from Media3 sources (https://github.com/androidx/media/tree/release/libraries/decoder_ffmpeg) |
| ASS/SSA subtitles | renamed libass wrapper | **libass** (ISC) https://github.com/libass/libass with Morivia's own small JNI bridge or an openly licensed Media3 libass extension |
| Media info | prebuilt mediainfo | **MediaInfoLib** (BSD-2) https://mediaarea.net/en/MediaInfo or Media3's own format data |
| Dolby Vision conversion | inside patched Media3 | Media3 + **dovi_tool**/libdovi (MIT) https://github.com/quietvoid/dovi_tool for DV7→8.1 RPU conversion |
| Speech model for audio sync | sherpa-onnx | keep **sherpa-onnx** (Apache 2.0) https://github.com/k2-fsa/sherpa-onnx, model downloaded on request |

### 13.3 Plugins and P2P
- **JavaScript engine:** **quickjs-kt** (Apache 2.0) https://github.com/dokar3/quickjs-kt, unmodified from Maven, instead of the old renamed copy.
- **Plugin format:** Morivia's own documented format (repository manifest JSON with name, version, providers; each provider a JS file exporting search/streams functions; a small sandboxed fetch/HTML-parse API). Stremio-protocol add-ons cover the rest. Old community plugin repositories written for the old app's format are not supported. This follows Oscar's rule of 4 December 2026 that nothing of the old base may remain. If Oscar answers otherwise, his answer wins.
- **Torrent/P2P streaming:** **libtorrent4j** (MIT) https://github.com/aldenml/libtorrent4j with sequential download and a local HTTP stream to the player, instead of the old prebuilt engine.

### 13.4 Other services the old app pointed at
- Old web pages for TV login, device link, support, privacy and supporters → Morivia's own pages (GitHub Pages under Oscar's account) or removed.
- Old playback-report endpoint and avatar host → Morivia's own (13.1) or removed.
- User agent, client names, app name sent to Trakt/Simkl/MDBList → "MoriviaTV". Oscar already has his own Trakt, Simkl and MDBList client IDs; reuse them. A TMDB API key of his own is needed (free).
- Old "supporters", "sponsors", "contributors" pages → not carried over.
- Deep-link scheme → `morivia://` only.
- Parental guide: the old app used a third-party service (api.tiffara.com). Check its terms before use, or drop the feature.
- Skip databases: IntroDB https://introdb.app/docs (free; attribution appreciated), AniSkip https://api.aniskip.com/api-docs, Anime-Skip https://www.anime-skip.com (needs the user's client ID).
- Network speed test: fast.com's public endpoint, or Morivia's own simple download test.

### 13.5 Licence
- A real clean-room rebuild is Morivia's own code; the old app's GPL v3 then no longer binds it. Each library chosen above has its own licence; if libmpv is built GPL, the whole app must be GPL-compatible and its source published when distributed. Keep a Licences & attributions page listing every library and service (TMDB requires its logo/attribution).

---

## 14. Oscar's own Morivia assets (reuse freely)

These were designed for and approved by Oscar, so they move to the new app as they are.

### 14.1 Logo and icons
- The **Morivia "M"** symbol with a play mark in the middle of the M. In Original, the M has violet `#8A1CF8`, blue `#2F5BF0` and cyan `#00D0FA` in three equal parts.
- **App icon:** black square with the M in the theme colour. One icon per theme; the icon follows the active profile's theme (switching never restarts the app).
- **TV banner:** always black, the M in the icon's colour on the left and "Morivia" in white beside it.
- **Wordmark** everywhere in the app: Original's M + "Morivia" in Plus Jakarta Sans Bold.
- On theme-coloured screens (loading, Who's watching): white M with see-through play mark; near-black on the White theme.

### 14.2 Themes (14, alphabetical, Original is default)
Amber `#F28A1A`, Aqua `#16C5E0`, Crimson `#DC2342`, Emerald `#12A15E`, Gold `#E8A91C`, Indigo `#4F57D8`, Lime `#7CC41A`, Magenta `#CC2FD6`, Mint `#22D37C`, Ocean `#1A6FD8`, **Original** (accent `#2F5BF0`, icon gradient violet→blue→cyan), Purple `#7536E8`, Teal `#0FA597`, White `#F3F5F7`. Named "Morivia Amber" … "Morivia White". The theme sets accent colours per profile; backgrounds and cards are neutral grey, with separate switches for black background and black cards. In Appearance, resting on a colour previews it app-wide; pressing keeps it.

### 14.3 Fonts
Plus Jakarta Sans (wordmark, headings), Inter, DM Sans, Open Sans (all open-licensed, Google Fonts).

### 14.4 Morivia design language
- Dark glass: rows/cards at rest white 6 % on dark, focused 15 % with a 2 dp white ring; dialogs fill `#1A1A1D`, rounded 16–20 dp.
- Capsule buttons: glass (12 %) or the accent for the main action; focused buttons turn white with dark ink text.
- Side panels in the player slide in from the right as dark glass; the playing stream/episode gets an accent ring.
- Text: title 24 sp bold, display 28 sp bold, heading 18 sp bold, row title 16 sp semibold, body 13–14 sp, secondary text white 62 %, tertiary 45 %.
- Season tabs and chips: accent when selected, white when focused.

### 14.5 Locked screens (copy exactly)
Loading screen (1.1), sign-in pages and poster wall (1.2), Who's watching and profile editor (1.3). Their look is Oscar's; only the account server behind them changes (13.1).

### 14.6 Translations
Morivia's own texts exist in 40 languages (English plus ar, es-419, sr-Latn, bg, bn, bs, cs, da, de, el, es, fi, fr, hi, hr, hu, in, it, iw, ja, ko, lt, nl, no, pl, pt-BR, pt-PT, ro, ru, sk, sl, sq, sv, ta, tr, uk, vi, zh-CN, zh-TW). New strings get written fresh in every language; text from add-ons is not translated.

---

## 15. Build order (one area at a time, test in the emulator after each)

1. New empty project `com.morivia2.tv`, same signing key, Morivia theme, fonts, icons, banner, loading screen.
2. Morivia account backend (13.1) + sign-in pages + Who's watching + profiles (guest mode first, then sync).
3. Navigation rail + Settings shell + Appearance/themes.
4. Add-ons (Stremio protocol) + Home (hero, catalog rows, See All) + Search + Discover + Movies/Series.
5. Detail page + TMDB enrichment + person/company pages.
6. Streams + autoplay + Media3 player with controls, subtitles, audio.
7. Continue Watching + local library + local watch history.
8. Trakt, then Simkl, then MDBList.
9. Collections + catalog order + Manage from phone.
10. Media servers (Jellyfin, Emby, Plex, Silo).
11. Debrid services + cloud library + P2P.
12. libmpv engine, libass, DV conversion, frame-rate matching, audio extras, skip segments, audio sync.
13. Plugins (Morivia format), Live TV, Watch party, Showcase, updates, diagnostics.
14. Every string in 40 languages; final check that the old name appears nowhere (search the whole project, resources and built APK).

Each step: versionCode +1, build, install in the `Morivia_TV` emulator, test, short Swedish report to Oscar.
