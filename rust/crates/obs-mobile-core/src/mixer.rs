//! Real-time PCM audio mixer primitives owned by the Rust engine.
use crate::media::{AudioFormat, AudioFrame};

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ChannelControl {
    pub gain: f32,
    pub muted: bool,
}
impl Default for ChannelControl {
    fn default() -> Self { Self { gain: 1.0, muted: false } }
}
impl ChannelControl {
    pub fn validate(self) -> bool { self.gain.is_finite() && (0.0..=4.0).contains(&self.gain) }
}

#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct Meter {
    pub peak: f32,
    pub rms: f32,
    pub samples: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MixerError { InvalidFrame, IncompatibleFormat, InvalidControl }

#[derive(Debug, Clone)]
pub struct AudioMixer {
    format: Option<AudioFormat>,
    controls: Vec<ChannelControl>,
    meters: Vec<Meter>,
}
impl Default for AudioMixer {
    fn default() -> Self { Self { format: None, controls: Vec::new(), meters: Vec::new() } }
}
impl AudioMixer {
    pub fn add_channel(&mut self) -> usize {
        self.controls.push(ChannelControl::default());
        self.meters.push(Meter::default());
        self.controls.len() - 1
    }
    pub fn set_control(&mut self, channel: usize, control: ChannelControl) -> Result<(), MixerError> {
        if !control.validate() { return Err(MixerError::InvalidControl); }
        let Some(slot) = self.controls.get_mut(channel) else { return Err(MixerError::InvalidControl) };
        *slot = control;
        Ok(())
    }
    pub fn meter(&self, channel: usize) -> Option<Meter> { self.meters.get(channel).copied() }

    /// Mixes synchronized interleaved PCM channels into one output frame.
    /// Input frames must have identical sample formats and sample counts.
    pub fn mix(&mut self, inputs: &[(usize, AudioFrame)]) -> Result<AudioFrame, MixerError> {
        let first = inputs.first().ok_or(MixerError::InvalidFrame)?;
        let format = first.1.format;
        if !format.validate() || inputs.iter().any(|(_, f)| !f.is_well_formed() || f.format != format || f.samples.len() != first.1.samples.len()) {
            return Err(MixerError::IncompatibleFormat);
        }
        if inputs.iter().any(|(i, _)| *i >= self.controls.len()) { return Err(MixerError::InvalidControl); }
        let mut output = vec![0.0f32; first.1.samples.len()];
        for (channel, frame) in inputs {
            let control = self.controls[*channel];
            let mut peak = 0.0f32;
            let mut squares = 0.0f64;
            for (dst, sample) in output.iter_mut().zip(frame.samples.iter().copied()) {
                let value = if control.muted { 0.0 } else { sample * control.gain };
                peak = peak.max(value.abs());
                squares += (value as f64) * (value as f64);
                *dst += value;
            }
            let count = frame.samples.len() as u64;
            self.meters[*channel] = Meter {
                peak: peak.min(1.0),
                rms: if count == 0 { 0.0 } else { (squares / count as f64).sqrt().min(1.0) as f32 },
                samples: self.meters[*channel].samples.saturating_add(count),
            };
        }
        for sample in &mut output { *sample = sample.clamp(-1.0, 1.0); }
        Ok(AudioFrame { format, samples: output, timestamp_ns: first.1.timestamp_ns })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn frame(value: f32) -> AudioFrame {
        AudioFrame { format: AudioFormat { sample_rate: 48_000, channels: 2 }, samples: vec![value; 8], timestamp_ns: 10 }
    }
    #[test]
    fn sums_channels_and_clips_output() {
        let mut mixer = AudioMixer::default();
        let a = mixer.add_channel(); let b = mixer.add_channel();
        let out = mixer.mix(&[(a, frame(0.7)), (b, frame(0.7))]).unwrap();
        assert!(out.samples.iter().all(|v| *v == 1.0));
        assert_eq!(mixer.meter(a).unwrap().peak, 0.7);
    }
    #[test]
    fn mute_and_gain_are_applied() {
        let mut mixer = AudioMixer::default();
        let ch = mixer.add_channel();
        mixer.set_control(ch, ChannelControl { gain: 2.0, muted: false }).unwrap();
        assert!(mixer.mix(&[(ch, frame(0.2))]).unwrap().samples.iter().all(|v| (*v - 0.4).abs() < 0.0001));
        mixer.set_control(ch, ChannelControl { gain: 1.0, muted: true }).unwrap();
        assert!(mixer.mix(&[(ch, frame(0.2))]).unwrap().samples.iter().all(|v| *v == 0.0));
    }
}
