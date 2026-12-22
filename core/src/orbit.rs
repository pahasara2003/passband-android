use crate::config::Observer;
use chrono::{DateTime, Duration, NaiveDateTime, TimeZone, Utc};
use sgp4::{Constants, Elements, MinutesSinceEpoch};
use std::f64::consts::PI;

// WGS84 ellipsoid constants
const WGS84_A_KM: f64 = 6378.137;
const WGS84_F: f64 = 1.0 / 298.257_223_563;
const WGS84_E2: f64 = WGS84_F * (2.0 - WGS84_F);
const EARTH_MEAN_RADIUS_KM: f64 = 6371.0;
// Earth sidereal rotation rate (rad/s)
const OMEGA_E: f64 = 7.292_115_146_7e-5;
const DEG2RAD: f64 = PI / 180.0;
const RAD2DEG: f64 = 180.0 / PI;

#[derive(Debug, Clone)]
pub struct Satellite {
    pub name: String,
    pub norad_id: u64,
    pub constants: Constants,
    pub epoch_utc: DateTime<Utc>,
}

impl Satellite {
    pub fn from_elements(elements: Elements) -> Option<Self> {
        let constants = Constants::from_elements(&elements).ok()?;
        let name = elements
            .object_name
            .clone()
            .unwrap_or_else(|| format!("NORAD {}", elements.norad_id))
            .trim()
            .to_string();
        let norad_id = elements.norad_id;
        let epoch_utc = naive_to_utc(elements.datetime);
        Some(Self {
            name,
            norad_id,
            constants,
            epoch_utc,
        })
    }

    pub fn tle_age_days(&self, now: DateTime<Utc>) -> f64 {
        (now - self.epoch_utc).num_seconds() as f64 / 86400.0
    }

    pub fn propagate(&self, dt: DateTime<Utc>, observer: &Observer) -> Option<SatelliteState> {
        let mins = (dt - self.epoch_utc).num_milliseconds() as f64 / 60_000.0;
        let pred = self
            .constants
            .propagate(MinutesSinceEpoch(mins))
            .ok()?;

        let jd = datetime_to_jd(dt);
        let gmst = gmst_rad(jd);

        let (ecef_pos, ecef_vel) = teme_to_ecef(pred.position, pred.velocity, gmst);
        let (lat_deg, lon_deg, alt_km) = ecef_to_geodetic(ecef_pos);
        let speed_km_s = (pred.velocity[0].powi(2)
            + pred.velocity[1].powi(2)
            + pred.velocity[2].powi(2))
        .sqrt();

        let look = topocentric(ecef_pos, ecef_vel, observer);
        let sun_eci = sun_eci_km(jd);
        let sunlit = is_sat_sunlit(pred.position, sun_eci);

        Some(SatelliteState {
            lat_deg,
            lon_deg,
            alt_km,
            speed_km_s,
            azimuth_deg: look.azimuth_deg,
            elevation_deg: look.elevation_deg,
            range_km: look.range_km,
            range_rate_km_s: look.range_rate_km_s,
            sunlit,
        })
    }

    pub fn ground_track(
        &self,
        center: DateTime<Utc>,
        observer: &Observer,
        past_mins: i64,
        future_mins: i64,
        step_secs: i64,
    ) -> (Vec<GroundTrackPoint>, Vec<GroundTrackPoint>) {
        let mut past = Vec::new();
        let mut future = Vec::new();

        let mut offset = -past_mins * 60;
        while offset <= 0 {
            let t = center + Duration::seconds(offset);
            if let Some(st) = self.propagate(t, observer) {
                past.push(GroundTrackPoint {
                    dt: t,
                    lon_deg: st.lon_deg,
                    lat_deg: st.lat_deg,
                    elevation_deg: st.elevation_deg,
                    range_rate_km_s: st.range_rate_km_s,
                });
            }
            offset += step_secs;
        }

        let mut offset = 0;
        while offset <= future_mins * 60 {
            let t = center + Duration::seconds(offset);
            if let Some(st) = self.propagate(t, observer) {
                future.push(GroundTrackPoint {
                    dt: t,
                    lon_deg: st.lon_deg,
                    lat_deg: st.lat_deg,
                    elevation_deg: st.elevation_deg,
                    range_rate_km_s: st.range_rate_km_s,
                });
            }
            offset += step_secs;
        }

        (past, future)
    }
}

