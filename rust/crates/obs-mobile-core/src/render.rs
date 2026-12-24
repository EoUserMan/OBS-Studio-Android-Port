//! Deterministic CPU reference compositor for scene layout.
//! Android GPU backends (Vulkan/OpenGL ES) can implement the same contract later.

use crate::media::{PixelFormat, VideoFrame};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Transform {
    pub x: f32,
    pub y: f32,
    pub width: f32,
    pub height: f32,
    pub rotation_degrees: f32,
    pub opacity: f32,
}

impl Default for Transform {
    fn default() -> Self {
        Self { x: 0.0, y: 0.0, width: 1.0, height: 1.0, rotation_degrees: 0.0, opacity: 1.0 }
    }
}

impl Transform {
    pub fn is_valid(self) -> bool {
        self.x.is_finite() && self.y.is_finite()
            && self.width.is_finite() && self.height.is_finite()
            && self.rotation_degrees.is_finite() && self.opacity.is_finite()
            && self.width > 0.0 && self.height > 0.0
            && (0.0..=1.0).contains(&self.opacity)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RenderError {
    UnsupportedPixelFormat,
    InvalidFrame,
    InvalidTransform,
    OutputTooLarge,
}

/// Alpha-composite an RGBA source into an RGBA output using nearest-neighbour
/// scaling. Coordinates and dimensions are normalized to the output canvas.
/// This is a correctness-first fallback, not the final GPU renderer.
pub fn composite_rgba(
    output: &mut [u8],
    output_width: u32,
    output_height: u32,
    source: &VideoFrame,
    transform: Transform,
) -> Result<(), RenderError> {
    if !transform.is_valid() { return Err(RenderError::InvalidTransform); }
    if source.format != PixelFormat::Rgba8888 { return Err(RenderError::UnsupportedPixelFormat); }
    if !source.is_well_formed() { return Err(RenderError::InvalidFrame); }
    let out_len = (output_width as usize).checked_mul(output_height as usize)
        .and_then(|v| v.checked_mul(4)).ok_or(RenderError::OutputTooLarge)?;
    if output_width == 0 || output_height == 0 || output.len() < out_len {
        return Err(RenderError::OutputTooLarge);
    }

    let left = (transform.x * output_width as f32).round() as i64;
    let top = (transform.y * output_height as f32).round() as i64;
    let width = (transform.width * output_width as f32).round().max(1.0) as u32;
    let height = (transform.height * output_height as f32).round().max(1.0) as u32;

    for dy in 0..height {
        let oy = top + dy as i64;
        if oy < 0 || oy >= output_height as i64 { continue; }
        let sy = (dy as u64 * source.height.get() as u64 / height as u64) as usize;
        for dx in 0..width {
            let ox = left + dx as i64;
            if ox < 0 || ox >= output_width as i64 { continue; }
            let sx = (dx as u64 * source.width.get() as u64 / width as u64) as usize;
            let si = (sy * source.width.get() as usize + sx) * 4;
            let di = (oy as usize * output_width as usize + ox as usize) * 4;
            let alpha = (source.data[si + 3] as f32 / 255.0) * transform.opacity;
            let inv = 1.0 - alpha;
            for c in 0..3 {
                output[di + c] = (source.data[si + c] as f32 * alpha
                    + output[di + c] as f32 * inv).round().clamp(0.0, 255.0) as u8;
            }
            output[di + 3] = ((alpha + output[di + 3] as f32 / 255.0 * inv)
                * 255.0).round().clamp(0.0, 255.0) as u8;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::num::NonZeroU32;

    #[test]
    fn composites_opaque_pixel() {
        let src = VideoFrame {
            width: NonZeroU32::new(1).unwrap(),
            height: NonZeroU32::new(1).unwrap(),
            format: PixelFormat::Rgba8888,
            timestamp_ns: 0,
            data: vec![255, 0, 0, 255],
        };
        let mut dst = vec![0, 0, 0, 255];
        composite_rgba(&mut dst, 1, 1, &src, Transform::default()).unwrap();
        assert_eq!(dst, vec![255, 0, 0, 255]);
    }

    #[test]
    fn rejects_nan_transform() {
        assert!(!Transform { x: f32::NAN, ..Transform::default() }.is_valid());
    }
}
