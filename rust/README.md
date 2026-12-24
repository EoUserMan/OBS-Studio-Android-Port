# Rust Android Port

This directory contains the Rust-first replacement layer for the OBS Studio Android port.

## Current implementation

- `obs-mobile-core`: scene/source model, validated audio/video frame containers, capture-pipeline lifecycle and a small C ABI version function.
- Release profile is configured for LTO, one codegen unit, symbol stripping and abort-on-panic.
- The core intentionally has no third-party dependencies yet.

## Android direction

The Android application layer will connect Android's supported capture and media APIs to this core:
- MediaProjection for user-approved screen capture.
- AudioRecord for permitted audio capture.
- MediaCodec for hardware video encoding where supported.
- JNI/NDK bridge between Android lifecycle and Rust.

This is an incremental port. The imported upstream OBS C/C++ implementation remains present as the reference and compatibility source while Rust replacements are implemented and tested. It is not yet a complete OBS engine or an installable Android app.

## Build and test

From this directory:

```sh
cargo test --workspace
cargo check --workspace
```
