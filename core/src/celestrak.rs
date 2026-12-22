use crate::orbit::Satellite;
use crate::sdr_catalog::{lookup_spec, SDR_CATALOG};
use anyhow::{anyhow, Context, Result};
use sgp4::Elements;
use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;
use std::time::{Duration, SystemTime};

const CACHE_TTL: Duration = Duration::from_secs(6 * 3600);
const SOURCE_GROUPS: &[&str] = &["weather", "stations", "amateur"];

#[derive(Debug, Clone)]
pub struct FetchResult {
    pub satellites: Vec<Satellite>,
    pub source: String,
}

fn cache_dir() -> Option<PathBuf> {
    dirs::cache_dir().map(|d| d.join("sattrack"))
}

fn curated_cache_path() -> Option<PathBuf> {
    cache_dir().map(|d| d.join("sdr_curated_gp.json"))
}

fn legacy_group_cache_path(group: &str) -> Option<PathBuf> {
    cache_dir().map(|d| d.join(format!("group_{group}.json")))
}

fn is_cache_fresh(path: &PathBuf) -> bool {
    let Ok(meta) = fs::metadata(path) else {
        return false;
    };
    let Ok(modified) = meta.modified() else {
        return false;
    };
    SystemTime::now()
        .duration_since(modified)
        .map(|age| age < CACHE_TTL)
        .unwrap_or(false)
}

fn parse_elements_json(json_str: &str) -> Result<Vec<Elements>> {
    serde_json::from_str(json_str).context("failed to parse CelesTrak GP JSON")
}

/// Merge live/cached GP elements onto our curated RTL-SDR catalog, guaranteeing that
/// ONLY RTL-SDR-capable satellites are included, in curated priority order, with clean names.
fn assemble_curated_satellites(elements_map: &HashMap<u64, Elements>) -> Vec<Satellite> {
    let mut out = Vec::with_capacity(SDR_CATALOG.len());
    for spec in SDR_CATALOG {
        let sat = elements_map
            .get(&spec.norad_id)
            .cloned()
            .and_then(Satellite::from_elements)
            .or_else(|| {
                Elements::from_tle(
                    Some(spec.display_name.to_string()),
                    spec.fallback_tle.0.as_bytes(),
                    spec.fallback_tle.1.as_bytes(),
                )
                .ok()
                .and_then(Satellite::from_elements)
            });

        if let Some(mut s) = sat {
            s.name = spec.display_name.to_string();
            out.push(s);
        }
    }
    out
}

/// Load curated RTL-SDR satellites immediately at startup (merging any local cached TLEs
/// with embedded fallback TLEs so all RTL-SDR targets appear immediately).
pub fn load_initial_sdr_satellites() -> (Vec<Satellite>, String, bool) {
    let mut map: HashMap<u64, Elements> = HashMap::new();
    let mut fresh = false;
    let mut had_cache = false;

    if let Some(path) = curated_cache_path() {
        if let Ok(raw) = fs::read_to_string(&path) {
            if let Ok(els) = parse_elements_json(&raw) {
                for el in els {
                    if lookup_spec(el.norad_id).is_some() {
                        map.insert(el.norad_id, el);
                    }
                }
                if !map.is_empty() {
                    had_cache = true;
                    fresh = is_cache_fresh(&path);
                }
            }
        }
    }

    // Also harvest any existing group_*.json caches (e.g. ISS from group_stations.json)
    for grp in SOURCE_GROUPS {
        if let Some(path) = legacy_group_cache_path(grp) {
            if let Ok(raw) = fs::read_to_string(&path) {
                if let Ok(els) = parse_elements_json(&raw) {
                    for el in els {
                        if lookup_spec(el.norad_id).is_some() {
                            map.entry(el.norad_id).or_insert(el);
                        }
                    }
                }
            }
        }
    }

    let sats = assemble_curated_satellites(&map);
    let label = if fresh && map.len() >= SDR_CATALOG.len() - 2 {
        "cached".to_string()
    } else if had_cache {
        "stale cache".to_string()
    } else {
        "embedded".to_string()
    };
    let needs_sync = !(fresh && map.len() >= SDR_CATALOG.len() - 2);
    (sats, label, needs_sync)
}

