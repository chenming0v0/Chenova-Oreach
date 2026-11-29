// SPDX-License-Identifier: AGPL-3.0-only
mod native;
mod registry;
mod sink;
pub use native::AndroidMediaLibrary;
pub use registry::{AcquireSurface, ReleasePin, SurfaceRegistry};
pub use sink::{AndroidSinkFactory, AndroidSinkOptions};
