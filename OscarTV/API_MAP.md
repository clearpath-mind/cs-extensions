# Oscar TV — Backend API Map (v1.1.7, `com.drama.mp4`)

Reverse-engineered from `OscarTV_v1.1.7.apk`
(SHA-256 `4a7b0e62f073276e86c15497e552e7456ef7bf9848ee4e2cdc71264ebb5cd069`).

All statements below were verified live against the production API on 2026-12-04
with **locally generated** request signatures (no third-party signing service).

---

## 1. TL;DR for a CloudStream provider

* Base URL: `https://brightpebblenorthfield.shop` (7 mirrors, all interchangeable).
* Every `/api/` request needs 3 headers: `X-Iron-Sig`, `X-Iron-Ts`, `X-Iron-Nonce`.
* The signature is computable offline from a **constant**:

  ```
  sig = HMAC_SHA256( K, "<path>|<ts>|<nonce>" )      // hex, lowercase
  K   = SHA256(SHA256(SHA256( obfuscate("<cert_sha256>|com.drama.mp4") )))
  ```

  with `cert_sha256 = 6e2fcda8631eb49ebcba4ca8ef4c597abe84654c7d3e8096db32bdd21ecf763f`
  and the obfuscation described in §3. `K` is a fixed 32-byte value
  (`9ef3a33307a80297903ef62dfd7b840e8a558405a1acc875c5a24ac664781ae3`).
* `path` is the URL **path only** — query string is *not* signed.
* No device attestation, no AndroidKeyStore, no Bearer token is required for
  browsing. `api/v3/*` is the only attested family (see §6.11 and §13).
* Playback URLs returned by the API are HLS manifests served from a CDN
  with no Referer/cookie requirement **to fetch** — but for a non-attested
  client the served content is an anti-theft `_notice` placeholder, not the
  real title (see §13). Real streams come from attested `api/v3/resolve.php`.

A ready-to-paste Kotlin signer is in §11.

---

## 2. App identity / bootstrap config

| Item | Value |
|---|---|
| Package | `com.drama.mp4` |
| versionName / versionCode | `1.1.7` / `117` |
| Signer cert SHA-256 | `6e2fcda8631eb49ebcba4ca8ef4c597abe84654c7d3e8096db32bdd21ecf763f` |
| Native lib | `lib/*/libiron_fingerprint.so` (signer + attestation) |
| Config source | `raw.githubusercontent.com/MBoshkash/ostv-config/main/domains.json` |

`domains.json` is AES-256-GCM encrypted:

```
key = 9f2c4a7e1b6d3f8c0a5e9b2d7f4c1a6e8b3d0f5c9a2e7b4d1f6c8a3e0b5d9f2c  (hex)
blob = IV(12) | ciphertext | GCM tag(16)
```

Decrypted payload:

```json
{
  "default_domain": "https://brightpebblenorthfield.shop/",
  "backup_domains": [
    "https://copperwillowstationhub.shop/",
    "https://emeraldvalleyharborline.shop/",
    "https://getmostjson.shop/",
    "https://newresources.shop/",
    "https://getallmyres.shop/",
    "https://quiet-relay.lumora-edge.workers.dev/",
    "https://weathered-forest-d8db.manon-lol2000.workers.dev/"
  ],
  "poster_cdn": "https://img.getmostjson.shop/"
}
```

App caches this for 12 h in prefs `domains_json` / `domains_at`.
**All 8 hosts were verified to accept the same offline signature** (§3), so a
provider can hardcode the list and fail over.

### Poster / image URLs

API fields such as `poster`, `banner`, `thumbnail`, `logo`, `cover` are
relative (`/uploads/...` or `uploads/...`). Prepend the API base host.
Some client builds use the `poster_cdn` host instead; both work.

---

## 3. `X-Iron-*` request signing (complete, offline)

### 3.1 Headers

| Header | Value |
|---|---|
| `X-Iron-Sig` | lowercase hex HMAC-SHA256, 64 chars |
| `X-Iron-Ts` | Unix time in **seconds**, string |
| `X-Iron-Nonce` | 8 lowercase hex chars (4 random bytes) |
| `X-Iron-Diag` | optional `f=<cert8> p=<cert8> h=0` (not validated) |
| `User-Agent` | anything (`okhttp/4.12.0` is what the app sends) |