/// Fetch fresh GP orbital elements from CelesTrak for all curated RTL-SDR satellites.
pub fn sync_sdr_catalog(force_refresh: bool) -> Result<FetchResult> {
    if !force_refresh {
        if let Some(path) = curated_cache_path() {
            if is_cache_fresh(&path) {
                if let Ok(raw) = fs::read_to_string(&path) {
                    if let Ok(els) = parse_elements_json(&raw) {
                        let map: HashMap<u64, Elements> =
                            els.into_iter().map(|e| (e.norad_id, e)).collect();
                        if map.len() >= SDR_CATALOG.len() - 2 {
                            return Ok(FetchResult {
                                satellites: assemble_curated_satellites(&map),
                                source: "cached".to_string(),
                            });
                        }
                    }
                }
            }
        }
    }

    let mut collected: HashMap<u64, Elements> = HashMap::new();
    let mut last_err: Option<String> = None;

    // 1. Pull weather, stations, and amateur GP catalogs
    for grp in SOURCE_GROUPS {
        let url = format!(
            "https://celestrak.org/NORAD/elements/gp.php?GROUP={grp}&FORMAT=json"
        );
        match ureq::get(&url)
            .set("User-Agent", "sattrack-sdr/0.2")
            .timeout(Duration::from_secs(15))
            .call()
        {
            Ok(resp) => {
                if let Ok(body) = resp.into_string() {
                    if let Ok(els) = parse_elements_json(&body) {
                        for el in els {
                            if lookup_spec(el.norad_id).is_some() {
                                collected.insert(el.norad_id, el);
                            }
                        }
                    }
                }
            }
            Err(e) => {
                last_err = Some(e.to_string());
            }
        }
    }

    // 2. Fetch any remaining curated CubeSats by individual NORAD CATNR
    for spec in SDR_CATALOG {
        if collected.contains_key(&spec.norad_id) {
            continue;
        }
        let url = format!(
            "https://celestrak.org/NORAD/elements/gp.php?CATNR={}&FORMAT=json",
            spec.norad_id
        );
        if let Ok(resp) = ureq::get(&url)
            .set("User-Agent", "sattrack-sdr/0.2")
            .timeout(Duration::from_secs(10))
            .call()
        {
            if let Ok(body) = resp.into_string() {
                if let Ok(els) = parse_elements_json(&body) {
                    for el in els {
                        if el.norad_id == spec.norad_id {
                            collected.insert(el.norad_id, el);
                        }
                    }
                }
            }
        }
    }

    if collected.is_empty() {
        return Err(anyhow!(
            "Could not reach CelesTrak ({})",
            last_err.unwrap_or_else(|| "no elements returned".to_string())
        ));
    }

    // Save merged curated elements JSON to cache
    if let Some(path) = curated_cache_path() {
        if let Some(parent) = path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let vec_els: Vec<&Elements> = collected.values().collect();
        if let Ok(serialized) = serde_json::to_string(&vec_els) {
            let _ = fs::write(&path, serialized);
        }
    }

    Ok(FetchResult {
        satellites: assemble_curated_satellites(&collected),
        source: format!("live ({}/{})", collected.len(), SDR_CATALOG.len()),
    })
}

/// Fetch a single satellite by NORAD catalog number (for headless CLI `--passes`).
pub fn fetch_norad_id(norad_id: u64) -> Result<Satellite> {
    let url = format!(
        "https://celestrak.org/NORAD/elements/gp.php?CATNR={norad_id}&FORMAT=json"
    );
    if let Ok(resp) = ureq::get(&url)
        .set("User-Agent", "sattrack-sdr/0.2")
        .timeout(Duration::from_secs(12))
        .call()
    {
        if let Ok(body) = resp.into_string() {
            if let Ok(mut els) = parse_elements_json(&body) {
                if let Some(mut sat) = els.pop().and_then(Satellite::from_elements) {
                    if let Some(spec) = lookup_spec(norad_id) {
                        sat.name = spec.display_name.to_string();
                    }
                    return Ok(sat);
                }
            }
        }
    }

    // Fallback to curated catalog TLE if offline
    if let Some(spec) = lookup_spec(norad_id) {
        if let Some(mut sat) = Elements::from_tle(
            Some(spec.display_name.to_string()),
            spec.fallback_tle.0.as_bytes(),
            spec.fallback_tle.1.as_bytes(),
        )
        .ok()
        .and_then(Satellite::from_elements)
        {
            sat.name = spec.display_name.to_string();
            return Ok(sat);
        }
    }

    Err(anyhow!("No satellite found for NORAD ID {norad_id}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn curated_catalog_parses_all_fallback_tles() {
        let sats = assemble_curated_satellites(&HashMap::new());
        assert_eq!(sats.len(), SDR_CATALOG.len());
        assert_eq!(sats[0].norad_id, 59051); // Meteor-M2 4
        assert_eq!(sats[1].norad_id, 57166); // Meteor-M2 3
    }
}
