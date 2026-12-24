use std::num::NonZeroU32;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PixelFormat {
    Rgba8888,
    Nv12,
    Yuv420p,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AudioFormat {
    pub sample_rate: u32,
    pub channels: u8,
}

impl AudioFormat {
    pub fn validate(self) -> bool {
        (8_000..=192_000).contains(&self.sample_rate) && (1..=8).contains(&self.channels)
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VideoFrame {
    pub width: NonZeroU32,
    pub height: NonZeroU32,
    pub format: PixelFormat,
    pub timestamp_ns: u64,
    pub data: Vec<u8>,
}

impl VideoFrame {
    pub fn new(width: u32, height: u32, format: PixelFormat, timestamp_ns: u64, data: Vec<u8>) -> Option<Self> {
        Some(Self {
            width: NonZeroU32::new(width)?,
            height: NonZeroU32::new(height)?,
            format,
            timestamp_ns,
            data,
        })
    }

    pub fn expected_min_len(&self) -> usize {
        let pixels = self.width.get() as usize * self.height.get() as usize;
        match self.format {
            PixelFormat::Rgba8888 => pixels.saturating_mul(4),
            PixelFormat::Nv12 | PixelFormat::Yuv420p => pixels.saturating_add(pixels / 2),
        }
    }

    pub fn is_well_formed(&self) -> bool {
        self.data.len() >= self.expected_min_len()
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct AudioFrame {
    pub format: AudioFormat,
    /// Interleaved floating-point PCM samples in the range [-1.0, 1.0].
    pub samples: Vec<f32>,
    pub timestamp_ns: u64,
}

impl AudioFrame {
    pub fn is_well_formed(&self) -> bool {
        self.format.validate()
            && !self.samples.is_empty()
            && self.samples.len() % self.format.channels as usize == 0
            && self.samples.iter().all(|sample| sample.is_finite())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_zero_sized_video() {
        assert!(VideoFrame::new(0, 720, PixelFormat::Rgba8888, 0, vec![]).is_none());
    }

    #[test]
    fn validates_rgba_frame_size() {
        let frame = VideoFrame::new(2, 2, PixelFormat::Rgba8888, 0, vec![0; 16]).unwrap();
        assert!(frame.is_well_formed());
    }

    #[test]
    fn validates_interleaved_audio() {
        let frame = AudioFrame {
            format: AudioFormat { sample_rate: 48_000, channels: 2 },
            samples: vec![0.0; 512],
            timestamp_ns: 0,
        };
        assert!(frame.is_well_formed());
    }
}
