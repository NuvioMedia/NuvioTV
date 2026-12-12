# FFmpeg Decoder Downmix

This repo supports two build modes for the patched FFmpeg decoder:

## Default mode

The app uses the patched prebuilt AAR in `app/libs/lib-decoder-ffmpeg-release.aar`.

This is the default. No local FFmpeg source tree is required.

## Local development mode

Use the source module `:ffmpeg-decoder-downmix` only when you need to rebuild or modify the patched decoder.

Enable it with one of:

- Gradle property: `-PuseLocalFfmpegDecoder=true`
- Environment variable: `USE_LOCAL_FFMPEG_DECODER=true`
- `local.properties`: `USE_LOCAL_FFMPEG_DECODER=true`

When local development mode is enabled, you must also provide:

- `FFMPEG_SOURCE_DIR`
- `FFMPEG_BUILD_DIR`

These can be set in `local.properties` or environment variables. See `local.example.properties`.

## Typical workflow

1. Build and test normally with the prebuilt AAR.
2. Switch on `USE_LOCAL_FFMPEG_DECODER` only when working on native decoder changes.
3. Rebuild the patched AAR after validating local decoder changes with `:ffmpeg-decoder-downmix:assembleRelease`.
4. Replace `app/libs/lib-decoder-ffmpeg-release.aar` with `ffmpeg-decoder-downmix/build/outputs/aar/ffmpeg-decoder-downmix-release.aar`.

## Reproducing the patched FFmpeg source (E-AC-3 5.1/7.1)

The prebuilt AAR includes the E-AC-3 dependent-substream 7.1 encoder patch in
`patches/0001-eac3-7.1-dependent-substream.patch` (based on FFmpeg PR 21668 by
Nomis101/ShortKatz plus channel-mapping, bit-allocation, and ATSC A/52 Annex E.3.8.5
`compre=1` fixes).

To prepare the exact FFmpeg source tree from the repository root:

```sh
git clone --filter=blob:none --no-checkout https://github.com/FFmpeg/FFmpeg.git ffmpeg-decoder-downmix/src/main/jni/ffmpeg
git -C ffmpeg-decoder-downmix/src/main/jni/ffmpeg checkout c352a9ab022b945307f1ad5d35575f695a13c2ca
git -C ffmpeg-decoder-downmix/src/main/jni/ffmpeg apply ../../../../patches/0001-eac3-7.1-dependent-substream.patch
```

Then run `ffmpeg-decoder-downmix/src/main/jni/build_ffmpeg.sh` (which enables both
`ac3` and `eac3` encoders) and assemble `:ffmpeg-decoder-downmix:assembleRelease`.
Java and native JNI sources must always be rebuilt together.
