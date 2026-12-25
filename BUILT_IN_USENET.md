# Built-in Usenet sources

In **Settings → Integrations → Usenet streaming**, enable **Search built-in indexers**, add an NNTP
provider, and add a Newznab-compatible indexer. No stream addon is needed for
this source. Existing addon sources can still be used alongside it.

The first time a profile turns it on, here or on its row among the addons, a
notice explains that searches and downloads go directly from the device with
the user's own accounts: indexers and providers see the device's IP address,
keys and logins stay in the profile, and every search uses API hits on each
enabled indexer. **Turn on** accepts it and enables the source; **Cancel**
leaves it off. It is not shown again in that profile, and switching off never
asks.

**Usenet addon name** sets the title in the addon list and one shared source tab
for all Usenet results. Enter plain text such as `Nuvio Usenet`. Leave it blank
to group results by their formatted labels.

**Result label format** sets the label on each release. Use **Insert variable**
to build a format, or enter plain text to give every release the same label.

| Variable | Direct indexer | Through NZBHydra2 |
| --- | --- | --- |
| `{indexer.customName}` | Name entered in Nuvio | Name entered for Hydra in Nuvio |
| `{indexer.name}` | Advertised indexer name | Original indexer name reported by Hydra |
| `{indexer.aggregator}` | Empty | `NZBHydra2` |
| `{indexer.host}` | Advertised website host or API host | Hydra API host |
| `{indexer.url}` | Advertised website URL | Website URL reported by Hydra |
| `{indexer.tagline}` | Advertised tagline | Tagline reported by Hydra, if available |

The default is `{indexer.name}`, with the configured name as its fallback.
For example, `usenet {indexer.name}` can yield `usenet altHUB`.
An older `{indexer}` template still uses the name entered in Nuvio.
If a format resolves to an empty label, Nuvio uses the indexer name.

Providers accept a host, port, TLS setting, username, password and connection
allowance. Add multiple providers for missing-article failover. The existing
global maximum-connections setting can further limit their combined allowance.
When it does, providers of the highest priority get the limit first; each
lower-priority provider keeps one connection for failover, plus whatever the
higher ones cannot use.
For a private/local NNTP server, enable **Allow self-hosted servers** in the
performance settings.

## Import and export

Open **Settings → Integrations → Usenet → Import and export**. Choose
**Export Usenet settings** and select a backup type:

- **Settings only** saves a readable JSON file with search, filters, ranking
  (including custom rules) and playback settings. It omits providers, indexers,
  source-specific filters, custom labels and User-Agent overrides. Importing
  this file leaves those local values and the on/off switch alone. Check any
  free text you wrote in custom rules before sharing the file.
- **Include credentials** also saves the current profile's providers and
  indexers, including usernames, passwords, API keys, complete URLs, ordering,
  overrides and custom labels. The entire payload is encrypted. Enter and
  confirm a passphrase of 12–256 characters on the TV. Store it separately:
  a forgotten passphrase cannot be recovered.

Save or open the file with the TV's Android file picker, or choose **Use a
phone**. The QR code is for one transfer on the same trusted local network.
The TV serves the file directly over HTTP for up to three minutes; closing the
QR screen ends the session. A protected file stays encrypted in transit.
Enter the backup passphrase only on the TV, never on a web page.

If you're already using **Set up from phone**, choose **Import and export** in
the same linked phone page. Request either backup mode and approve it on the
TV, then download the file directly to your phone. To restore, choose a file
from the phone's storage and send it to the TV for review. You do not need a
second QR code. Full backups still use a passphrase entered only on the TV.
A request or download expires after three minutes. Each download can be
claimed once, and closing or leaving the TV editor revokes the transfer.

**Import Usenet settings** checks the file and shows what will change. After
unlocking an encrypted file you can still choose **Settings only**. A full
import **replaces** the current profile's sources and credentials, not those
of other profiles. Playback settings apply to the whole device. Access to
self-hosted servers needs separate approval if not already allowed. The
first-use notice still applies on a new profile. Cancel before confirming to
keep the current settings. Wrong passphrases, damaged or oversized files
(over 768 KiB) and unsupported versions are rejected without applying changes.