#[derive(Debug, Clone, Copy)]
pub struct GroundTrackPoint {
    pub dt: DateTime<Utc>,
    pub lon_deg: f64,
    pub lat_deg: f64,
    pub elevation_deg: f64,
    pub range_rate_km_s: f64,
}

#[derive(Debug, Clone, Copy)]
pub struct SkyTrackPoint {
    pub dt: DateTime<Utc>,
    pub az_deg: f64,
    pub el_deg: f64,
    pub range_rate_km_s: f64,
}

#[derive(Debug, Clone, Copy)]
pub struct SatelliteState {
    pub lat_deg: f64,
    pub lon_deg: f64,
    pub alt_km: f64,
    pub speed_km_s: f64,
    pub azimuth_deg: f64,
    pub elevation_deg: f64,
    pub range_km: f64,
    pub range_rate_km_s: f64,
    pub sunlit: bool,
}

#[derive(Debug, Clone, Copy)]
pub struct LookAngles {
    pub azimuth_deg: f64,
    pub elevation_deg: f64,
    pub range_km: f64,
    pub range_rate_km_s: f64,
}

#[derive(Debug, Clone)]
pub struct PassPrediction {
    pub aos: DateTime<Utc>,
    pub tca: DateTime<Utc>,
    pub los: DateTime<Utc>,
    pub aos_az: f64,
    pub max_el: f64,
    pub max_el_az: f64,
    pub los_az: f64,
    pub duration_secs: i64,
    pub visual: bool,
    pub sunlit_at_tca: bool,
    pub sky_track: Vec<SkyTrackPoint>,
}

fn naive_to_utc(ndt: NaiveDateTime) -> DateTime<Utc> {
    Utc.from_utc_datetime(&ndt)
}

pub fn datetime_to_jd(dt: DateTime<Utc>) -> f64 {
    // Unix epoch 1970-01-01T00:00:00Z = JD 2440587.5
    let secs = dt.timestamp() as f64 + dt.timestamp_subsec_nanos() as f64 * 1e-9;
    2_440_587.5 + secs / 86_400.0
}

/// IAU-82 Greenwich Mean Sidereal Time in radians [0, 2*PI).
pub fn gmst_rad(jd: f64) -> f64 {
    let t = (jd - 2_451_545.0) / 36_525.0;
    let gmst_sec = 67_310.54841
        + (876_600.0 * 3600.0 + 8_640_184.812_866) * t
        + 0.093_104 * t * t
        - 6.2e-6 * t * t * t;
    let rad = (gmst_sec % 86_400.0) * (2.0 * PI / 86_400.0);
    rad.rem_euclid(2.0 * PI)
}

/// Rotate TEME ECI position & velocity into ECEF.
pub fn teme_to_ecef(
    pos_km: [f64; 3],
    vel_km_s: [f64; 3],
    gmst: f64,
) -> ([f64; 3], [f64; 3]) {
    let cos_g = gmst.cos();
    let sin_g = gmst.sin();

    let x = cos_g * pos_km[0] + sin_g * pos_km[1];
    let y = -sin_g * pos_km[0] + cos_g * pos_km[1];
    let z = pos_km[2];

    let vx = cos_g * vel_km_s[0] + sin_g * vel_km_s[1] + OMEGA_E * y;
    let vy = -sin_g * vel_km_s[0] + cos_g * vel_km_s[1] - OMEGA_E * x;
    let vz = vel_km_s[2];

    ([x, y, z], [vx, vy, vz])
}

