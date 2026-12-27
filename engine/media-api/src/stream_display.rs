// SPDX-License-Identifier: AGPL-3.0-only
use crate::DisplayInfo;

pub const SUPER_SCREEN_ID: &str = "super_screen";

#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub struct StreamDisplayCatalog {
    pub displays: Vec<DisplayInfo>,
    pub active_display: DisplayInfo,
    pub super_screen_available: bool,
    pub super_screen_active: bool,
}

impl StreamDisplayCatalog {
    pub fn allows(&self, id: &str) -> bool {
        if id == SUPER_SCREEN_ID {
            self.super_screen_available && !self.super_screen_active
        } else {
            (self.super_screen_active || self.active_display.display_id != id)
                && self.displays.iter().any(|display| display.display_id == id)
        }
    }
}