Only `X-Iron-Sig/Ts/Nonce` are enforced. Verified: removing `X-Iron-Diag`,
changing UA, and changing `Host`/`Connection` all still return 200; a wrong
sig returns `403 {"status":"error","message":"Forbidden"}`.

### 3.2 Key derivation

```
seed  = "<cert_sha256>|com.drama.mp4"
t     = seed XOR "OscarTV"     (repeating, 7-byte key)
t     = reverse(t)
t     = t XOR "IronGuard"      (repeating, 9-byte key)
K     = SHA256( SHA256( SHA256(t) ) )
```

`cert_sha256` is the SHA-256 of the **DER-encoded signing certificate**, i.e.
the first certificate in the APK Signature Scheme v2 block (pair id
`0x7109871a`), length 748 bytes in this APK.

Because everything is constant, `K` can simply be hardcoded:

```
K = 9ef3a33307a80297903ef62dfd7b840e8a558405a1acc875c5a24ac664781ae3
```

### 3.3 Message

```
msg = "<path>|<ts>|<nonce>"
```

* `path` excludes scheme+host **and excludes the query string**
  (`/api/movies/show.php`, not `/api/movies/show.php?id=8435`).
* Signing is path-bound but not query-bound: the same headers work on the same
  path with any query, and fail on a different path.
* `ts` must be current server time (within a few seconds); the app adds a
  `Date`-header-derived offset persisted in `oscar_server_time`.

### 3.4 Provenance (why this works)

`libiron_fingerprint.so` builds an attestation JSON
(`{"file":…,"raw":…,"pm":…,"hook":…,"acf":…}`), SHA-256s it three times and
HMACs the request line. The server, however, only requires the *certificate*
part to match a registered signer, so a non-attested client can reproduce the
same `K` from the public cert hash. Confirmed by matching signatures minted by
a working external oracle 1:1 for arbitrary `(path, ts, nonce)` triples, then
by minting headers entirely locally and receiving 200s.

---

## 4. Verified endpoint statuses (offline-signed)

| Endpoint | Result |
|---|---|
| `GET /api/ping.php` | 200, no signing needed |
| `GET /api/v2/home.php` | 200 |
| `GET /api/v2/matches.php` | 200 |
| `GET /api/movies/` | 200, paginated |
| `GET /api/movies/show.php?id=` | 200 (was 403 unsigned) |
| `GET /api/series/` · `/show.php?id=` | 200 |
| `GET /api/episodes/?season_id=` · `/show.php?id=` | 200 |
| `GET /api/anime/` · `/show.php?id=` · `/episodes/?season_id=` | 200 |
| `GET /api/channels/` · `/show.php?id=` | 200 |
| `GET /api/wrestling/` · `/show.php?id=` | 200 |
| `GET /api/search/all.php?q=` · `/suggest.php?q=` | 200 |
| `POST /api/auth/anonymous.php` | 200, returns Bearer token |
| `GET /api/auth/me.php` (Bearer) | 200 |
| `POST /api/v3/*` | requires hardware attestation — **unusable** |

### Cloudflare cache caveat

Detail endpoints sit behind Cloudflare and can be edge-cached. When testing a
signature change, always append a random query param (`&_=<rand>`), otherwise
you may get a stale `200` for an unsigned request or a stale `403`. Origin
responses report `cf-cache-status: DYNAMIC`.

---

## 5. Response envelope

Success:

```json
{ "status": "success", "data": { ... } }
```

Paginated:

```json
{
  "status": "success",
  "data": [ ... ],
  "pagination": { "page": 1, "limit": 20, "total": 8140, "total_pages": 4070 }
}
```

Error: `{ "status": "error", "message": "Forbidden" }` with HTTP 403.

Some `data` sub-objects (search) contain their own `{data, pagination}`.

---

## 6. Endpoint catalogue

All paths are relative to the base host. Unless stated, method is `GET`.

### 6.1 Home / app shell

