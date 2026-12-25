This module is based on the AndroidX Media3 `decoder_ffmpeg` extension,
originally licensed under Apache-2.0.

Additional downmix behavior in this module was adapted from Kodi (`xbmc/xbmc`),
including the FFmpeg/AudioEngine handling of:

- center mix defaults and metadata offsets
- explicit output channel layout selection for downmix
- downmix normalization behavior
- linked-channel peak limiting after downmix

Provenance summary:

- Base implementation: AndroidX Media3 FFmpeg decoder extension
- Downmix behavior source: Kodi (`xbmc/xbmc`), licensed `GPL-2.0-or-later`
- Reference files: `ActiveAEResampleFFMPEG.cpp`, `ActiveAE.cpp`, and
  `Utils/AELimiter.cpp`
- Reference snapshots:
  - https://github.com/xbmc/xbmc/blob/9746df6d7de2503047417099e2dcd8ec5276db40/xbmc/cores/AudioEngine/Engines/ActiveAE/ActiveAEResampleFFMPEG.cpp
  - https://github.com/xbmc/xbmc/blob/9746df6d7de2503047417099e2dcd8ec5276db40/xbmc/cores/AudioEngine/Engines/ActiveAE/ActiveAE.cpp
  - https://github.com/xbmc/xbmc/blob/9746df6d7de2503047417099e2dcd8ec5276db40/xbmc/cores/AudioEngine/Utils/AELimiter.cpp

This project is distributed under GPL-3.0. The modified decoder module is
distributed with this project under GPL-3.0-only, while preserving the
original AndroidX Media3 Apache-2.0 notices for the upstream base code.
Kodi code available under `GPL-2.0-or-later` is compatible with GPL-3.0.

Optional E-AC-3 7.1 encoding uses the FFmpeg candidate patch from PR 21668
(Nomis101/ShortKatz), with additional local channel-mapping, bit-allocation,
and ATSC A/52 Annex E.3.8.5 dependent-substream corrections stored in
`patches/0001-eac3-7.1-dependent-substream.patch` (base FFmpeg commit
`c352a9ab022b945307f1ad5d35575f695a13c2ca`).
