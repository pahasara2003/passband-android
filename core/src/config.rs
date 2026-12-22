use anyhow::Result;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::PathBuf;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Observer {
    pub name: String,
    pub lat_deg: f64,
    pub lon_deg: f64,
    pub alt_m: f64,
}

impl Default for Observer {
    fn default() -> Self {
        Self {
            name: "Greenwich".to_string(),
            lat_deg: 51.4769,
            lon_deg: -0.0005,
            alt_m: 10.0,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct AppConfig {
    pub observer: Observer,
    pub group: String,
    pub min_elevation_deg: f64,
    pub predict_hours: u32,
    pub selected_norad: u64,
    /// Receive antenna gain for VHF/UHF downlinks (dipole, QFH, turnstile ≈ 2 dBi)
    pub antenna_gain_vhf_dbi: f64,
    /// Receive antenna gain for L-band downlinks (patch or small dish ≈ 20 dBi)
    pub antenna_gain_lband_dbi: f64,
    /// Persist daylight (light) vs observatory (dark) theme across launches
    pub light_theme: bool,
    /// Panels shown in the grid (up to four), in reading order
    pub panels: Vec<String>,
}

impl Default for AppConfig {
    fn default() -> Self {
        Self {
            observer: Observer::default(),
            group: "weather".to_string(),
            min_elevation_deg: 12.0,
            predict_hours: 48,
            selected_norad: 59051, // Meteor-M2 4 by default
            antenna_gain_vhf_dbi: 2.0,
            antenna_gain_lband_dbi: 20.0,
            light_theme: false,
            panels: crate::layout::default_visible(),
        }
    }
}

impl AppConfig {
    pub fn config_path() -> Option<PathBuf> {
        dirs::config_dir().map(|d| d.join("sattrack").join("config.toml"))
    }

    pub fn load() -> Self {
        let Some(path) = Self::config_path() else {
            return Self::default();
        };
        if let Ok(contents) = fs::read_to_string(&path) {
            if let Ok(cfg) = toml::from_str::<AppConfig>(&contents) {
                return cfg;
            }
        }
        Self::default()
    }

    pub fn save(&self) -> Result<()> {
        if let Some(path) = Self::config_path() {
            if let Some(parent) = path.parent() {
                fs::create_dir_all(parent)?;
            }
            let data = toml::to_string_pretty(self)?;
            fs::write(path, data)?;
        }
        Ok(())
    }
}