Neither backup includes Nuvio sign-in details, other profiles, addon URLs,
statistics or cache contents. The destination keeps its local addon order.
For version 1 the protected payload uses AES-256-GCM (random 12-byte nonce,
128-bit tag), with a key derived using PBKDF2-HMAC-SHA256 (600,000 iterations,
random 16-byte salt). On import the TV re-encrypts sources with its own
Android Keystore key before committing them together with playback settings.

## Set up from phone

**Set up from phone** shows a QR code. Scanning it with a phone on the same
network opens a page served by the TV, where providers and indexers can be added
or edited, and tested, with the phone's keyboard. Each save is applied on the TV
immediately. The **Formatter** tab edits the Usenet addon name and the result
label format, with a variable picker and an example preview for result labels.

- The link carries a random token created for that QR code. Requests without
  it are refused, and the server stops when the QR screen is closed or Usenet
  settings are left.
- Saved passwords and API keys are never sent to the phone, and neither is the
  query part of an indexer URL, which can hold keys. Leave a password or key
  blank when editing to keep the saved one. It is kept only for the server it
  was saved for: after changing a provider's host, port, TLS setting or
  username, or an indexer's URL or API path, enter it again, so a saved secret
  is never sent to another server.
- The page edits the profile that was active when the code was shown; it stops
  saving if the TV switches profile.
- Like the app's other phone setup pages, it uses plain HTTP on the local
  network, so use it on a trusted network.

Enabling, deleting and reordering sources stay on the TV.

## Source hierarchy

Every provider and indexer has a priority from 1 (highest) to 5. The list is
always ordered by priority; **Move up/down** changes the order within one
priority.

- **Providers with the same priority are load balanced.** Article traffic is
  shared by available connection capacity, then fails over through the rest of
  that priority in list order.
- **Lower-priority providers are backups.** They only receive articles that
  every higher-priority provider is missing or failed to serve, so a block
  account behind an unlimited one is only charged for those articles. They
  open no idle connections in advance.
- **Indexers are all searched by default**, and their results merged. Their
  priority only matters through two options, both off by default:
  - **Hide repeated releases** shows a release found by several indexers once:
    among copies that pass the filters, preferred languages come first, then
    indexer priority and list order. Names are compared ignoring case and punctuation.
  - **Search lower priorities only as fallback** searches equal priorities
    together and queries lower ones only when the higher ones produced no
    result that passes the filters (including when they failed). This saves
    API hits on limited indexers.

For providers, keep everything at priority 1 to balance them, or give each its
own priority for a strict preference order. Providers pass their priority to the
engine as `?priority=N` on the server URL. Lower values are preferred, and a
server without one counts as 0. Addon-supplied servers can use the same
parameter.

Indexers take a URL, an API path and an API key. The API path is appended to
the URL to form the Newznab endpoint; new indexers start with `/api`, which most
indexers use. A URL that already ends with the path is used as is, so a pasted
complete endpoint still works. Indexers saved before the field existed have an
empty path, since their URL is already the complete endpoint. Examples:

- `https://api.nzbgeek.info/` with path `/api`
- `http://hydra.local:5076` with path `/api`
- `http://prowlarr.local:9696/1` with path `/api` (the individual indexer's
  Newznab endpoint)
- An endpoint that is not under a path, such as a query-only URL: leave the
  path empty and enter the complete URL.

Usenet settings have separate **Search/API User-Agent** and **NZB download
User-Agent** fields. The first identifies built-in indexer searches, capability
checks and connection tests; the second identifies NZB downloads (grabs).
Both default to `Nuvio/<version>`, built from the installed version so it follows
every app update. Custom overrides are saved independently, for an indexer that
asks for one; **Reset to default**, or saving a field blank, resets only that
field. An existing shared override is carried over to both fields on upgrade.
NZBs from addons use the download setting unless the addon supplies its own
User-Agent. The engine keeps the User-Agent
when an indexer redirects the download to another host, and the NZB cache
ignores it, so a new version or User-Agent keeps cached NZBs.