| Path | Params | Notes |
|---|---|---|
| `api/v2/home.php` | `app_version`, `skip`, `section` | full home config |
| `api/v2/matches.php` | — | match sections |
| `api/app/bootstrap.php` | `version_code`, `platform`, `v3` | bootstrap/config |
| `api/app/check-update.php` | `version_code`, `platform` | update check |
| `api/app/ui-config.php` | `fresh` | UI flags |
| `api/app/channel-domains.php` | — | alternate channel hosts |
| `api/ping.php` | — | health |

### 6.2 Movies

| Path | Params |
|---|---|
| `api/movies/` | `page,limit,search,status,year,country,genre_id,language,category,content_type,age_rating,collection_id,quality_source,has_links,featured,awards,sort_by,app_version` |
| `api/movies/show.php` | `id`, optional `country`, `Cache-Control` header |
| `api/movies/filters.php` | — |
| `api/movies/collections.php` | `page,limit,search,category` |
| `api/movies/collection.php` | `id` |
| `api/movies/collection_categories.php` | — |
| `api/movies/request_categories.php` | — |

### 6.3 Series / seasons / episodes

| Path | Params |
|---|---|
| `api/series/` | `page,limit,search,status,year,country,genre_id,language,is_colored,sort_by,age_rating,type,category,content_type,app_version` |
| `api/series/show.php` | `id` |
| `api/series/filters.php` | `type,app_version,category` |
| `api/seasons/` | `series_id` |
| `api/episodes/` | `season_id`, or paged: `page,per_page,sort,q`; or `latest,page,per_page,category_id,app_version` |
| `api/episodes/show.php` | `id` |
| `api/episodes/latest.php` | `limit,type` |

### 6.4 Anime

| Path | Params |
|---|---|
| `api/anime/` | `page,limit,anime_type,studio_id,genre_id,status,season_period,season_year,year,content_type,age_rating,search,featured,sort_by,tag` |
| `api/anime/show.php` | `id` |
| `api/anime/home.php` | `_t` |
| `api/anime/episodes/` | `season_id` |
| `api/anime/episodes/show.php` | `id` |
| `api/anime/episodes/latest.php` | `limit` / paged `page,per_page` |
| `api/anime/filters.php`, `api/anime/genres/`, `api/anime/studios/`, `api/anime/schedule.php` | — |
| `api/anime/character.php`, `api/anime/person.php` | `id` |

### 6.5 Live TV / channels

| Path | Params |
|---|---|
| `api/channels/` | `page,limit,search,country,category,fresh` |
| `api/channels/show.php` | `id` |
| `api/channels/collections.php` | — |

### 6.6 Sports / matches

| Path | Params |
|---|---|
| `api/matches/` | `date` |
| `api/matches/show.php` | `id`, `live` |
| `api/matches/tv.php` | `date`, `id`, `live` |
| `api/matches/event_videos.php` | `event_id,match_id,category,search,page,limit,league_id,season,team_id` |
| `api/matches/player.php` | `id`, `part=career|matches|team|videos` |
| `api/matches/teams.php` | `search,league_id` |
| `api/matches/leagues.php` | `search` |
| `api/matches/standings.php` | `league_id,season` |
| `api/matches/top_scorers.php` | `league_id,season,type` |
| `api/matches/tournaments.php` | — |
| `api/matches/tournament_matches.php` | `league_id,season,round` |
| `api/matches/team.php` | `id,part,kind,page,limit` |
| `api/matches/config.php` | — |
| `api/matches/video_categories.php`, `api/matches/videos_slider.php` | — |
| `api/matches/predictions.php` | GET `match_id,device_id`; POST body |

### 6.7 Wrestling

| Path | Params |
|---|---|
| `api/wrestling/` | `page,limit,category_id,content_type,year,search,featured,sort_by` |
| `api/wrestling/show.php` | `id`, `skip` |
| `api/wrestling/categories.php`, `api/wrestling/slider.php` | — |

### 6.8 Search / discovery