/// Convert ECEF (km) to WGS84 geodetic (lat_deg, lon_deg, alt_km).
pub fn ecef_to_geodetic(ecef: [f64; 3]) -> (f64, f64, f64) {
    let (x, y, z) = (ecef[0], ecef[1], ecef[2]);
    let lon = y.atan2(x);
    let r = (x * x + y * y).sqrt();

    let mut lat = z.atan2(r * (1.0 - WGS84_E2));
    for _ in 0..6 {
        let sin_lat = lat.sin();
        let n = WGS84_A_KM / (1.0 - WGS84_E2 * sin_lat * sin_lat).sqrt();
        lat = (z + WGS84_E2 * n * sin_lat).atan2(r);
    }

    let sin_lat = lat.sin();
    let cos_lat = lat.cos();
    let n = WGS84_A_KM / (1.0 - WGS84_E2 * sin_lat * sin_lat).sqrt();
    let alt_km = if cos_lat.abs() > 1e-10 {
        r / cos_lat - n
    } else {
        z.abs() / sin_lat.abs() - n * (1.0 - WGS84_E2)
    };

    (lat * RAD2DEG, lon * RAD2DEG, alt_km)
}

/// Convert WGS84 geodetic (lat_deg, lon_deg, alt_km) to ECEF (km).
pub fn geodetic_to_ecef(lat_deg: f64, lon_deg: f64, alt_km: f64) -> [f64; 3] {
    let lat = lat_deg * DEG2RAD;
    let lon = lon_deg * DEG2RAD;
    let sin_lat = lat.sin();
    let cos_lat = lat.cos();
    let n = WGS84_A_KM / (1.0 - WGS84_E2 * sin_lat * sin_lat).sqrt();

    let x = (n + alt_km) * cos_lat * lon.cos();
    let y = (n + alt_km) * cos_lat * lon.sin();
    let z = (n * (1.0 - WGS84_E2) + alt_km) * sin_lat;
    [x, y, z]
}

/// Compute topocentric look angles (Azimuth, Elevation, Slant Range, Range Rate).
pub fn topocentric(
    sat_ecef: [f64; 3],
    sat_vel_ecef: [f64; 3],
    observer: &Observer,
) -> LookAngles {
    let obs_ecef = geodetic_to_ecef(observer.lat_deg, observer.lon_deg, observer.alt_m / 1000.0);
    let rx = sat_ecef[0] - obs_ecef[0];
    let ry = sat_ecef[1] - obs_ecef[1];
    let rz = sat_ecef[2] - obs_ecef[2];

    let range_km = (rx * rx + ry * ry + rz * rz).sqrt().max(1e-9);
    let range_rate_km_s =
        (rx * sat_vel_ecef[0] + ry * sat_vel_ecef[1] + rz * sat_vel_ecef[2]) / range_km;

    let lat = observer.lat_deg * DEG2RAD;
    let lon = observer.lon_deg * DEG2RAD;
    let sin_lat = lat.sin();
    let cos_lat = lat.cos();
    let sin_lon = lon.sin();
    let cos_lon = lon.cos();

    // ENU frame
    let east = -sin_lon * rx + cos_lon * ry;
    let north = -sin_lat * cos_lon * rx - sin_lat * sin_lon * ry + cos_lat * rz;
    let up = cos_lat * cos_lon * rx + cos_lat * sin_lon * ry + sin_lat * rz;

    let azimuth_deg = (east.atan2(north) * RAD2DEG).rem_euclid(360.0);
    let elevation_deg = (up / range_km).clamp(-1.0, 1.0).asin() * RAD2DEG;

    LookAngles {
        azimuth_deg,
        elevation_deg,
        range_km,
        range_rate_km_s,
    }
}

