//! Platform-neutral screen-capture session and bounded frame handoff.
//! Android MediaProjection supplies frames to this API; permission UI remains
//! owned by the Android application layer.

use std::collections::VecDeque;

use crate::media::VideoFrame;

pub const DEFAULT_FRAME_QUEUE_CAPACITY: usize = 3;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CaptureState {
    Idle,
    Running,
    Stopped,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CaptureError {
    AlreadyRunning,
    NotRunning,
    MissingPermission,
    InvalidFrame,
    InvalidQueueCapacity,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct CaptureStats {
    pub frames_received: u64,
    pub frames_delivered: u64,
    pub frames_dropped: u64,
}

/// A small, bounded handoff queue. Keeping only recent frames prevents capture
/// from building unbounded latency when encoding/rendering falls behind.
pub struct ScreenCapture {
    state: CaptureState,
    permission_granted: bool,
    queue: VecDeque<VideoFrame>,
    capacity: usize,
    stats: CaptureStats,
}

impl ScreenCapture {
    pub fn new(capacity: usize) -> Result<Self, CaptureError> {
        if capacity == 0 { return Err(CaptureError::InvalidQueueCapacity); }
        Ok(Self {
            state: CaptureState::Idle,
            permission_granted: false,
            queue: VecDeque::with_capacity(capacity),
            capacity,
            stats: CaptureStats::default(),
        })
    }

    /// Call only after Android's MediaProjection consent flow succeeds.
    pub fn grant_permission(&mut self) {
        self.permission_granted = true;
    }

    pub fn revoke_permission(&mut self) {
        self.permission_granted = false;
        self.stop();
    }

    pub fn start(&mut self) -> Result<(), CaptureError> {
        if self.state == CaptureState::Running { return Err(CaptureError::AlreadyRunning); }
        if !self.permission_granted { return Err(CaptureError::MissingPermission); }
        self.queue.clear();
        self.state = CaptureState::Running;
        Ok(())
    }

    pub fn stop(&mut self) {
        self.state = CaptureState::Stopped;
        self.queue.clear();
    }

    /// Submit one frame delivered by the Android capture adapter.
    pub fn submit(&mut self, frame: VideoFrame) -> Result<(), CaptureError> {
        if self.state != CaptureState::Running { return Err(CaptureError::NotRunning); }
        if !frame.is_well_formed() { return Err(CaptureError::InvalidFrame); }
        self.stats.frames_received = self.stats.frames_received.saturating_add(1);
        if self.queue.len() == self.capacity {
            self.queue.pop_front();
            self.stats.frames_dropped = self.stats.frames_dropped.saturating_add(1);
        }
        self.queue.push_back(frame);
        Ok(())
    }

    /// Returns the newest frame and discards older queued frames to minimize
    /// preview latency. Dropped stale frames are counted.
    pub fn take_latest(&mut self) -> Option<VideoFrame> {
        if self.queue.is_empty() { return None; }
        let stale = self.queue.len().saturating_sub(1) as u64;
        self.stats.frames_dropped = self.stats.frames_dropped.saturating_add(stale);
        while self.queue.len() > 1 { self.queue.pop_front(); }
        self.stats.frames_delivered = self.stats.frames_delivered.saturating_add(1);
        self.queue.pop_front()
    }

    pub fn state(&self) -> CaptureState { self.state }
    pub fn stats(&self) -> CaptureStats { self.stats }
}

impl Default for ScreenCapture {
    fn default() -> Self { Self::new(DEFAULT_FRAME_QUEUE_CAPACITY).expect("capacity is non-zero") }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::media::PixelFormat;
    use std::num::NonZeroU32;

    fn frame(timestamp_ns: u64) -> VideoFrame {
        VideoFrame {
            width: NonZeroU32::new(1).unwrap(),
            height: NonZeroU32::new(1).unwrap(),
            format: PixelFormat::Rgba8888,
            timestamp_ns,
            data: vec![0, 0, 0, 255],
        }
    }

    #[test]
    fn permission_is_required_before_start() {
        let mut capture = ScreenCapture::default();
        assert_eq!(capture.start(), Err(CaptureError::MissingPermission));
        capture.grant_permission();
        assert_eq!(capture.start(), Ok(()));
    }

    #[test]
    fn bounded_queue_keeps_newest_frame() {
        let mut capture = ScreenCapture::new(2).unwrap();
        capture.grant_permission();
        capture.start().unwrap();
        capture.submit(frame(1)).unwrap();
        capture.submit(frame(2)).unwrap();
        capture.submit(frame(3)).unwrap();
        assert_eq!(capture.take_latest().unwrap().timestamp_ns, 3);
        assert_eq!(capture.stats().frames_dropped, 2);
    }

    #[test]
    fn stopped_capture_rejects_frames() {
        let mut capture = ScreenCapture::default();
        assert_eq!(capture.submit(frame(1)), Err(CaptureError::NotRunning));
    }
}