Use **Test provider** to connect, negotiate TLS and sign in with the entered
settings before saving. It applies the same local-address rule as playback, and
reports unreachable hosts, TLS failures, rejected credentials and refused
connections (such as a reached connection limit) separately. Use **Test
indexer** to check an indexer's capabilities and API key: after the
capabilities, it makes a one-result search (one API hit), because many indexers
serve capabilities without checking the key. Each source can be edited,
disabled, deleted, reprioritized or reordered. Credentials are stored as AES-GCM
ciphertext protected by Android Keystore, separately for each profile. They
are device-local and are not included in account/profile synchronization.

### Tune connections

A saved provider's options include **Tune connections**. It runs only when
started there; playback never measures anything and only uses the saved port
and connection allowance. Nothing is saved until **Apply**. A run takes about
two minutes and has three steps:

1. **Connection limit.** It signs in eight connections at a time and keeps
   them open until the provider refuses one, up to 100 connections (or the
   allowance, when higher, up to 200). The connections that signed in are the
   account's limit at that moment, so other devices using the account lower it.
   After a partial batch it tries one more sign-in with the successful sessions
   still open. Only a repeated provider refusal confirms a limit. A transport
   failure leaves the limit unknown. A failed first batch is reported like
   **Test provider**.
2. **Port.** It measures the download speed with eight connections on the
   current port and, for a TLS provider, on 563 and 443. TLS providers are
   never moved to a plain port. Another port must be 10% faster than the current
   one to replace it. If ports opened different numbers of connections, the
   tuner compares them again at the lowest successful count.
3. **Connections.** On that port it measures 4, 8, 12, 16, 24, 32, 48, … up to
   the limit less a tenth (at least one), and stops after two steps that add
   less than 3%. It also measures the saved allowance when within the usable
   range. Before raising it, the tuner repeats the saved and proposed counts
   and requires a speed gain in both comparisons; readings are averaged. When
   no raise is possible (the proposed count is not above the saved one, or the
   saved one was not measured), nothing is repeated, since the result would be
   the same.

The recommended allowance is the current one, lowered to the limit less a
tenth when a limit was found and the allowance is above that, or raised when more connections measured clearly
faster (the fewest connections within 95% of the best speed). It is not lowered
otherwise: unused allowance costs nothing and gives seeks and slow periods
room.

The test data are the articles of a public 1 GB test NZB that SABnzbd keeps
for speed tests, downloaded from sabnzbd.org while the limit is checked. Each
step downloads for 8 seconds after a 1.5-second warm-up, with as many pipelined
requests per connection as the engine uses for the chosen performance profile
(2 for Low memory, otherwise 4). A step on a fast line ends early after 250 MB
once 3 seconds were measured. At the end of a step each connection sends QUIT
and reads the replies still due before it closes, for up to twice the time
they should take at the measured speed (3 to 15 seconds; 3 after **Stop**).
Some servers keep counting a connection closed in the middle of a reply for
minutes, so the next step or a rerun would be refused. The 2.5-second pause
between steps runs during that wait. A run downloads about 1 GB on a line of
about 100 Mbps. On a fast line with a high limit it can download several GB,
because each step reaches the 250 MB mark and the ladder climbs further. This
counts against a block account; the result shows how much. A provider that lacks the
test articles cannot be measured, and the run says so.

Each indexer has a **Search mode** in the TV editor and phone setup.
**Automatic** (the default) uses an ID when possible and tries the title if
the ID returns no matches. **Forced Query** always searches by title.
**Both** combines an indexer's ID and title matches,
even when the ID search succeeds. If the indexer has no supported ID, Both
uses the same title search as Forced Query. Repeated releases from that indexer
are shown once, before the result limit. **Hide repeated releases** also merges
copies across indexers.

