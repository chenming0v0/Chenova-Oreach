// SPDX-License-Identifier: AGPL-3.0-only
mod native;
mod registry;
mod sink;
mod stream_observation;
mod traits;

pub use native::WindowsMediaLibrary;
pub use registry::{PlatformPin, SurfaceRegistry};
pub use sink::{InputDispatcher, WindowsSinkFactory, WindowsSinkOptions, WindowsSinks};
pub use traits::{WindowsAudioSink, WindowsVideoSink};
