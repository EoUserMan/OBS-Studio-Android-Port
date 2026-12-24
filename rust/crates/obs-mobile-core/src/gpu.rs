//! GPU backend selection contract for the Android renderer.
//! Device/context creation is performed by the platform adapter. This module
//! deliberately does not pretend that a Vulkan or GLES device is initialized.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GpuBackend {
    Vulkan,
    OpenGles,
    Cpu,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct GpuCapabilities {
    pub vulkan_available: bool,
    pub opengles_available: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct GpuConfig {
    pub prefer_vulkan: bool,
    pub allow_cpu_fallback: bool,
}

impl Default for GpuConfig {
    fn default() -> Self {
        Self { prefer_vulkan: true, allow_cpu_fallback: true }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GpuSelectionError {
    NoSupportedBackend,
}

/// Selects a backend based on capabilities reported by Android at runtime.
/// Vulkan is preferred; GLES is the compatibility path for older devices.
pub fn select_backend(
    capabilities: GpuCapabilities,
    config: GpuConfig,
) -> Result<GpuBackend, GpuSelectionError> {
    if config.prefer_vulkan && capabilities.vulkan_available {
        return Ok(GpuBackend::Vulkan);
    }
    if capabilities.opengles_available {
        return Ok(GpuBackend::OpenGles);
    }
    if capabilities.vulkan_available {
        return Ok(GpuBackend::Vulkan);
    }
    if config.allow_cpu_fallback {
        return Ok(GpuBackend::Cpu);
    }
    Err(GpuSelectionError::NoSupportedBackend)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prefers_vulkan_when_available() {
        assert_eq!(
            select_backend(GpuCapabilities { vulkan_available: true, opengles_available: true }, GpuConfig::default()),
            Ok(GpuBackend::Vulkan)
        );
    }

    #[test]
    fn falls_back_to_gles_when_vulkan_is_missing() {
        assert_eq!(
            select_backend(GpuCapabilities { vulkan_available: false, opengles_available: true }, GpuConfig::default()),
            Ok(GpuBackend::OpenGles)
        );
    }

    #[test]
    fn cpu_fallback_can_be_disabled() {
        let result = select_backend(
            GpuCapabilities::default(),
            GpuConfig { prefer_vulkan: true, allow_cpu_fallback: false },
        );
        assert_eq!(result, Err(GpuSelectionError::NoSupportedBackend));
    }
}
