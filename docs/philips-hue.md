# Philips Hue playback lighting

NuvioTV can recall Philips Hue scenes as you start, pause, resume, and stop playback.

## Setup

1. Open **Settings -> Integrations -> Philips Hue**.
2. Select **Connect Hue Bridge**.
3. Pick a bridge found on the local network, or enter its IP address (for example `192.168.1.2`).
4. Press the physical link button on the Hue Bridge when prompted. Pairing can take up to 60 seconds.
5. Once scenes load, select a scene for any of the four triggers.

Scenes are the standard scenes from your Hue app, grouped by room/zone in the picker. Smart scenes are not listed.

## Triggers

| Trigger | When it fires | Default transition |
|---|---|---|
| Start | First play of a title, once the first video frame is ready | 3.0 s |
| Pause | Playback pauses (including pausing to the background) | 2.0 s |
| Play | Playback resumes after a pause | 2.0 s |
| Stop | Playback stops, the player is exited, or a title ends | 3.0 s |

- Selecting **Off** for a trigger disables it. The previously selected scene is kept so it can be picked again.
- Each trigger has its own transition time (0 - 60 s, in 0.5 s steps). `Instant` sends `duration: 0`.
- **Refresh** reloads scenes from the bridge. **Disconnect Hue Bridge** removes the pairing and all trigger choices from this TV.
- If the player auto-plays the next episode, the normal stop then start events fire, so the Stop and Start scenes can briefly run back to back.

## How it works

- Pairing and scene queries use the local Hue API v2 (CLIP v2) over HTTPS:
  - `GET /clip/v2/resource/scene`, `/room`, `/zone`
  - `PUT /clip/v2/resource/scene/{id}` with `{"recall":{"action":"active","duration":<milliseconds>}}`
- Bridge credentials and trigger settings are stored in a device-local DataStore (`hue_settings`), shared by every profile on the TV and never synced.
- The bridge uses a self-signed/Signify certificate, so `HueModule` supplies a dedicated local OkHttp client that trusts the bridge and has short timeouts. Hue cloud discovery (`https://discovery.meethue.com`) uses the normal validating client.
- `HuePlaybackCoordinator` listens to the same player transitions that feed Stremio tracking add-ons, but derives four distinct events (`STARTED`, `PAUSED`, `RESUMED`, `STOPPED`). A start before the first frame is held until the frame is rendered so failed or buffering streams do not change the lights.
- Recalls run off the playback path through a conflated channel: if the bridge is slow or offline, playback is unaffected and the latest lighting state wins.
- A revoked key (`401`) marks the bridge as needing re-pairing. A deleted scene (`404`) triggers a scene-list refresh; once the list confirms it is gone, later recalls skip it and the picker marks it as unavailable.

## Limitations

- Scene automation only; Hue Entertainment/Ambilight streaming is not implemented.
- One bridge per TV.
- The bridge must be reachable from the TV on the local network. Cloud discovery requires internet access, but manual IP entry works without it.
- If NuvioTV is force-stopped, the Stop scene cannot be sent.