| Path | Params |
|---|---|
| `api/search/all.php` | `q`, `limit`, `app_version` |
| `api/search/suggest.php` | `q` |
| `api/actors/`, `api/actors/show.php` | `page,limit,search,nationality` / `id` |
| `api/crew/show.php` | `id` |
| `api/genres/`, `api/countries/` | — |
| `api/content-categories.php` | `app_version` |
| `api/content_lists/index.php` | `kind,page,limit` |
| `api/content_lists/show.php` | `id,sort,page,limit` |
| `api/content_lists/pick.php` | `id,exclude` |

### 6.9 Auth / user (Bearer, optional)

| Path | Method | Body/Params |
|---|---|---|
| `api/auth/anonymous.php` | POST | `{device_id, platform, app_version}` → `{user_id, token, is_anonymous}` |
| `api/auth/firebase.php` | POST | Firebase token exchange |
| `api/auth/me.php` | GET | Bearer |
| `api/auth/logout.php`, `api/auth/delete.php` | POST | Bearer |
| `api/auth/device.php`, `api/auth/devices.php` | POST/GET | device registry |
| `api/auth/qr_start.php`, `qr_poll.php`, `qr_approve.php` | POST | TV login |
| `api/auth/profile.php`, `auth/avatar_upload.php` | POST | profile |
| `api/auth/tdm_entitlement.php` | POST | premium entitlement |
| `api/lists/*` | GET/POST | user lists |
| `api/notifications/*`, `api/sync/pull.php`, `api/sync/push.php` | | sync |

Anonymous auth was verified to work with offline signing; it is **not** needed
for catalogue or stream access.

### 6.10 Telemetry (safe to omit)

`api/*/view.php`, `api/wrestling/track_view.php`, `api/matches/video_view.php`,
`api/ads/events.php`, `api/comments/*`, `api/reactions/*`, `api/moderation/*`,
`api/requests/*`, `api/*_requests/*`.

### 6.11 v3 (attested — not usable from a plugin)

`api/v3/*` variants of the detail endpoints (`getMovieDetailV3`,
`getEpisodeDetailV3`, `getAnimeEpisodeDetailV3`, `getAnimeDetailV3`,
`getChannelDetailV3`, `getMatchDetailV3`, `getTvMatchDetailV3`,
`getWrestlingShowDetailV3`, `getPlayerVideosV3`, `getEventVideosV3`, ...),
plus `POST api/v3/resolve.php` (`V3ResolveRequest{t,cid,k,lid}` →
`V3ResolveResponse{status,data}` → `V3ResolveData{deep_link,url,quality,type,
is_hls,server,tdm_guard,tamper_guard}`; live uses `t="match"/"channel"`,
`k="watch"`),
`api/v3/devices/{challenge,register,token}.php`, `api/v3/guard/{tamper_check,
adblock_check,tdm}.php`, `api/v3/guard/tdm` policy, `authTdmEntitlement`,
and `api/auth/tdm_entitlement.php`.
These require an ECDSA P-256 key in AndroidKeyStore + server challenge +
**hardware-backed attestation**; a non-attested call gets `403`. They are how
the official app obtains **real** streams (vs the §13 `_notice` placeholder
served on `v3`-less endpoints); a CloudStream provider cannot mint attestation,
so **for a provider the catalogue from `v2`/non-v3 is all that's usable**.

---

## 7. Content models (field shapes that matter)

### 7.1 `api/v2/home.php`

```json
{
  "banners": [ { "id, item_type, item_id, series_id, display_order, title_ar, title_en,
                 poster, banner, rating, rating_count, release_year" } ],
  "promo_banner": null | { ... },
  "sections": [ {
    "id": 91,
    "section_type": "movies_top" | "series_spotlight" | "latest_episodes" |
                    "ongoing_series" | "today_matches" | "spotlight" | "promo" | ...,
    "title_ar": "رائج اليوم", "title_en": null,
    "hide_title": 0, "hide_see_all": 0, "max_items": 20,
    "sort_by": "...", "filter_value": "...", "show_category": 0,
    "show_channel": 0, "show_league": 0, "show_name": 0,
    "content_category_filter": null, "content_filters": [...],
    "promo_*": ...,
    "items": [ ... ]
  } ]
}
```

`items[]` shape depends on the section:

* Movie / series card:
  `{id, title_ar, title_en, original_title, poster, banner, release_year,
    release_date, rating, rating_count, country, language, runtime, status,
    content_type, age_rating, is_featured, views_count, adult, tagline,
    quality_source, primary_category_id, omdb_imdb_rating, genres[], content_type_label}`
