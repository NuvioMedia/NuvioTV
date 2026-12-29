# Philips Hue playback lighting

NuvioTV can recall Philips Hue scenes as you play, pause, reach the credits, and stop playback.

## Setup

1. Open **Settings -> Integrations -> Philips Hue**.
2. Select **Connect Hue Bridge**.
3. Pick a bridge found on the local network, or enter its IP address (for example `192.168.1.2`).
4. Press the physical link button on the Hue Bridge when prompted. Pairing can take up to 60 seconds.
5. Once scenes load, select an action for any of the four triggers.

Scenes are the standard scenes from your Hue app. The trigger action picker is room-first: choose a room or zone (or Off), then pick one of that area's scenes or its fade-off action. This keeps the list short even on bridges with many scenes. Smart scenes are not listed.

## Triggers

| Trigger | When it fires | Default transition |
|---|---|---|
| Play | Playback starts (once the first video frame is ready) or resumes after a pause | 3.0 s |
| Pause | Playback pauses (including pausing to the background) | 2.0 s |
| Credits | Playback reaches the start of end credits or an outro marker | 3.0 s |
| Stop | Playback stops, the player is exited, or a title ends | 3.0 s |

- **Credits** uses the existing Skip Intro marker pipeline, so community timestamps from IntroDB / AniSkip / AnimeSkip and Matroska chapter titles (`Credits`, `End Credits`, `Ending`, `ED`) are all supported. Detection uses the merged markers (`movie-credits`, `outro`, `ed`, `mixed-ed`) and fires once per playback when the playhead enters the credits/outro segment. Keep **Skip Intro** enabled (the default) so markers are loaded; post-credits scenes do not re-trigger the Credits action.

- Selecting **Off** for a trigger disables it. The previously selected action is kept so it can be picked again.
- Each trigger can either recall a Hue scene or **fade all lights off** in a chosen room or zone. Scene actions use the Hue v2 scene API; fade-off actions send `on: false` with the trigger's transition duration to the room/zone grouped light, so lights dim to off instead of switching abruptly.
- Each trigger has its own transition time (0 - 60 s, in 0.5 s steps). `Instant` sends `duration: 0`.
- **Refresh** reloads scenes from the bridge. **Update bridge address** moves the existing pairing to a new IP/hostname without erasing scene choices, schedule, or filters (useful after a DHCP change). **Re-pair or change bridge** pairs again in place without clearing those settings. **Disconnect Hue Bridge** removes the pairing and all Hue settings from this TV.
- If the player swaps sources, switches engines, or rebuilds its renderer for the same title, the Stop scene is suppressed so the room does not flash off while the new player prepares. If the player auto-plays the next episode, the normal stop then play events fire, so the Stop and Play scenes can briefly run back to back.

## Schedule and filters

The defaults leave the feature always active for every media type. All rules are evaluated before a scene recall, and an active playback can light up when the window opens.

### Active window

- **Always active** (default) - no time restriction.
- **Fixed times** - active from the start time until the stop time using 24-hour local time. Start and stop are entered in one-minute steps. A start after the stop wraps past midnight, and equal times mean all day.
- **Sunset to morning** - active from the Hue Bridge home's sunset time plus a sunset offset (-120 to +120 minutes, 5-minute steps; default -30) until the morning stop time (default 08:00). The bridge's geolocation sunset is refreshed at most once per local day; recent days are cached so the after-midnight tail of a window uses the previous day's sunset when the offset crosses midnight. A network failure is retried with backoff while the most recent cached day is used; if the bridge has no geolocation configured, the window falls back to 19:00 until the next refresh or day.
- **Activate during playback** (default on) - if the active window opens while playback is already running, the scene for the current state is applied once: Play while playing, Pause while paused. The media filters still apply. Closing the window does not recall a scene; it only stops later triggers from changing lights, except that Stop can still restore the room if this playback already applied a scene. The opening-window watcher is suspended while the app is in the background.
- **Skip window when a light is on** (default off) - outside the active window, still apply the trigger if any light in its selected scene is currently on (for fade-off actions, if the selected room/zone grouped light is on). This mirrors the Kodi Hue add-on's "skip time check if a light is already on" option. Media filters and the minimum-length rule still apply, and a bridge lookup failure simply does not bypass the window.

### Media filters

Each category can be switched off independently:

- **Movies** - content type `movie`.
- **Shows and episodes** - series-like content types (`series`, `tv`, `show`, `tvshow`, `anime`) or any title carrying season/episode metadata.
- **Live TV and other videos** - channels and any other content type.

**Minimum length** (default 0 = Off, up to 300 minutes in one-minute steps) skips media shorter than the threshold. Duration must be known: a title with no reported duration is skipped while the threshold is above zero. Durations are compared in milliseconds, so a 29:59 title does not pass a 30-minute threshold.

## How it works

- Pairing and scene queries use the local Hue API v2 (CLIP v2) over HTTPS:
  - `GET /clip/v2/resource/scene`, `/room`, `/zone`, `/grouped_light`, `/geolocation`
  - `GET /clip/v2/resource/light` and `/grouped_light/{id}` for the skip-window light-state check
  - `PUT /clip/v2/resource/scene/{id}` with `{"recall":{"action":"active","duration":<milliseconds>}}`
  - `PUT /clip/v2/resource/grouped_light/{id}` with `{"on":{"on":false},"dynamics":{"duration":<milliseconds>}}` for fade-off actions
- Bridge credentials, trigger choices, schedule, and media filters are stored in a device-local DataStore (`hue_settings`), shared by every profile on the TV and never synced.
- The bridge uses a self-signed/Signify certificate, so `HueModule` supplies a dedicated local OkHttp client that trusts the bridge and has short timeouts. Hue cloud discovery (`https://discovery.meethue.com`) uses the normal validating client.
- `HuePlaybackCoordinator` listens to the same player transitions that feed Stremio tracking add-ons, but maps them to three lighting events (`PLAYING`, `PAUSED`, `STOPPED`). A play before the first frame is held until the frame is rendered so failed or buffering streams do not change the lights. The activation policy (`HueActivationPolicy`) gates recalls using the schedule and media filters; a 15-second schedule watcher runs only while playback is active and a window is enabled.
- The Credits trigger is fed by the existing merged skip intervals (IntroDB / AniSkip / AnimeSkip and Matroska chapter titles). The player watches the playhead against the merged content-end segment and notifies once per playback while playing, before any automatic skip runs, so auto-skipping credits does not lose the lighting transition.
- Recalls run off the playback path through a conflated channel: if the bridge is slow or offline, playback is unaffected and the latest lighting state wins. Busy bridge responses (`429`/`503`) are retried briefly.
- A revoked key (`401`/`403`) marks the bridge as needing re-pairing. A deleted scene (`404`) refreshes the scene list in the background; once the list confirms it is gone, later recalls skip it and the picker marks it as unavailable.
- Short error/placeholder clips do not trigger scenes; live streams whose reported duration is only the live window are not mistaken for placeholders. A manual pause before the first frame clears the pending Play so the next play still lights the room.
- Older prototype data that stored a separate Start trigger is migrated into Play on read, and the next Play setting change persists that migration.

## Limitations

- Scene automation only; Hue Entertainment/Ambilight streaming is not implemented.
- One bridge per TV.
- Schedule and filters use the TV's local timezone for clock times; sunset comes from the Hue Bridge home's configured location.
- The bridge must be reachable from the TV on the local network. Cloud discovery requires internet access, but manual IP entry works without it.
- If NuvioTV is force-stopped, the Stop scene cannot be sent.