ID searches use advertised movie/TV capabilities, preferring IMDb, then TVDB (TV
only, looked up through TMDB) and TMDB IDs.
Title searches use TMDB's title when available and fall back to the catalog title.
On indexers with general search, an episode query uses the show name and episode
number together (for example, `The Show S02E03`). Title searches drop accents
and apostrophes. Matching accepts both `Koenig` and `Konig` for umlauts and
treats `&` as `and`. A movie's release year may differ from the catalog year by one year,
which is common between festival and release dates.

A release must be named after the title, not after another title containing
it: *The Science of Interstellar* is not *Interstellar*, and *The Rookie Feds*
is not *The Rookie*. Only articles may come before a movie title, and nothing
may follow a series title before its episode or tags (country tags such as
`US` are allowed). Series names may keep a prefix the metadata title drops
(`Marvels.Daredevil`), except an article before a one-word title. A movie may
carry a subtitle before its year, which the year check then judges.

Each indexer has two title search filters under **Advanced** in the TV and phone editors.
**Reject conflicting IDs** is on by default. A title search drops a release when any
reported IMDb, TMDB or TVDB ID disagrees with the known ID from the same catalog,
even if the release name matches exactly. Results with no comparable IDs still go
through the usual title, year and episode checks. This applies to Forced Query,
Automatic’s title fallback and the title search in Both.

**Hide ambiguous title matches** is off by default. Enable it to check extra title words on any title
search, including Automatic's fallback and the title search in Both. For
example, a search for *House* can otherwise return *Full House*, and a search
for *Scream* (2022) can return *Scream VI* (2023). A known title or a matching
IMDb, TMDB or TVDB ID in the indexer's result can confirm the extra words.
Indexers sometimes omit these IDs, so enabling this can hide valid releases.
Episode and year checks still apply. The Usenet posting date measures upload age.

TMDB's original title is accepted as well, since foreign releases are often
posted under it. When the title search finds nothing either, the original title
is searched too (one more API hit, only in that case), unless it is written in
a non-Latin script.

Series searches require a season and episode, including season zero for
specials. Explicit numbering such as `Season.1.Episode.4` or `S01.Ep04` also
identifies a single episode. Contradictory episode filenames are removed; season packs remain
playable through the engine's episode selection. Unsupported media identifiers
without a TMDB mapping cannot be searched.

Anime catalog ids (`kitsu:`, `mal:`, `anilist:`, `anidb:`) are searched by an
IMDb id and numbering, taken from the first of these that gives them:

1. The title's own id, when it is an IMDb id (a title whose episodes carry
   catalog ids), with the episode's numbering on that title.
2. The meta's `imdb_id` with its `imdbSeason` and `imdbEpisode`, from the meta
   the details page loaded or, when it is no longer held, from the catalog's
   addon (up to 5 s).
3. Simkl's mapping of the catalog id: the meta's IMDb id, or Simkl's, and the
   episode's TVDB season and episode (up to 5 s; only with Simkl set up).

The catalog's own numbers are never used with an IMDb id: they restart with each
season's entry or run past a thousand, so an episode none of these maps is not
searched rather than searched as another one. The release keeps the numbering
it was searched by, and the engine picks its file in a pack by it, also when
the release is reused as the last link. IMDb and TMDB video ids are searched as
before and never look at the meta or Simkl.

The **Built-in Usenet** result group appears once every indexer answered,
independently of addon/plugin searches; if an indexer is slow, it shows what came
after 5 seconds and fills in from there. **Show results as each indexer answers**
(off by default, under Search results) updates the list as each indexer finishes
instead. Each result is named after its resolution and indexer, such as
`Usenet • 4K • geek`. Sort by resolution, size, age or indexer priority. Native Balanced, Best Quality, Smaller Files and 1080p / SDR profiles add quality tiers, release-group scores and conditional rules. Choose a preset and an optional preferred language on the TV, or edit and preview a custom profile from the phone setup page. Sorting applies only to this built-in Usenet group; addon-supplied NZBs and other sources keep their existing order. See [Native sorting profiles](docs/USENET_SORTING.md).

