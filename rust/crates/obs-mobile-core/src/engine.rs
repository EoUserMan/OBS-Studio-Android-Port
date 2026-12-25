//! Native OBS Android application state. UI adapters must treat this engine as the
//! source of truth for scenes, sources and output configuration.
use std::collections::BTreeMap;
use crate::mixer::{AudioMixer, ChannelControl, Meter, MixerError};
use crate::media::{PixelFormat, VideoFrame};
use crate::render::{composite_rgba, Transform};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceType { Screen, Camera, Image, Video, Text, Browser, AudioInput, AudioOutput }

impl SourceType {
    pub fn parse(value: &str) -> Option<Self> {
        Some(match value {
            "screen" => Self::Screen, "camera" => Self::Camera, "image" => Self::Image,
            "video" => Self::Video, "text" => Self::Text, "browser" => Self::Browser,
            "audio_input" => Self::AudioInput, "audio_output" => Self::AudioOutput,
            _ => return None,
        })
    }
}

#[derive(Debug, Clone)]
pub struct NativeSource {
    pub id: u64, pub name: String, pub kind: SourceType, pub enabled: bool,
}

#[derive(Debug, Clone)]
pub struct NativeScene {
    pub id: u64, pub name: String, pub sources: Vec<u64>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OutputConfig {
    pub width: u32, pub height: u32, pub fps: u32, pub video_bitrate: u32,
    pub audio_bitrate: u32,
}

impl Default for OutputConfig {
    fn default() -> Self {
        Self { width: 0, height: 0, fps: 30, video_bitrate: 2_500_000, audio_bitrate: 128_000 }
    }
}

impl OutputConfig {
    pub fn validate(self) -> bool {
        (self.width == 0 && self.height == 0 || (self.width >= 320 && self.height >= 240 && self.width <= 3840 && self.height <= 2160))
            && (15..=60).contains(&self.fps)
            && (500_000..=20_000_000).contains(&self.video_bitrate)
            && (64_000..=320_000).contains(&self.audio_bitrate)
    }
}

#[derive(Debug, Default)]
pub struct ObsEngine {
    scenes: BTreeMap<u64, NativeScene>,
    sources: BTreeMap<u64, NativeSource>,
    next_scene: u64,
    next_source: u64,
    active_scene: Option<u64>,
    output: OutputConfig,
    audio_mixer: AudioMixer,
    source_visuals: BTreeMap<u64, VideoFrame>,
    source_positions: BTreeMap<u64, (f32, f32)>,
    source_sizes: BTreeMap<u64, (u32, u32)>,
}

impl ObsEngine {
    pub fn new() -> Self {
        let mut engine = Self::default();
        let _ = engine.create_scene("Cena principal");
        engine
    }
    pub fn create_scene(&mut self, name: &str) -> Result<u64, &'static str> {
        let name = name.trim();
        if name.is_empty() { return Err("O nome da cena não pode ficar vazio"); }
        self.next_scene += 1;
        let id = self.next_scene;
        self.scenes.insert(id, NativeScene { id, name: name.to_owned(), sources: Vec::new() });
        if self.active_scene.is_none() { self.active_scene = Some(id); }
        Ok(id)
    }
    pub fn add_source(&mut self, scene_id: u64, name: &str, kind: SourceType) -> Result<u64, &'static str> {
        if !self.scenes.contains_key(&scene_id) { return Err("Cena não encontrada"); }
        let name = name.trim();
        if name.is_empty() { return Err("O nome da fonte não pode ficar vazio"); }
        self.next_source += 1;
        let id = self.next_source;
        self.sources.insert(id, NativeSource { id, name: name.to_owned(), kind, enabled: true });
        self.scenes.get_mut(&scene_id).expect("scene checked").sources.push(id);
        Ok(id)
    }
    pub fn remove_source(&mut self, scene_id: u64, source_id: u64) -> bool {
        let Some(scene) = self.scenes.get_mut(&scene_id) else { return false };
        let before = scene.sources.len();
        scene.sources.retain(|id| *id != source_id);
        let removed = scene.sources.len() != before;
        if removed { self.sources.remove(&source_id); self.source_visuals.remove(&source_id); self.source_positions.remove(&source_id); self.source_sizes.remove(&source_id); }
        removed
    }
    pub fn set_source_enabled(&mut self, source_id: u64, enabled: bool) -> bool {
        if let Some(source) = self.sources.get_mut(&source_id) { source.enabled = enabled; true } else { false }
    }
    pub fn remove_scene(&mut self, scene_id: u64) -> bool {
        let Some(scene) = self.scenes.remove(&scene_id) else { return false };
        for source_id in scene.sources {
            self.sources.remove(&source_id);
            self.source_visuals.remove(&source_id);
            self.source_positions.remove(&source_id);
        }
        if self.active_scene == Some(scene_id) {
            self.active_scene = self.scenes.keys().next().copied();
        }
        true
    }
    pub fn set_active_scene(&mut self, scene_id: u64) -> bool {
        if self.scenes.contains_key(&scene_id) { self.active_scene = Some(scene_id); true } else { false }
    }
    pub fn scene_count(&self) -> usize { self.scenes.len() }
    pub fn source_count(&self, scene_id: u64) -> usize {
        self.scenes.get(&scene_id).map_or(0, |s| s.sources.len())
    }
    pub fn set_output(&mut self, config: OutputConfig) -> bool {
        if !config.validate() { return false; }
        self.output = config; true
    }
    pub fn output(&self) -> OutputConfig { self.output }

    pub fn set_source_position(&mut self, source_id: u64, x: f32, y: f32) -> bool {
        if !x.is_finite() || !y.is_finite() || !self.sources.contains_key(&source_id) { return false; }
        self.source_positions.insert(source_id, (x.clamp(0.0, 1.0), y.clamp(0.0, 1.0)));
        true
    }

    pub fn set_source_transform(&mut self, source_id: u64, x: f32, y: f32, width: u32, height: u32) -> bool {
        if !x.is_finite() || !y.is_finite() || width == 0 || height == 0 || !self.sources.contains_key(&source_id) { return false; }
        self.source_positions.insert(source_id, (x.clamp(0.0, 1.0), y.clamp(0.0, 1.0)));
        self.source_sizes.insert(source_id, (width, height));
        true
    }

    pub fn set_source_visual(&mut self, source_id: u64, frame: VideoFrame) -> bool {
        if frame.format != PixelFormat::Rgba8888 || !frame.is_well_formed()
            || !self.sources.contains_key(&source_id) { return false; }
        self.source_visuals.insert(source_id, frame);
        true
    }

    pub fn compose_active_scene(&self, base: &VideoFrame) -> VideoFrame {
        if base.format != PixelFormat::Rgba8888 || !base.is_well_formed() { return base.clone(); }
        let mut output = base.clone();
        let Some(scene) = self.active_scene.and_then(|id| self.scenes.get(&id)) else { return output; };
        let mut overlay_index = 0usize;
        for source_id in &scene.sources {
            let Some(source) = self.sources.get(source_id) else { continue };
            if !source.enabled || !matches!(source.kind, SourceType::Image | SourceType::Text | SourceType::Browser) { continue; }
            let Some(visual) = self.source_visuals.get(source_id) else { continue };
            let slot = overlay_index.min(5) as f32;
            let max_width_px = output.width.get() as f32 * 0.44;
            let max_height_px = output.height.get() as f32 * 0.26;
            let scale = (max_width_px / visual.width.get() as f32)
                .min(max_height_px / visual.height.get() as f32);
            let default_width = visual.width.get() as f32 * scale / output.width.get() as f32;
            let default_height = visual.height.get() as f32 * scale / output.height.get() as f32;
            let slot_x = 0.04 + (slot % 2.0) * 0.48;
            let slot_y = 0.04 + (slot / 2.0).floor() * 0.30;
            let (position_x, position_y) = self.source_positions.get(source_id).copied()
                .unwrap_or((slot_x + (0.44 - default_width) * 0.5, slot_y + (0.26 - default_height) * 0.5));
            let (width, height) = self.source_sizes.get(source_id).map(|(w, h)| {
                (*w as f32 / output.width.get() as f32, *h as f32 / output.height.get() as f32)
            }).unwrap_or((default_width, default_height));
            let transform = Transform {
                x: position_x,
                y: position_y,
                width, height, rotation_degrees: 0.0, opacity: 1.0,
            };
            let _ = composite_rgba(&mut output.data, output.width.get(), output.height.get(), visual, transform);
            overlay_index += 1;
        }
        output
    }
    pub fn add_audio_channel(&mut self) -> usize { self.audio_mixer.add_channel() }
    pub fn set_audio_control(&mut self, channel: usize, control: ChannelControl) -> Result<(), MixerError> { self.audio_mixer.set_control(channel, control) }
    pub fn audio_meter(&self, channel: usize) -> Option<Meter> { self.audio_mixer.meter(channel) }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn scene_and_source_lifecycle_is_native() {
        let mut engine = ObsEngine::new();
        let scene = engine.create_scene("Gameplay").unwrap();
        let source = engine.add_source(scene, "Tela", SourceType::Screen).unwrap();
        assert_eq!(engine.source_count(scene), 1);
        assert!(engine.set_source_enabled(source, false));
        assert!(engine.remove_source(scene, source));
        assert_eq!(engine.source_count(scene), 0);
        assert!(engine.remove_scene(scene));
        assert_eq!(engine.scene_count(), 1);
    }
    #[test]
    fn active_scene_composites_enabled_image_visuals() {
        use std::num::NonZeroU32;
        let mut engine = ObsEngine::new();
        let scene = 1;
        let source = engine.add_source(scene, "Imagem", SourceType::Image).unwrap();
        let visual = VideoFrame {
            width: NonZeroU32::new(1).unwrap(),
            height: NonZeroU32::new(1).unwrap(),
            format: PixelFormat::Rgba8888,
            timestamp_ns: 0,
            data: vec![255, 0, 0, 255],
        };
        assert!(engine.set_source_visual(source, visual));
        let base = VideoFrame {
            width: NonZeroU32::new(100).unwrap(),
            height: NonZeroU32::new(100).unwrap(),
            format: PixelFormat::Rgba8888,
            timestamp_ns: 1,
            data: (0..10_000).flat_map(|_| [0, 0, 0, 255]).collect(),
        };
        let composed = engine.compose_active_scene(&base);
        let pixel = (4 * 100 + 13) * 4;
        assert_eq!(&composed.data[pixel..pixel + 4], &[255, 0, 0, 255]);
        assert!(engine.set_source_enabled(source, false));
        let hidden = engine.compose_active_scene(&base);
        assert_eq!(&hidden.data[pixel..pixel + 4], &[0, 0, 0, 255]);
    }

    #[test] fn output_config_rejects_unsafe_ranges() {
        let mut engine = ObsEngine::new();
        assert!(!engine.set_output(OutputConfig { fps: 120, ..OutputConfig::default() }));
        assert!(engine.set_output(OutputConfig { width: 1920, height: 1080, ..OutputConfig::default() }));
    }
}
