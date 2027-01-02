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

## Rebuilding the native audio libraries

The bundled AAR uses FFmpeg `n7.0.2` and NDK `29.0.14206865`. With FFmpeg checked out
at `src/main/jni/ffmpeg`, run the following from this module on Linux.

```sh
bash src/main/jni/build_ffmpeg.sh "$PWD/src/main" "$ANDROID_NDK_HOME" linux-x86_64 24 \
    vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd
```

The script applies `dca-xll-missing-core.patch` to the FFmpeg checkout before building.
It classifies an XLL frame whose residuals require a missing DTS core as invalid input.
Media3 skips the damaged frame and keeps the decoder running. Rebuild the static libraries
in `ffmpeg/android-libs` before assembling the AAR to include this change.

## Typical workflow

1. Build and test normally with the prebuilt AAR.
2. Switch on `USE_LOCAL_FFMPEG_DECODER` only when working on native decoder changes.
3. Rebuild the patched AAR after validating local decoder changes with `:ffmpeg-decoder-downmix:assembleRelease`.
4. Replace `app/libs/lib-decoder-ffmpeg-release.aar` with `ffmpeg-decoder-downmix/build/outputs/aar/ffmpeg-decoder-downmix-release.aar`.