Open **Search results → Filters** to set rules for resolution, quality, encode, visual tags,
audio tags, audio channels, audio language, subtitle language or indexer. Each category has four lists.

- **Required** keeps releases matching any selected value.
- **Excluded** hides a release with any selected tag. For audio and subtitle languages, every
  reported language for that track type must be excluded. An English and Dutch release stays
  eligible when you exclude only English.
- **Included** keeps a match through the other category rules and the size, age and quality
  limits. Password checks, custom profile rules, duplicate handling and the result limit still apply.
- **Preferred** sets the order of values within one category. For example, put Dutch above English.

Open **Sort priority** to choose which category wins first. If audio language is first and
resolution second, a Dutch 720p release can beat an English 2160p release. Put resolution
first to reverse that choice. Size, age and indexer priority can also break ties. Within each
playback availability group, your chosen sort or profile resolves the remaining ties.

The TV remote can move an item directly to a position. **Edit sorting from phone** offers the
same lists, reorder buttons and a preview for sample release titles. Phone changes take effect
when you save. Existing language choices and the previous sort carry over.

Audio and subtitle languages are read separately from Newznab metadata. Release
names can also supply audio language hints and tags such as **Dual Audio**, **Multi**
and **Dubbed**. A multi-subtitle label applies to subtitles. **Original** matches a
language that agrees with the title’s original language from TMDB. **Unknown** matches
when Nuvio has no language or tag for that track type.

Filters cover minimum resolution, maximum size, maximum age, CAM/screener
releases, full Blu-ray/DVD discs (off by default: a Blu-ray disc plays from its feature clip; remuxes always show) and result count. Passworded NZBs are always excluded. Unknown sizes
or dates are excluded when their corresponding maximum filter is enabled.
Duplicate download URLs are removed while alternative indexer URLs remain
available for playback fallback. Each result's name describes the video as its
release name gives it: resolution, streaming service, quality, Dolby Vision and
HDR, codec and, with a ranking profile, its quality tier
(`4K Remux • DV HDR10+ • HEVC • T1`). Below it come the release name and the
details: the main audio track, the languages named (two at most, then how many
more), the size, the bitrate (the size over the runtime of the meta the details
page holds; nothing is fetched for it), age and indexer. Tags are read from the
year, episode or resolution on, so words of the title are not taken for tags.
With size badges on, a single video's size is left to its badge. **Show release
names** (on by default) can hide the release name; the release group, without
what reposts add after it, then ends the details.
**Use Debrid formatting** (off by default) shows results with the name and
description templates of **Connected Services → Formatting** instead, the ones
Debrid sources use; the web editor there works without a Debrid account. The
template fields are read from the release name (title, year, episode,
resolution, quality, HDR/Dolby Vision, audio, channels, languages, edition,
release group), plus its size, age (`{stream.age}`), bitrate
(`{stream.bitrate}`), quality tier (`{stream.tier}`) and indexer, with
`{stream.type}` `usenet`. The default templates show the service alone for these
results, without Debrid's "Instant" and "Ready". A template that renders
nothing keeps the usual text.
A season pack is labelled `SEASON PACK` and its size reads "(whole season)" (or
"(whole pack)" for several seasons): the episode that plays is one file of it.
For a single-season pack the season's episode count on TMDB, asked once per
search and only when such a pack is found, gives an episode's share: the size
badge shows it, the details read "9.60 GB whole season (~1.60 GB per episode)",
and the maximum size filter and size sorting use it. The list never waits for
the count; it is arranged again when the count comes, and without it the whole
size is used.

