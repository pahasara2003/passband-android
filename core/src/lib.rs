//! JNI bridge to the orbit, CelesTrak and catalog code of sattrack.
#![allow(dead_code)]

mod celestrak;
mod config;
mod layout; // config.rs needs it
mod orbit;
mod sdr_catalog;

use chrono::Utc;
use config::Observer;
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jdouble, jint, jlong, jstring};
use jni::JNIEnv;
use orbit::{
    azimuth_cardinal, free_space_loss_db, loss_vs_overhead_db, received_dbm, signal_grade,
    slant_range_km, Satellite,
};
use sdr_catalog::{doppler_shift, downlink_power, lookup_spec, DownlinkChannel, RfBand};
use serde_json::{json, Value};
use std::sync::Mutex;

static SATS: Mutex<Vec<Satellite>> = Mutex::new(Vec::new());

fn observer(lat: f64, lon: f64, alt_m: f64) -> Observer {
    Observer { name: String::new(), lat_deg: lat, lon_deg: lon, alt_m }
}

fn gain_for(band: RfBand, gain_vhf: f64, gain_l: f64) -> f64 {
    match band {
        RfBand::LBand => gain_l,
        RfBand::Vhf | RfBand::Uhf => gain_vhf,
    }
}

/// Same rule as the desktop pass table: dBm when the transmit power is published, else a grade.
fn signal(norad: u64, dl: &DownlinkChannel, alt_km: f64, el_deg: f64, range_km: f64, gain: f64) -> Value {
    let below = loss_vs_overhead_db(alt_km, el_deg);
    let power = downlink_power(norad, dl.freq_mhz);
    json!({
        "grade": signal_grade(below),
        "belowOverheadDb": below,
        "lossDb": free_space_loss_db(range_km, dl.freq_mhz),
        "dbm": power.map(|p| received_dbm(p.eirp_dbm, range_km, dl.freq_mhz, gain)),
    })
}

fn passes_json(obs: &Observer, min_el: f64, hours: u32, gain_vhf: f64, gain_l: f64) -> Value {
    let now = Utc::now();
    // Clone so the per-second live() call never waits on a full pass search
    let sats = SATS.lock().unwrap().clone();
    let list: Vec<Value> = sats
        .iter()
        .filter_map(|sat| {
            let spec = lookup_spec(sat.norad_id)?;
            let st = sat.propagate(now, obs);
            let alt_km = st.map(|s| s.alt_km).unwrap_or(800.0);
            let passes: Vec<Value> = orbit::predict_passes(sat, obs, now, hours, min_el)
                .iter()
                .map(|p| {
                    let peak_range = slant_range_km(alt_km, p.max_el);
                    json!({
                        "aos": p.aos.timestamp_millis(),
                        "tca": p.tca.timestamp_millis(),
                        "los": p.los.timestamp_millis(),
                        "aosAz": p.aos_az,
                        "maxEl": p.max_el,
                        "maxElAz": p.max_el_az,
                        "losAz": p.los_az,
                        "durationSecs": p.duration_secs,
                        "visual": p.visual,
                        "path": format!("{} → {} → {}", azimuth_cardinal(p.aos_az),
                            azimuth_cardinal(p.max_el_az), azimuth_cardinal(p.los_az)),
                        "signal": spec.downlinks.iter().map(|dl| signal(sat.norad_id, dl, alt_km,
                            p.max_el, peak_range, gain_for(dl.band, gain_vhf, gain_l))).collect::<Vec<_>>(),
                        "sky": p.sky_track.iter().map(|s| json!([s.dt.timestamp_millis(), s.az_deg, s.el_deg])).collect::<Vec<_>>(),
                    })
                })
                .collect();
            Some(json!({
                "norad": sat.norad_id,
                "name": spec.display_name,
                "category": spec.category.label(),
                "badge": spec.category.short_badge(),
                "summary": spec.summary,
                "tleAgeDays": sat.tle_age_days(now),
                "el": st.map(|s| s.elevation_deg),
                "az": st.map(|s| s.azimuth_deg),
                "downlinks": spec.downlinks.iter().map(|dl| {
                    let power = downlink_power(sat.norad_id, dl.freq_mhz);
                    json!({
                        "freqMhz": dl.freq_mhz,
                        "band": dl.band.label(),
                        "service": dl.service,
                        "modulation": dl.modulation,
                        "bandwidth": dl.bandwidth,
                        "polarization": dl.polarization,
                        "notes": dl.notes,
                        "eirpDbm": power.map(|p| p.eirp_dbm),
                        "powerSource": power.map(|p| p.source),
                    })
                }).collect::<Vec<_>>(),
                "passes": passes,
            }))
        })
        .collect();
    json!({ "now": now.timestamp_millis(), "sats": list })
}