* Spotlight card:
  `{item_type: "movie"|"series", item_id, bg_image, logo_image, hide_title,
    title_ar, title_en}`
* Episode card:
  `{id, season_id, episode_number, title, description, thumbnail, duration,
    air_date, imdb_id, imdb_rating}`
* Match card:
  `{id, home_team, away_team, match_date, match_time, kickoff_ts, status, elapsed}`

Note: spotlight/episode card fields do **not** carry a poster of the parent
title — resolve via `item_type`/`item_id` (spotlight) or `season_id` →
`api/series/show.php` (episode).

### 7.2 `api/movies/show.php`

Key groups: identity (`id, title_ar, title_en, original_title, media_slug,
version_group_id, tagline, story, story_en`), art (`poster, banner,
trailer_url`), metadata (`rating, rating_count, release_date, release_year,
language, country, runtime, genres, genre_items, categories, actors, crew,
production_companies, awards, ratings, box_office`), and playable data:

```
watch_links: [ { id, server_name, url, quality, type, quality_source,
                 order_index, is_hls, is_abr } ]
download_links: [ ... ]
```

`is_hls` / `is_abr` are **0** even though `url` is an HLS master playlist
(see §8).

### 7.3 `api/series/show.php`

Same metadata block plus `seasons[]`:

```
{ id, season_number, episodes_count, poster, release_year }
```

Then `api/episodes/?season_id=<id>` lists episodes
(`id, season_id, episode_number, title, description, thumbnail, duration,
air_date, watch_links_count, download_links_count`).

### 7.4 `api/episodes/show.php`

```
{ id, season_id, episode_number, title, description, thumbnail, duration,
  air_date, views_count, series_id, season_number,
  series_title, series_title_en, series_poster, series_banner,
  series_content_type, series_age_rating, series_country, series_year,
  watch_links: [ { id, episode_id, server_name, url, quality, type,
                   is_hls, is_abr, order_index } ],
  download_links: [...] }
```

Links are only present here — the season listing has counts only.

### 7.5 `api/channels/show.php`

```
{ id, name, logo, cover, description, frequency, country, category,
  streams: [ { id, server_name, stream_url, stream_type ("direct"),
               quality, is_xui, is_r2, premium_only,
               referrer, user_agent } ],
  related_channels: [...] }
```

`premium_only` was `false` for anonymous users on all sampled channels.

### 7.6 `api/search/all.php`

```
data.series|movies|anime|wrestling|channels|actors|collections:
        { data: [...], pagination: {...} }
data.suggest: { suggestion: null|string }
```

### 7.7 Listing filters

`api/movies/filters.php` and friends return
`{ years:[...], countries:[{code,name_ar,count}], genres:[...],
   languages:[...], categories:[...] }`
— ideal for CloudStream `getFilterList()`.

`api/channels/` additionally returns
`filters:{ countries:[{code,name_ar,flag_emoji,count}],
           categories:[{key,label,count}] }`.

---

## 8. Playback resolution

`watch_links[].url` (VOD) and `streams[].stream_url` (live) point at
`https://cdn.mediaoscar.com/t/<opaque-token>/b2/file/DramaApp/files/.../index.css`.

Despite `.css` and `Content-Type: text/css`, this **is an HLS master
playlist**:

```
#EXTM3U
#EXT-X-VERSION:6
#EXT-X-STREAM-INF:BANDWIDTH=1719738,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2"
index.css
```

Findings:

* No auth, cookie, Referer, or special UA is needed **to fetch**. Verified 200
  with `okhttp/4.12.0`, `TDMuaHLS99`, and `Mozilla/5.0` (`cf-cache-status: HIT`).
  (200 ≠ real content: non-attested clients still receive the `_notice`
  placeholder; see §13.)
* The `t/<token>` path segment rotates per API response but the underlying
  file path is stable; either fetch a fresh link or reuse one until it 404s.
* Backing store is Backblaze B2 behind Cloudflare (`x-bz-file-name:
  files/_notice/hls/master.css`), i.e. the classic B2 `<bucket>/file/<path>`
  layout.