/// Low-precision Astronomical Almanac solar position in ECI (km).
pub fn sun_eci_km(jd: f64) -> [f64; 3] {
    let n = jd - 2_451_545.0;
    let l = (280.460 + 0.985_647_4 * n).rem_euclid(360.0) * DEG2RAD;
    let g = (357.528 + 0.985_600_3 * n).rem_euclid(360.0) * DEG2RAD;
    let lambda = l + (1.915 * g.sin() + 0.020 * (2.0 * g).sin()) * DEG2RAD;
    let eps = (23.439 - 0.000_000_4 * n) * DEG2RAD;
    let r_au = 1.000_14 - 0.016_71 * g.cos() - 0.000_14 * (2.0 * g).cos();
    let r_km = r_au * 149_597_870.7;

    let x = r_km * lambda.cos();
    let y = r_km * eps.cos() * lambda.sin();
    let z = r_km * eps.sin() * lambda.sin();
    [x, y, z]
}

/// Cylindrical Earth shadow test for satellite illumination.
pub fn is_sat_sunlit(sat_eci: [f64; 3], sun_eci: [f64; 3]) -> bool {
    let sun_norm = (sun_eci[0].powi(2) + sun_eci[1].powi(2) + sun_eci[2].powi(2)).sqrt();
    if sun_norm < 1.0 {
        return true;
    }
    let su = [
        sun_eci[0] / sun_norm,
        sun_eci[1] / sun_norm,
        sun_eci[2] / sun_norm,
    ];
    let proj = sat_eci[0] * su[0] + sat_eci[1] * su[1] + sat_eci[2] * su[2];
    if proj > 0.0 {
        return true; // Sunward side of Earth
    }
    // Perpendicular distance from Earth-Sun shadow axis
    let px = sat_eci[0] - proj * su[0];
    let py = sat_eci[1] - proj * su[1];
    let pz = sat_eci[2] - proj * su[2];
    let perp = (px * px + py * py + pz * pz).sqrt();
    perp > EARTH_MEAN_RADIUS_KM
}

/// Solar elevation angle at observer location (deg).
pub fn sun_elevation_deg(dt: DateTime<Utc>, observer: &Observer) -> f64 {
    let jd = datetime_to_jd(dt);
    let gmst = gmst_rad(jd);
    let sun_eci = sun_eci_km(jd);
    let (sun_ecef, _) = teme_to_ecef(sun_eci, [0.0; 3], gmst);
    topocentric(sun_ecef, [0.0; 3], observer).elevation_deg
}

/// Sub-solar point (lat_deg, lon_deg) on Earth at `dt`.
pub fn sun_subsolar_lat_lon(dt: DateTime<Utc>) -> (f64, f64) {
    let jd = datetime_to_jd(dt);
    let gmst = gmst_rad(jd);
    let sun_eci = sun_eci_km(jd);
    let (sun_ecef, _) = teme_to_ecef(sun_eci, [0.0; 3], gmst);
    let r = (sun_ecef[0].powi(2) + sun_ecef[1].powi(2) + sun_ecef[2].powi(2)).sqrt();
    let lat = (sun_ecef[2] / r).clamp(-1.0, 1.0).asin() * RAD2DEG;
    let lon = sun_ecef[1].atan2(sun_ecef[0]) * RAD2DEG;
    (lat, lon)
}

