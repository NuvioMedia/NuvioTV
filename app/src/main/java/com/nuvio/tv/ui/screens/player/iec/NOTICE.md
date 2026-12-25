This package implements app-packed IEC 61937 and Dolby MAT HDMI bitstream
passthrough for lossless audio (TrueHD, DTS-HD MA, DTS:X) and DTS core in
NuvioTV, distributed under GPL-3.0-only.

Key packing and AudioTrack behavior in this package is derived from or adapted
from upstream open-source implementations:

- **Kodi (`xbmc/xbmc`)**, licensed `GPL-2.0-or-later`:
  - TrueHD MAT frame packing (`TrueHdMatPacker.kt`), adapted from `PackerMAT.cpp`:
    - https://github.com/xbmc/xbmc/blob/master/xbmc/cores/AudioEngine/Utils/PackerMAT.cpp
  - IEC 61937 burst framing, byte swapping, and pause bursts (`Iec61937Packer.kt`), adapted from `AEPackIEC61937.cpp`:
    - https://github.com/xbmc/xbmc/blob/master/xbmc/cores/AudioEngine/Utils/AEPackIEC61937.cpp
  - Android `AudioTrack` IEC 61937 output, head/timestamp clock, and latency handling (`IecAudioTrack.kt`, `IecAudioTimestampClock.kt`), informed by `AESinkAUDIOTRACK.cpp`:
    - https://github.com/xbmc/xbmc/blob/master/xbmc/cores/AudioEngine/Sinks/AESinkAUDIOTRACK.cpp

- **LAV Filters** (Copyright (C) 2010-2021 Hendrik Leppkes / Nevcairiel), licensed `GPL-2.0-or-later`:
  - TrueHD seamless-branching `outputTiming` discontinuity detection and padding carry-forward in `TrueHdMatPacker.kt`, derived from `BitstreamMAT.cpp` (via Kodi's `PackerMAT.cpp`):
    - https://github.com/Nevcairiel/LAVFilters/blob/master/decoder/LAVAudio/BitstreamMAT.cpp

- **AndroidX Media3** (The Android Open Source Project), licensed `Apache-2.0`:
  - `AudioSink` / `ForwardingAudioSink` integration and timestamp plausibility gates in `IecAudioTimestampClock.kt`:
    - https://github.com/androidx/media

Upstream `GPL-2.0-or-later` and `Apache-2.0` code is compatible with this
project's `GPL-3.0-only` license.