fn live_json(norad: u64, obs: &Observer, gain_vhf: f64, gain_l: f64) -> Value {
    let sats = SATS.lock().unwrap();
    let (Some(sat), Some(spec)) = (sats.iter().find(|s| s.norad_id == norad), lookup_spec(norad)) else {
        return Value::Null;
    };
    let Some(st) = sat.propagate(Utc::now(), obs) else {
        return Value::Null;
    };
    let downlinks: Vec<Value> = spec
        .downlinks
        .iter()
        .map(|dl| {
            let (rx, shift_khz) = doppler_shift(dl.freq_mhz, st.range_rate_km_s);
            json!({
                "rxMhz": rx,
                "shiftKhz": shift_khz,
                "signal": signal(norad, dl, st.alt_km, st.elevation_deg, st.range_km,
                    gain_for(dl.band, gain_vhf, gain_l)),
            })
        })
        .collect();
    json!({
        "az": st.azimuth_deg,
        "el": st.elevation_deg,
        "rangeKm": st.range_km,
        "rangeRateKmS": st.range_rate_km_s,
        "altKm": st.alt_km,
        "latDeg": st.lat_deg,
        "lonDeg": st.lon_deg,
        "speedKmS": st.speed_km_s,
        "sunlit": st.sunlit,
        "downlinks": downlinks,
    })
}

/// Every catalog satellite right now, with the point the sun is over.
fn positions_json(obs: &Observer) -> Value {
    let now = Utc::now();
    let sats: Vec<Value> = SATS.lock().unwrap().iter().filter_map(|sat| {
        let spec = lookup_spec(sat.norad_id)?;
        let st = sat.propagate(now, obs)?;
        Some(json!({
            "norad": sat.norad_id, "name": spec.display_name, "lat": st.lat_deg, "lon": st.lon_deg,
            "altKm": st.alt_km, "speedKmS": st.speed_km_s, "az": st.azimuth_deg, "el": st.elevation_deg,
        }))
    }).collect();
    let (sun_lat, sun_lon) = orbit::sun_subsolar_lat_lon(now);
    json!({ "now": now.timestamp_millis(), "sunLat": sun_lat, "sunLon": sun_lon, "sats": sats })
}

/// Ground track around now as [ms, lat, lon, elevation].
fn track_json(norad: u64, obs: &Observer) -> Value {
    let sats = SATS.lock().unwrap();
    let Some(sat) = sats.iter().find(|s| s.norad_id == norad) else { return json!([]) };
    let (past, future) = sat.ground_track(Utc::now(), obs, 45, 100, 20);
    past.iter().chain(future.iter().skip(1))
        .map(|p| json!([p.dt.timestamp_millis(), p.lat_deg, p.lon_deg, p.elevation_deg])).collect()
}

fn to_jstring(env: &mut JNIEnv, v: Value) -> jstring {
    env.new_string(v.to_string()).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Points the shared cache code at the app's cache folder, then loads cached or embedded elements.
#[no_mangle]
pub extern "system" fn Java_app_sattrack_Core_init<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    cache_dir: JString<'l>,
) -> jstring {
    let dir: String = env.get_string(&cache_dir).map(Into::into).unwrap_or_default();
    // dirs::cache_dir() reads XDG_CACHE_HOME on Android, which the system leaves unset
    std::env::set_var("XDG_CACHE_HOME", &dir);
    std::env::set_var("HOME", &dir);
    let (sats, source, needs_sync) = celestrak::load_initial_sdr_satellites();
    *SATS.lock().unwrap() = sats;
    to_jstring(&mut env, json!({ "source": source, "needsSync": needs_sync }))
}