/// Predict upcoming passes over `hours` with max elevation >= `min_elevation_deg`.
pub fn predict_passes(
    sat: &Satellite,
    observer: &Observer,
    start: DateTime<Utc>,
    hours: u32,
    min_elevation_deg: f64,
) -> Vec<PassPrediction> {
    let mut passes = Vec::new();
    let total_secs = hours as i64 * 3600;
    let step_secs: i64 = 30;

    let eval_el = |t: DateTime<Utc>| -> Option<f64> {
        sat.propagate(t, observer).map(|s| s.elevation_deg)
    };

    let initial_now_el = match eval_el(start) {
        Some(e) => e,
        None => return passes,
    };

    // If a LEO/MEO pass is already underway (above horizon, < 20,000 km), rewind up to 30m
    // so we capture its true AOS, true peak elevation, and full sky trajectory until LOS.
    let is_leo_live = initial_now_el > 0.0
        && sat
            .propagate(start, observer)
            .map(|s| s.alt_km < 20_000.0)
            .unwrap_or(false);
    let mut t = if is_leo_live {
        start - Duration::minutes(30)
    } else {
        start
    };
    let end = start + Duration::seconds(total_secs);

    let mut prev_t = t;
    let initial_el = match eval_el(t) {
        Some(e) => e,
        None => return passes,
    };

    let mut in_pass = initial_el > 0.0;
    let mut aos_time = if in_pass { Some(t) } else { None };
    let mut max_el = initial_el;
    let mut tca_time = t;

    while t < end {
        t += Duration::seconds(step_secs);
        let Some(el) = eval_el(t) else {
            break;
        };

        if !in_pass && el > 0.0 {
            // Refine AOS between prev_t and t
            let aos = refine_crossing(sat, observer, prev_t, t, true);
            in_pass = true;
            aos_time = Some(aos);
            max_el = el;
            tca_time = t;
        } else if in_pass {
            if el > max_el {
                max_el = el;
                tca_time = t;
            }
            if el <= 0.0 {
                // Refine LOS between prev_t and t
                let los = refine_crossing(sat, observer, prev_t, t, false);
                if let Some(aos) = aos_time {
                    // Refine TCA around tca_time
                    let (refined_tca, refined_max_el) = refine_max_elevation(
                        sat,
                        observer,
                        (tca_time - Duration::seconds(step_secs)).max(aos),
                        (tca_time + Duration::seconds(step_secs)).min(los),
                    );
                    if refined_max_el >= min_elevation_deg && los >= start {
                        if let Some(pass) =
                            build_pass(sat, observer, aos, refined_tca, los)
                        {
                            passes.push(pass);
                        }
                    }
                }
                in_pass = false;
                aos_time = None;
                max_el = -90.0;
            }
        }

        prev_t = t;
    }

    // Handle a pass still ongoing at the end of the search window (e.g., MEO/GEO)
    if in_pass {
        if let Some(aos) = aos_time {
            let (refined_tca, refined_max_el) = refine_max_elevation(
                sat,
                observer,
                (tca_time - Duration::seconds(step_secs)).max(aos),
                (tca_time + Duration::seconds(step_secs)).min(end),
            );
            if refined_max_el >= min_elevation_deg {
                if let Some(pass) = build_pass(sat, observer, aos, refined_tca, end) {
                    passes.push(pass);
                }
            }
        }
    }

    passes
}

fn refine_crossing(
    sat: &Satellite,
    observer: &Observer,
    mut lo: DateTime<Utc>,
    mut hi: DateTime<Utc>,
    rising: bool,
) -> DateTime<Utc> {
    for _ in 0..16 {
        let mid = lo + Duration::milliseconds((hi - lo).num_milliseconds() / 2);
        let el = sat
            .propagate(mid, observer)
            .map(|s| s.elevation_deg)
            .unwrap_or(-1.0);
        if (rising && el < 0.0) || (!rising && el > 0.0) {
            lo = mid;
        } else {
            hi = mid;
        }
    }
    lo + Duration::milliseconds((hi - lo).num_milliseconds() / 2)
}

