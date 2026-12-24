//! JNI entry points used by the Android MediaProjection adapter.

use std::sync::{Mutex, OnceLock};

use jni::objects::{JByteArray, JClass};
use jni::sys::{jboolean, jbyteArray, jint, jlong};
use jni::JNIEnv;

use crate::capture::ScreenCapture;
use crate::media::{PixelFormat, VideoFrame};

static CAPTURE: OnceLock<Mutex<ScreenCapture>> = OnceLock::new();

fn capture() -> &'static Mutex<ScreenCapture> {
    CAPTURE.get_or_init(|| Mutex::new(ScreenCapture::default()))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeStart(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    let Ok(mut state) = capture().lock() else { return 0 };
    state.grant_permission();
    if state.start().is_ok() { 1 } else { 0 }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeStop(
    _env: JNIEnv,
    _class: JClass,
) {
    if let Ok(mut state) = capture().lock() {
        state.stop();
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSubmitFrame(
    mut env: JNIEnv,
    _class: JClass,
    bytes: JByteArray,
    width: jint,
    height: jint,
    timestamp_ns: jlong,
) -> jboolean {
    if width <= 0 || height <= 0 || timestamp_ns < 0 {
        return 0;
    }
    let Ok(data) = env.convert_byte_array(&bytes) else { return 0 };
    let Some(frame) = VideoFrame::new(
        width as u32,
        height as u32,
        PixelFormat::Rgba8888,
        timestamp_ns as u64,
        data,
    ) else {
        return 0;
    };
    let Ok(mut state) = capture().lock() else { return 0 };
    if state.submit(frame).is_ok() { 1 } else { 0 }
}


#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeTakeLatest(
    mut env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    let Ok(mut state) = capture().lock() else { return std::ptr::null_mut() };
    let Some(frame) = state.take_latest() else { return std::ptr::null_mut() };
    if frame.format != PixelFormat::Rgba8888 {
        return std::ptr::null_mut();
    }
    let mut packed = Vec::with_capacity(8 + frame.data.len());
    packed.extend_from_slice(&frame.width.get().to_le_bytes());
    packed.extend_from_slice(&frame.height.get().to_le_bytes());
    packed.extend_from_slice(&frame.data);
    match env.byte_array_from_slice(&packed) {
        Ok(array) => array.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
