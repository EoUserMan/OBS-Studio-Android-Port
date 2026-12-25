//! Rust-first core for the OBS Studio Android port.
//! This crate is an incremental replacement layer; it does not claim that
//! the upstream C/C++ OBS engine has already been fully rewritten.

#[cfg(target_os = "android")]
mod android_jni;

pub mod capture;
pub mod engine;
pub mod gpu;
pub mod media;
pub mod mixer;
pub mod pipeline;
pub mod render;
pub mod scene;

pub use capture::{CaptureError, CaptureState, CaptureStats, ScreenCapture};
pub use engine::{ObsEngine, OutputConfig, SourceType};
pub use gpu::{GpuBackend, GpuCapabilities, GpuConfig, GpuSelectionError, select_backend};
pub use media::{AudioFormat, AudioFrame, PixelFormat, VideoFrame};
pub use mixer::{AudioMixer, ChannelControl, Meter, MixerError};
pub use pipeline::{EngineState, Pipeline, PipelineError};
pub use render::{RenderError, Transform, composite_rgba};
pub use scene::{Scene, SceneError, SceneId, SceneItem, Source, SourceId, SourceKind};

/// ABI version exposed to the future Android JNI/NDK bridge.
pub const ABI_VERSION: u32 = 1;

#[unsafe(no_mangle)]
pub extern "C" fn obs_mobile_abi_version() -> u32 {
    ABI_VERSION
}