fn refine_max_elevation(
    sat: &Satellite,
    observer: &Observer,
    mut lo: DateTime<Utc>,
    mut hi: DateTime<Utc>,
) -> (DateTime<Utc>, f64) {
    // Golden-section / ternary search for unimodal elevation peak
    for _ in 0..18 {
        let span = (hi - lo).num_milliseconds();
        if span <= 500 {
            break;
        }
        let m1 = lo + Duration::milliseconds(span / 3);
        let m2 = hi - Duration::milliseconds(span / 3);
        let e1 = sat
            .propagate(m1, observer)
            .map(|s| s.elevation_deg)
            .unwrap_or(-90.0);
        let e2 = sat
            .propagate(m2, observer)
            .map(|s| s.elevation_deg)
            .unwrap_or(-90.0);
        if e1 < e2 {
            lo = m1;
        } else {
            hi = m2;
        }
    }
    let mid = lo + Duration::milliseconds((hi - lo).num_milliseconds() / 2);
    let el = sat
        .propagate(mid, observer)
        .map(|s| s.elevation_deg)
        .unwrap_or(-90.0);
    (mid, el)
}

fn build_pass(
    sat: &Satellite,
    observer: &Observer,
    aos: DateTime<Utc>,
    tca: DateTime<Utc>,
    los: DateTime<Utc>,
) -> Option<PassPrediction> {
    let aos_st = sat.propagate(aos, observer)?;
    let tca_st = sat.propagate(tca, observer)?;
    let los_st = sat.propagate(los, observer)?;

    let sun_el = sun_elevation_deg(tca, observer);
    let visual = tca_st.sunlit && sun_el < -6.0;

    let duration_secs = (los - aos).num_seconds().max(0);
    let samples = 48usize;
    let mut sky_track = Vec::with_capacity(samples + 1);
    for i in 0..=samples {
        let frac = i as f64 / samples as f64;
        let t = aos + Duration::milliseconds((duration_secs as f64 * 1000.0 * frac) as i64);
        if let Some(st) = sat.propagate(t, observer) {
            sky_track.push(SkyTrackPoint {
                dt: t,
                az_deg: st.azimuth_deg,
                el_deg: st.elevation_deg.max(0.0),
                range_rate_km_s: st.range_rate_km_s,
            });
        }
    }

    Some(PassPrediction {
        aos,
        tca,
        los,
        aos_az: aos_st.azimuth_deg,
        max_el: tca_st.elevation_deg,
        max_el_az: tca_st.azimuth_deg,
        los_az: los_st.azimuth_deg,
        duration_secs,
        visual,
        sunlit_at_tca: tca_st.sunlit,
        sky_track,
    })
}

pub fn azimuth_cardinal(az: f64) -> &'static str {
    const DIRS: [&str; 16] = [
        "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW",
        "NW", "NNW",
    ];
    let idx = (((az.rem_euclid(360.0) + 11.25) / 22.5) as usize) % 16;
    DIRS[idx]
}

/// Distance from a ground station to a satellite at `alt_km` seen at `el_deg`
/// elevation, on a spherical Earth.
pub fn slant_range_km(alt_km: f64, el_deg: f64) -> f64 {
    let r = EARTH_MEAN_RADIUS_KM;
    let e = el_deg.max(0.0) * DEG2RAD;
    ((r + alt_km).powi(2) - (r * e.cos()).powi(2)).sqrt() - r * e.sin()
}

/// Free-space path loss in dB for a distance in km and a frequency in MHz.
pub fn free_space_loss_db(range_km: f64, freq_mhz: f64) -> f64 {
    20.0 * range_km.max(1.0).log10() + 20.0 * freq_mhz.max(1e-3).log10() + 32.44
}

/// How much weaker (dB) the signal is than with the satellite straight overhead.
/// Distance only: ignores the satellite's antenna pattern, polarization and weather.
pub fn loss_vs_overhead_db(alt_km: f64, el_deg: f64) -> f64 {
    20.0 * (slant_range_km(alt_km, el_deg) / alt_km.max(1.0)).log10()
}

/// Received power (dBm) at the antenna port: EIRP − free-space loss + antenna gain.
/// Ignores polarization mismatch, cable loss, weather and the satellite's antenna pattern.
pub fn received_dbm(eirp_dbm: f64, range_km: f64, freq_mhz: f64, rx_gain_dbi: f64) -> f64 {
    eirp_dbm - free_space_loss_db(range_km, freq_mhz) + rx_gain_dbi
}