* **CloudStream must be told this is HLS** (`.m3u8`-style / `ExtractorLinkType
  .HLS`), because the `.css` extension defeats detection. Fetch the master and
  pass the variant URL, or append a `.m3u8` hint.
* All qualities on one title point at the same master (master carries the
  variants); dedupe by URL and expose the master once, or map `quality` to the
  variant `RESOLUTION` after parsing.
* Live `streams[]` in the sampled data resolved to the same CDN master; treat
  them as HLS “live” sources with the generic behavior. `is_xui` does not
  imply an Xtream Codes login on the client side.

---

## 9. Auth (optional)

`POST api/auth/anonymous.php` with

```json
{ "device_id": "<uuid v4>", "platform": "android", "app_version": 117 }
```

returns

```json
{ "status":"success",
  "data": { "user_id": 957496,
            "token": "095fc40a…", 
            "is_anonymous": true,
            "display_name": null,
            "avatar_id": 1 } }
```

Use `Authorization: Bearer <token>` for `api/auth/me.php`, lists, sync,
comments. `api/auth/me.php` returns `is_premium: false` for anonymous users.
Browsing and stream links do not require it.

---

## 10. Domain failover

`mt3` interceptor retries across `default_domain` + `backup_domains`, sending
`X-Client-Hold` to keep the request queued during a rotation. From a provider,
the simplest equivalent is: try hosts in order on 403/5xx/timeout; because the
signature is path-only, the same headers are valid on every host.

Verified: `/api/v2/home.php` returned 200 on all 8 hosts with one locally
generated signature scheme.

---

## 11. Ready-to-paste Kotlin signer

```kotlin
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

object OscarSign {
    private const val PACKAGE = "com.drama.mp4"
    private const val CERT_SHA256 =
        "6e2fcda8631eb49ebcba4ca8ef4c597abe84654c7d3e8096db32bdd21ecf763f"

    /** cert|pkg -> xor("OscarTV") -> reverse -> xor("IronGuard") -> sha256 x3 */
    private val KEY: ByteArray by lazy {
        val k1 = "OscarTV".toByteArray()
        val k2 = "IronGuard".toByteArray()
        var t = ("$CERT_SHA256|$PACKAGE").toByteArray()
        t = ByteArray(t.size) { i -> (t[i].toInt() xor k1[i % k1.size].toInt()).toByte() }
        t = t.reversedArray()
        t = ByteArray(t.size) { i -> (t[i].toInt() xor k2[i % k2.size].toInt()).toByte() }
        val md = MessageDigest.getInstance("SHA-256")
        repeat(3) { t = md.digest(t) }
        t
    }

    /** path = URL path only, e.g. "/api/movies/show.php" (no query string) */
    fun headers(path: String): Map<String, String> {
        val ts = (System.currentTimeMillis() / 1000).toString()
        val nonce = ByteArray(4).also { Random.nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(KEY, "HmacSHA256"))
        }
        val sig = mac.doFinal("$path|$ts|$nonce".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return mapOf(
            "X-Iron-Sig" to sig,
            "X-Iron-Ts" to ts,
            "X-Iron-Nonce" to nonce,
            "User-Agent" to "okhttp/4.12.0",
        )
    }
}
```

Usage: `app.get("$base/api/movies/show.php?id=8435", headers = OscarSign.headers("/api/movies/show.php"))`.

The hardcoded key (equivalent to the lazy derivation) is
`9ef3a33307a80297903ef62dfd7b840e8a558405a1acc875c5a24ac664781ae3`.

Before parsing, always send a random `_=<rand>` query param on detail calls to
bypass Cloudflare edge caching.

---

## 12. Suggested CloudStream mapping