Searches have a 25-second timeout per request. **Default fetch limit** starts
at **200** results per query. In an indexer's **Edit** form on the TV or phone,
**Fetch limit** can inherit that setting or select **100**, **200**, **500**,
**1000**, or **Unlimited**. A saved global fetch value is retained;
settings without a saved choice now use 200. The optional global **Auto** mode
retains its previous behavior: at least 200, matching **Maximum results** when
higher, or 1000 when the display limit is disabled.

The fetch limit applies separately to each query (including episode, season,
and fallback queries) before matching, filtering, and sorting. **Maximum
results** is the combined display limit after those steps, still **50** by
default. Changing it does not affect an explicit fetch limit. NZBHydra2 counts
as one indexer: Nuvio pages through its combined results, not separately through
each upstream indexer. Unlimited can therefore expose releases beyond Hydra's
first 200 results for Nuvio to filter and rank.

Pages request up to 100 items, respecting the indexer's smaller advertised page
size and the remaining finite allowance. Each page is an API request to that
endpoint; Hydra's caching determines whether it needs more upstream requests.
A short page does not end a search while the indexer reports more. Without a
reported total, a short page ends it. Empty or repeated pages also stop fetching,
and a later request failure retains the results already read. Unlimited has no
configured result cap; it can use more API requests, memory, and time, and can
be cancelled. Changing a fetch limit also changes the season cache key.

NZBs are fetched only when the existing playback or opt-in prefetch path needs
them. Failed indexers do not cancel successful sources. Configuration changes
invalidate the stream search session cache.

### Unplayable and available releases

A release whose articles are gone from the providers (NNTP 430), damaged, or
past the missing-article limit fails every attempt the same way, and only after
its NZB has been downloaded again. The app remembers such releases, whether the
failure came from opening, a prefetch or playback, and then lists them last in
the **Built-in Usenet** group with an `UNAVAILABLE` label. They stay selectable,
and automatic fallback skips them. A list already on screen or in the search
cache is rearranged as soon as a release is added.

Releases that showed their first frame are kept as well, for two weeks, and
labelled `AVAILABLE`: their articles were there with these providers, and their
NZB is usually cached, so they open in about a second. For a season pack this
also labels the pack in its other episodes. **Show available releases first**
(off by default, under Search results) lists them before the others whatever the
sort, so a click on the first result and automatic fallback reach them first;
off, they keep their place. A later failure replaces the label with
`UNAVAILABLE`, and a release played again within a day is not written again.

The list is stored on the device, shared by all profiles, and cleared by an
account reset. An entry is keyed by a hash of the NZB URL, exact within one
indexer, and by a hash of the title and the size in megabytes, so the same upload
from another indexer is recognised even when one indexer rounds sizes. No URL,
key or credential is stored. Another provider may still hold the articles: an
entry only applies with the same provider addresses, and expires after 30 days.
Logcat shows one `UsenetPrepare` line per source preparation (source, release,
time, failure) and a `UsenetUnplayable` line per remembered release; URLs in
messages keep only their host.

## Saving indexer API hits

- **Search results** are reused for 15 minutes by the stream search session
  cache. They are not kept longer, so new releases show up.
- **Seasons:** an episode searched by ID is always searched on its own
  (`season` and `ep`), since a long-running series has more releases per
  season than a search reads. Its whole season (no `ep`) is also searched, at
  the same time, once for the following episodes, which reuse that result for
  2 hours, in memory only: it finds the season packs, which episode searches
  do not return. Only explicitly numbered releases (`S01E02`, `1x02`, season
  packs) are taken from it, since an obfuscated name could be any episode. An
  indexer that rejects season-only searches (Newznab 200-203, or an HTTP 4xx
  other than 401, 403, 408 and 429) is not asked again for 2 hours. Any other
  failure, such as a timeout, an unreachable indexer or a server error, only
  leaves the packs out of that search; the next episode asks again.