/// A word for a distance-only signal estimate.
pub fn signal_grade(db_below_overhead: f64) -> &'static str {
    if db_below_overhead < 3.0 {
        "Strong"
    } else if db_below_overhead < 6.0 {
        "Good"
    } else if db_below_overhead < 9.0 {
        "Fair"
    } else {
        "Weak"
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn signal_geometry_matches_known_values() {
        // Overhead the slant range is the altitude: no loss vs overhead
        assert!((slant_range_km(800.0, 90.0) - 800.0).abs() < 1e-6);
        assert!(loss_vs_overhead_db(800.0, 90.0).abs() < 1e-9);
        // 800 km LEO on the horizon is about 3,200 km away, roughly 12 dB down
        let horizon = slant_range_km(800.0, 0.0);
        assert!((3100.0..3300.0).contains(&horizon), "{horizon}");
        assert!((11.5..12.5).contains(&loss_vs_overhead_db(800.0, 0.0)));
        // 137.9 MHz over 1,000 km: about 135.2 dB of free-space loss
        assert!((free_space_loss_db(1000.0, 137.9) - 135.23).abs() < 0.05);
        assert_eq!(signal_grade(1.0), "Strong");
        assert_eq!(signal_grade(4.0), "Good");
        assert_eq!(signal_grade(7.5), "Fair");
        assert_eq!(signal_grade(11.0), "Weak");
        // 5 W (37 dBm) over 1,000 km at 145.8 MHz into a 2 dBi antenna ≈ −96.7 dBm
        let rx = received_dbm(37.0, 1000.0, 145.8, 2.0);
        assert!((rx + 96.71).abs() < 0.05, "{rx}");
    }

    #[test]
    fn geodetic_ecef_roundtrip() {
        let lat = 51.4769;
        let lon = -0.0005;
        let alt = 0.05;
        let ecef = geodetic_to_ecef(lat, lon, alt);
        let (lat2, lon2, alt2) = ecef_to_geodetic(ecef);
        assert!((lat - lat2).abs() < 1e-8);
        assert!((lon - lon2).abs() < 1e-8);
        assert!((alt - alt2).abs() < 1e-6);
    }

    #[test]
    fn zenith_elevation_is_90() {
        let obs = Observer {
            name: "Test".into(),
            lat_deg: 35.0,
            lon_deg: -120.0,
            alt_m: 100.0,
        };
        let sat_ecef = geodetic_to_ecef(35.0, -120.0, 420.0);
        let look = topocentric(sat_ecef, [0.0; 3], &obs);
        assert!((look.elevation_deg - 90.0).abs() < 1e-5);
        assert!((look.range_km - 419.9).abs() < 0.01);
    }

    #[test]
    fn iss_tle_propagates_and_predicts_passes() {
        let line1 = "1 25544U 98067A   24347.50000000  .00016717  00000-0  30120-3 0  9996";
        let line2 = "2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.49815350486121";
        let elems = Elements::from_tle(
            Some("ISS (ZARYA)".to_string()),
            line1.as_bytes(),
            line2.as_bytes(),
        )
        .expect("valid ISS TLE");
        let sat = Satellite::from_elements(elems).expect("valid satellite");
        let obs = Observer::default();
        let st = sat.propagate(sat.epoch_utc, &obs).expect("propagation");
        assert!(st.alt_km > 350.0 && st.alt_km < 470.0);
        assert!(st.speed_km_s > 7.0 && st.speed_km_s < 8.0);

        let passes = predict_passes(&sat, &obs, sat.epoch_utc, 24, 10.0);
        assert!(!passes.is_empty(), "ISS should have >=1 pass in 24h");
        for p in &passes {
            assert!(p.aos <= p.tca && p.tca <= p.los);
            assert!(p.max_el >= 10.0);
        }
    }
}
