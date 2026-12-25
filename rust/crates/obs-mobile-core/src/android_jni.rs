//! JNI entry points used by the Android MediaProjection adapter.

use std::sync::{Mutex, OnceLock};
use jni::objects::JString;
use crate::engine::{ObsEngine, OutputConfig, SourceType};

use jni::objects::{JByteArray, JClass};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jfloat};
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
    let Some(frame) = capture().lock().ok().and_then(|mut state| state.take_latest()) else {
        return std::ptr::null_mut();
    };
    let frame = engine().lock().ok().map(|state| state.compose_active_scene(&frame)).unwrap_or(frame);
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



#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeComposeFrame(
    mut env: JNIEnv, _class: JClass, bytes: JByteArray, width: jint, height: jint, timestamp_ns: jlong,
) -> jbyteArray {
    if width <= 0 || height <= 0 || timestamp_ns < 0 || width > 4096 || height > 4096 {
        return std::ptr::null_mut();
    }
    let Ok(data) = env.convert_byte_array(&bytes) else { return std::ptr::null_mut(); };
    let Some(frame) = VideoFrame::new(width as u32, height as u32, PixelFormat::Rgba8888, timestamp_ns as u64, data) else {
        return std::ptr::null_mut();
    };
    if !frame.is_well_formed() { return std::ptr::null_mut(); }
    let composed = engine().lock().ok().map(|state| state.compose_active_scene(&frame)).unwrap_or(frame);
    let mut packed = Vec::with_capacity(8 + composed.data.len());
    packed.extend_from_slice(&composed.width.get().to_le_bytes());
    packed.extend_from_slice(&composed.height.get().to_le_bytes());
    packed.extend_from_slice(&composed.data);
    match env.byte_array_from_slice(&packed) {
        Ok(array) => array.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSetSourcePosition(
    _env: JNIEnv, _class: JClass, source_id: jlong, x: jfloat, y: jfloat,
) -> jboolean {
    if source_id <= 0 || !x.is_finite() || !y.is_finite() { return 0; }
    let Ok(mut state) = engine().lock() else { return 0; };
    if state.set_source_position(source_id as u64, x, y) { 1 } else { 0 }
}

#[unsafe(no_mangle)]
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSetSourceTransform(
    _env: JNIEnv, _class: JClass, source_id: jlong, x: jfloat, y: jfloat, width: jint, height: jint,
) -> jboolean {
    if source_id <= 0 || width <= 0 || height <= 0 || width > 4096 || height > 4096 { return 0; }
    let Ok(mut state) = engine().lock() else { return 0; };
    if state.set_source_transform(source_id as u64, x, y, width as u32, height as u32) { 1 } else { 0 }
}

pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSetSourceVisual(
    mut env: JNIEnv, _class: JClass, source_id: jlong, bytes: JByteArray, width: jint, height: jint,
) -> jboolean {
    if source_id <= 0 || width <= 0 || height <= 0 || width > 4096 || height > 4096 { return 0; }
    let Ok(data) = env.convert_byte_array(&bytes) else { return 0; };
    let Some(frame) = VideoFrame::new(width as u32, height as u32, PixelFormat::Rgba8888, 0, data) else { return 0; };
    if !frame.is_well_formed() { return 0; }
    let Ok(mut state) = engine().lock() else { return 0; };
    if state.set_source_visual(source_id as u64, frame) { 1 } else { 0 }
}

static OBS_ENGINE: OnceLock<Mutex<ObsEngine>> = OnceLock::new();
fn engine() -> &'static Mutex<ObsEngine> { OBS_ENGINE.get_or_init(|| Mutex::new(ObsEngine::new())) }

fn java_string(env: &mut JNIEnv, value: &JString) -> Option<String> {
    env.get_string(value).ok().map(|s| s.into())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeCreateScene(
    mut env: JNIEnv, _class: JClass, name: JString
) -> jlong {
    let Some(name) = java_string(&mut env, &name) else { return 0 };
    let Ok(mut state) = engine().lock() else { return 0 };
    state.create_scene(&name).unwrap_or(0) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeAddSource(
    mut env: JNIEnv, _class: JClass, scene_id: jlong, name: JString, kind: JString
) -> jlong {
    if scene_id <= 0 { return 0; }
    let (Some(name), Some(kind)) = (java_string(&mut env, &name), java_string(&mut env, &kind)) else { return 0 };
    let Some(kind) = SourceType::parse(&kind) else { return 0 };
    let Ok(mut state) = engine().lock() else { return 0 };
    state.add_source(scene_id as u64, &name, kind).unwrap_or(0) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeRemoveSource(
    _env: JNIEnv, _class: JClass, scene_id: jlong, source_id: jlong
) -> jboolean {
    if scene_id <= 0 || source_id <= 0 { return 0; }
    let Ok(mut state) = engine().lock() else { return 0 };
    if state.remove_source(scene_id as u64, source_id as u64) { 1 } else { 0 }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSetSourceEnabled(
    _env: JNIEnv, _class: JClass, source_id: jlong, enabled: jboolean
) -> jboolean {
    if source_id <= 0 { return 0; }
    let Ok(mut state) = engine().lock() else { return 0 };
    if state.set_source_enabled(source_id as u64, enabled != 0) { 1 } else { 0 }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSetOutputConfig(
    _env: JNIEnv, _class: JClass, width: jint, height: jint, fps: jint, bitrate: jint
) -> jboolean {
    if width < 0 || height < 0 || fps <= 0 || bitrate <= 0 { return 0; }
    let config = OutputConfig { width: width as u32, height: height as u32, fps: fps as u32,
        video_bitrate: bitrate as u32, ..OutputConfig::default() };
    let Ok(mut state) = engine().lock() else { return 0 };
    if state.set_output(config) { 1 } else { 0 }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSceneCount(
    _env: JNIEnv, _class: JClass
) -> jint {
    let Ok(state) = engine().lock() else { return 0 };
    state.scene_count().min(i32::MAX as usize) as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeRemoveScene(
    _env: JNIEnv, _class: JClass, scene_id: jlong
) -> jboolean {
    if scene_id <= 0 { return 0; }
    let Ok(mut state) = engine().lock() else { return 0 };
    if state.remove_scene(scene_id as u64) { 1 } else { 0 }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_eouser_obs_capture_NativeBridge_nativeSetActiveScene(
    _env: JNIEnv, _class: JClass, scene_id: jlong
) -> jboolean {
    if scene_id <= 0 { return 0; }
    let Ok(mut state) = engine().lock() else { return 0 };
    if state.set_active_scene(scene_id as u64) { 1 } else { 0 }
}