/// Blocking network call: run it off the main thread.
#[no_mangle]
pub extern "system" fn Java_app_sattrack_Core_sync<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    force: jboolean,
) -> jstring {
    let out = match celestrak::sync_sdr_catalog(force != 0) {
        Ok(r) => {
            *SATS.lock().unwrap() = r.satellites;
            json!({ "ok": true, "source": r.source })
        }
        Err(e) => json!({ "ok": false, "error": e.to_string() }),
    };
    to_jstring(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_app_sattrack_Core_passes<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    lat: jdouble,
    lon: jdouble,
    alt_m: jdouble,
    min_el: jdouble,
    hours: jint,
    gain_vhf: jdouble,
    gain_l: jdouble,
) -> jstring {
    let v = passes_json(&observer(lat, lon, alt_m), min_el, hours.clamp(1, 240) as u32, gain_vhf, gain_l);
    to_jstring(&mut env, v)
}

#[no_mangle]
pub extern "system" fn Java_app_sattrack_Core_live<'l>(
    mut env: JNIEnv<'l>,
    _: JClass<'l>,
    norad: jlong,
    lat: jdouble,
    lon: jdouble,
    alt_m: jdouble,
    gain_vhf: jdouble,
    gain_l: jdouble,
) -> jstring {
    let v = live_json(norad as u64, &observer(lat, lon, alt_m), gain_vhf, gain_l);
    to_jstring(&mut env, v)
}

#[no_mangle]
pub extern "system" fn Java_app_sattrack_Core_positions<'l>(
    mut env: JNIEnv<'l>, _: JClass<'l>, lat: jdouble, lon: jdouble, alt_m: jdouble,
) -> jstring {
    let v = positions_json(&observer(lat, lon, alt_m));
    to_jstring(&mut env, v)
}

#[no_mangle]
pub extern "system" fn Java_app_sattrack_Core_track<'l>(
    mut env: JNIEnv<'l>, _: JClass<'l>, norad: jlong, lat: jdouble, lon: jdouble, alt_m: jdouble,
) -> jstring {
    let v = track_json(norad as u64, &observer(lat, lon, alt_m));
    to_jstring(&mut env, v)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn passes_and_live_json_have_expected_shape() {
        std::env::set_var("XDG_CACHE_HOME", std::env::temp_dir().join("sattrack-core-test"));
        let (sats, _, _) = celestrak::load_initial_sdr_satellites();
        let iss_norad = 25544;
        *SATS.lock().unwrap() = sats;
        let obs = Observer::default();
        let v = passes_json(&obs, 0.0, 48, 2.0, 20.0);
        let list = v["sats"].as_array().unwrap();
        assert_eq!(list.len(), sdr_catalog::SDR_CATALOG.len());
        let iss = list.iter().find(|s| s["norad"] == iss_norad).unwrap();
        let passes = iss["passes"].as_array().unwrap();
        assert!(!passes.is_empty());
        // One signal entry per downlink, and dBm only where power is published
        assert_eq!(passes[0]["signal"].as_array().unwrap().len(), iss["downlinks"].as_array().unwrap().len());
        assert!(passes[0]["signal"][0]["dbm"].is_number());
        assert!(passes[0]["signal"][1]["dbm"].is_null());
        let live = live_json(iss_norad, &obs, 2.0, 20.0);
        let shift = live["downlinks"][0]["shiftKhz"].as_f64().unwrap();
        assert!(shift.abs() < 5.0, "VHF Doppler stays within ±5 kHz: {shift}");
        // The map's position is where its ground track is now
        let map = positions_json(&obs);
        assert_eq!(map["sats"].as_array().unwrap().len(), sdr_catalog::SDR_CATALOG.len());
        let now = map["sats"].as_array().unwrap().iter().find(|s| s["norad"] == iss_norad).unwrap().clone();
        let track = track_json(iss_norad, &obs);
        let here = &track[45 * 3];
        assert!((here[1].as_f64().unwrap() - now["lat"].as_f64().unwrap()).abs() < 0.1);
        println!("{map}");
    }
}
