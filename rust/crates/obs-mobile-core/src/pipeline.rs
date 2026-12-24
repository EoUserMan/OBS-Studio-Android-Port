#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EngineState {
    Idle,
    Ready,
    Capturing,
    Stopping,
    Failed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PipelineError {
    InvalidTransition,
}

#[derive(Debug, Clone)]
pub struct Pipeline {
    state: EngineState,
    video_frames: u64,
    audio_frames: u64,
    dropped_video_frames: u64,
}

impl Default for Pipeline {
    fn default() -> Self {
        Self { state: EngineState::Idle, video_frames: 0, audio_frames: 0, dropped_video_frames: 0 }
    }
}

impl Pipeline {
    pub fn state(&self) -> EngineState { self.state }

    pub fn prepare(&mut self) -> Result<(), PipelineError> {
        if self.state != EngineState::Idle { return Err(PipelineError::InvalidTransition); }
        self.state = EngineState::Ready;
        Ok(())
    }

    pub fn start(&mut self) -> Result<(), PipelineError> {
        if self.state != EngineState::Ready { return Err(PipelineError::InvalidTransition); }
        self.state = EngineState::Capturing;
        Ok(())
    }

    pub fn stop(&mut self) -> Result<(), PipelineError> {
        if self.state != EngineState::Capturing { return Err(PipelineError::InvalidTransition); }
        self.state = EngineState::Stopping;
        self.state = EngineState::Ready;
        Ok(())
    }

    pub fn record_video_frame(&mut self, accepted: bool) -> Result<(), PipelineError> {
        if self.state != EngineState::Capturing { return Err(PipelineError::InvalidTransition); }
        if accepted { self.video_frames += 1; } else { self.dropped_video_frames += 1; }
        Ok(())
    }

    pub fn record_audio_frame(&mut self) -> Result<(), PipelineError> {
        if self.state != EngineState::Capturing { return Err(PipelineError::InvalidTransition); }
        self.audio_frames += 1;
        Ok(())
    }

    pub fn counters(&self) -> (u64, u64, u64) {
        (self.video_frames, self.audio_frames, self.dropped_video_frames)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lifecycle_and_frame_counters() {
        let mut pipeline = Pipeline::default();
        assert_eq!(pipeline.start(), Err(PipelineError::InvalidTransition));
        pipeline.prepare().unwrap();
        pipeline.start().unwrap();
        pipeline.record_video_frame(true).unwrap();
        pipeline.record_video_frame(false).unwrap();
        pipeline.record_audio_frame().unwrap();
        assert_eq!(pipeline.counters(), (1, 1, 1));
        pipeline.stop().unwrap();
        assert_eq!(pipeline.state(), EngineState::Ready);
    }
}