- **Capabilities** (`t=caps`) are stored on the device for 7 days and survive
  restarts. An edited URL or API key fetches them again. When a refresh fails,
  the expired copy is used. **Test indexer** always makes a live request.
- **Limits:** an indexer that throttles (HTTP 429) or reports a spent quota
  (Newznab error 500/501) is paused without further requests: for its
  `Retry-After`, otherwise 60 seconds for throttling (at most 15 minutes) and
  30 minutes for a spent quota. A response announcing zero remaining API hits
  or grabs (`X-RateLimit-Daily-Remaining`, `x-api-remaining`,
  `X-DNZBLimit-Daily-Remaining`, `x-grab-remaining`) pauses it for 15 minutes.
  Pauses survive restarts. A paused indexer counts as failed; with fallback
  search on, lower priorities are searched instead.
- **Status:** each indexer row in settings shows a pause ("Paused until 18:30")
  or the category of the last failed request: API key rejected (Newznab
  100-102, HTTP 401/403), could not reach the indexer, or unexpected response.
  The next successful request clears it, and so does editing the URL or key.
  Raw error messages are never shown, since they could contain the key.
  Otherwise, when the indexer reports them in those headers, the row shows the
  API hits and grabs left for today and when they were reported ("42 API hits
  left, 8 grabs left (as of 14:05)"). Counts older than 24 hours are hidden,
  since the indexer's daily quota has reset since then. Only searches update
  the counts: NZBs are downloaded by the engine, so grabs made since the last
  search are not yet subtracted.
- **NZBs** are cached by the engine for 14 days, so playing a release again does
  not grab it again.

This state is device-local, keyed by a hash of the endpoint and key, and holds
no credentials.

### Source statistics

**Diagnostics** shows a card per indexer: searches (failed, or skipped while
paused), how often an answered search found releases and how many on average,
API requests sent (all of them: searches, further pages, capabilities, key
checks) and how many were refused for a limit or failed, the average response
time, NZB downloads that opened, and how many of its releases played or failed
for good. An NZB served from the NZB cache is not a download, and neither is one
for a release that fails to open; a release that fails for good counts as
unavailable. The grabs left that the indexer itself reports are on its row in
the sources list. A release counts for the indexer whose search listed it in
this session, or whose key its reused link names, and a release's played or
unavailable result counts at most once every 12 hours.

A card per provider shows the articles it served, its completion (the share of
the articles asked of it that it had, with the missing ones), other errors, the
data downloaded, its average time to first byte, and the sessions that used it
and how many of them failed to open because of it; with **Statistics content**
on movies or shows, these are the movies or episodes it served. The engine
reports these when a session closes, and with the failure of an open it refuses,
so the articles missing from a release that could not open count against the
provider's completion. Such an open failed because of a provider only when that
provider lacked or broke an article and the release failed for missing or
damaged articles; a password, a compressed archive or a blank release is no
provider's failure, and an open refused before any article was asked for, such
as for an NZB too large to read, does not count for any provider. A session the
engine never closes, because the engine itself stopped, is not counted.

Bars compare the indexers' releases played and NZB downloads, and the providers'
articles served. **Statistics period** chooses the last 7 days, the last 30 days
(default) or all time; **Statistics content** chooses all, movies or shows.
Capabilities requests and key checks belong to neither, so they count under all
only.

Counts are kept per day for 30 days and in total, are stored on the device in
one place for all profiles, and are cleared by **Reset statistics** or an
account reset. Each source's counts are kept under its id, so an edited source,
such as an indexer with a new API key or a provider with another server or
username, keeps them; no URL, key, password or name is stored. A source unused
for 180 days is forgotten. Counts are written at most every 5 seconds and when
the app leaves the foreground.

Protocol references (implementation is native Kotlin):

- [Newznab Web API](https://newznab.readthedocs.io/en/latest/misc/api.html)
- [AIOStreams Newznab source](https://github.com/Viren070/AIOStreams/blob/main/packages/core/src/builtins/newznab/addon.ts)