| CloudStream | Endpoint |
|---|---|
| `getMainPage` | `api/v2/home.php` → `sections[]` + `banners[]` |
| `getSearch` | `api/search/all.php?q=` (or per-type `api/movies/?search=` etc.) |
| `quickSearch` | `api/search/suggest.php?q=` |
| `load` (movie) | `api/movies/show.php?id=` → `watch_links[]` |
| `load` (series) | `api/series/show.php?id=` → `seasons[]` → `api/episodes/?season_id=` |
| `load` (episode) | `api/episodes/show.php?id=` → `watch_links[]` |
| `load` (live) | `api/channels/show.php?id=` → `streams[]` |
| `load` (anime) | `api/anime/show.php?id=` → `api/anime/episodes/?season_id=` |
| `getFilterList` | `api/movies/filters.php`, `api/series/filters.php`, `api/channels/` filters |
| home “latest” rails | section `latest_episodes` + `api/episodes/latest.php` |

Playback: take `url`, fetch it, verify `#EXTM3U`, emit an HLS `ExtractorLink`
with `referer = null` and any UA.

---

## 13. Risks / things to re-check

* **Anti-theft `_notice` placeholder + attested `v3`.** The CDN returns a
  `files/_notice/hls/master.css` placeholder master (single variant pointing
  back at itself) for **non-attested** clients. Confirmed for every sampled
  title, `watch_links[]`, channel `stream_url`, and match stream, and for the
  same movie across plain / `app_version` / `X-Iron-Diag` / anonymous-`Bearer`
  requests — always the same `Al-Hekaya` notice object. This is NOT "server has
  no real media"; the official app plays real streams because it is a trusted
  attested app. Real playable URLs come from **`POST api/v3/resolve.php`**
  body `{t, cid, k, lid}` → `V3ResolveData{deep_link,url,quality,type,is_hls,
  server,tdm_guard,tamper_guard}`, and from attested VOD variants
  (`api/v3/movies|series|anime|episodes|anime-episodes|channels|matches|
  wrestling/show.php` = `getMovieDetailV3`, `getEpisodeDetailV3`,
  `getAnimeEpisodeDetailV3`, `getChannelDetailV3`, `getMatchDetailV3`, ...).
  `v3` requires `api/v3/devices/{challenge,register,token}.php`, ECDSA P-256
  AndroidKeyStore, hardware attestation, `api/v3/guard/{tamper_check,
  adblock_check,tdm}.php`, and `api/auth/tdm_entitlement.php`; `v3/resolve`
  without attestation → `403`. Non-attested callers also receive
  **anti-theft strings** on sensitive fields (e.g. match `home_team.name` =
  `"🚨 هذا المحتوى مسروق 🚨 حمل أوسكار تيفي"`, `logo = applogo`, `deep_link`
  on `watch_links[]` nulled). A non-attested provider can fully use the
  **catalogue** (§5–§7) but cannot obtain **real playable streams**.
* The `TDMuaHLS99` user-agent / `TDMuaHLS99` cookie in older notes is part of
  the TDM anti-download path (`tdm_guard` `dl_code`/`dl_link`,
  `tdm://premium`, `tdm_entitlement.php`, `api/v3/guard/tdm.php`), not a
  standalone key.
* `api/v2/home.php` banners vs `today_matches` team objects differ; cards'
  `home_team`/`away_team` may be `{name,logo}` objects rather than strings.
* The working signature depends on the APK signing certificate staying the
  same. If the app is re-signed (new cert), recompute `K` from the new
  `cert_sha256`.
* The signature is currently only path-bound; if the backend later signs the
  query string too, update the message to `"<path>?<query>|<ts>|<nonce>"`.
* `ts` must be real wall-clock. A provider on a device with a badly skewed
  clock will get 403s; use an NTP-ish offset or `Date` header correction if
  that becomes a problem.
* Domains rotate via the encrypted `domains.json`; keep the mirror list
  refreshable (or at least include all 8 known hosts).

---

## 14. Reproduction scripts (in this folder)

| File | Purpose |
|---|---|
| `selfsign.py` | derive `K`, sign arbitrary paths, probe endpoints |
| `qtest.py` | proof that the signature covers path only (not query) |
| `matrix.py` | header-caveat matrix (Diag optional, UA arbitrary) |
| `sweep.py` | endpoint status sweep with offline signing |
| `play.py`, `cdn.py` | content shapes + CDN/HLS verification |
| `schema.txt` | generated home/section/search/matches schema dump |
| `decrypt_domains.js` | decrypt `domains.json` |
| `samples/` | captured JSON responses |
