/// Curated database of active satellites receivable with an RTL-SDR (24 MHz – 1766 MHz),
/// including VHF weather LRPT, L-band HRPT/AHRPT/LRIT, ISS/CubeSat SSTV imagery,
/// and VHF/UHF amateur FM repeaters & transponders.

const SPEED_OF_LIGHT_KM_S: f64 = 299_792.458;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SdrCategory {
    Weather,
    Sstv,
    AmateurFm,
    Telemetry,
}

impl SdrCategory {
    pub fn label(self) -> &'static str {
        match self {
            SdrCategory::Weather => "Weather Imagery",
            SdrCategory::Sstv => "SSTV & Space Imagery",
            SdrCategory::AmateurFm => "FM & Transponders",
            SdrCategory::Telemetry => "Telemetry & Digital",
        }
    }

    pub fn short_badge(self) -> &'static str {
        match self {
            SdrCategory::Weather => "WEATHER",
            SdrCategory::Sstv => "SSTV / IMG",
            SdrCategory::AmateurFm => "VOICE / XPDR",
            SdrCategory::Telemetry => "TELEMETRY",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RfBand {
    Vhf,
    Uhf,
    LBand,
}

impl RfBand {
    pub fn label(self) -> &'static str {
        match self {
            RfBand::Vhf => "VHF",
            RfBand::Uhf => "UHF",
            RfBand::LBand => "L-band",
        }
    }
}

#[derive(Debug, Clone, Copy)]
pub struct DownlinkChannel {
    pub freq_mhz: f64,
    pub band: RfBand,
    pub service: &'static str,
    pub modulation: &'static str,
    pub bandwidth: &'static str,
    pub polarization: &'static str,
    pub notes: &'static str,
}

#[derive(Debug, Clone, Copy)]
pub struct SdrSatelliteSpec {
    pub norad_id: u64,
    pub display_name: &'static str,
    pub category: SdrCategory,
    pub summary: &'static str,
    pub downlinks: &'static [DownlinkChannel],
    pub fallback_tle: (&'static str, &'static str),
}

impl SdrSatelliteSpec {
    pub fn primary_downlink(&self) -> &'static DownlinkChannel {
        &self.downlinks[0]
    }
}

/// Compute live Doppler-corrected receive frequency `(rx_mhz, shift_khz)` from
/// nominal transmitter frequency (MHz) and topocentric range-rate (km/s).
pub fn doppler_shift(freq_mhz: f64, range_rate_km_s: f64) -> (f64, f64) {
    let shift_mhz = -freq_mhz * (range_rate_km_s / SPEED_OF_LIGHT_KM_S);
    let rx_mhz = freq_mhz + shift_mhz;
    let shift_khz = shift_mhz * 1000.0;
    (rx_mhz, shift_khz)
}

pub fn lookup_spec(norad_id: u64) -> Option<&'static SdrSatelliteSpec> {
    SDR_CATALOG.iter().find(|s| s.norad_id == norad_id)
}

pub const SDR_CATALOG: &[SdrSatelliteSpec] = &[
    // ── Weather Imagery (VHF 137 MHz LRPT & L-Band HRPT / LRIT / AHRPT) ────────
    SdrSatelliteSpec {
        norad_id: 59051,
        display_name: "Meteor-M2 4",
        category: SdrCategory::Weather,
        summary: "Primary active VHF 137.9 MHz LRPT & 1.7 GHz HRPT polar weather imager",
        downlinks: &[
            DownlinkChannel {
                freq_mhz: 137.900,
                band: RfBand::Vhf,
                service: "LRPT Weather Imagery",
                modulation: "OQPSK 72k / 80k",
                bandwidth: "120 kHz",
                polarization: "RHCP",
                notes: "V-Dipole or QFH antenna · Decode with SatDump (Meteor M2-x LRPT)",
            },
            DownlinkChannel {
                freq_mhz: 137.100,
                band: RfBand::Vhf,
                service: "LRPT Alternate Channel",
                modulation: "OQPSK 72k / 80k",
                bandwidth: "120 kHz",
                polarization: "RHCP",
                notes: "Secondary VHF frequency used during orbital conflict tests",
            },
            DownlinkChannel {
                freq_mhz: 1700.000,
                band: RfBand::LBand,
                service: "HRPT Full-Res Imagery",
                modulation: "BPSK 665.4 kbps",
                bandwidth: "3.0 MHz",
                polarization: "RHCP",
                notes: "L-band dish/helix + 1.7 GHz SAW LNA · RTL-SDR @ 2.4 MSPS",
            },
        ],
        fallback_tle: (
            "1 59051U 24039A   26346.50000000  .00000120  00000-0  72000-4 0  9990",
            "2 59051  98.7020 340.1200 0004500  92.3000 267.8500 14.21550000143803",
        ),
    },
    SdrSatelliteSpec {
        norad_id: 57166,
        display_name: "Meteor-M2 3",
        category: SdrCategory::Weather,
        summary: "Active VHF 137.9 MHz LRPT & L-band HRPT polar meteorological satellite",
        downlinks: &[
            DownlinkChannel {
                freq_mhz: 137.900,
                band: RfBand::Vhf,
                service: "LRPT Weather Imagery",
                modulation: "OQPSK 72k / 80k",
                bandwidth: "120 kHz",
                polarization: "RHCP",
                notes: "V-Dipole or QFH antenna · Decode with SatDump (72k / 80k OQPSK)",
            },
            DownlinkChannel {
                freq_mhz: 137.100,
                band: RfBand::Vhf,
                service: "LRPT Alternate Channel",
                modulation: "OQPSK 72k / 80k",
                bandwidth: "120 kHz",
                polarization: "RHCP",
                notes: "Backup VHF LRPT channel when coordinated with M2-4",
            },
            DownlinkChannel {
                freq_mhz: 1700.000,
                band: RfBand::LBand,
                service: "HRPT Full-Res Imagery",
                modulation: "BPSK 665.4 kbps",
                bandwidth: "3.0 MHz",
                polarization: "RHCP",
                notes: "L-band dish/helix + 1.7 GHz SAW LNA · Decode with SatDump",
            },
        ],
        fallback_tle: (
            "1 57166U 23091A   26346.50000000  .00000115  00000-0  69000-4 0  9992",
            "2 57166  98.5800 215.4000 0005100 110.2000 249.9500 14.23100000179208",
        ),
    },

    // ── SSTV, Space Station & CubeSat Imagery (VHF / UHF) ──────────────────────
    SdrSatelliteSpec {
        norad_id: 25544,
        display_name: "ISS (Zarya)",
        category: SdrCategory::Sstv,
        summary: "ARISS 145.800 MHz PD120 SSTV images, 437.800 MHz FM repeater & APRS",
        downlinks: &[
            DownlinkChannel {
                freq_mhz: 145.800,
                band: RfBand::Vhf,
                service: "SSTV (PD120) & Crew Voice",
                modulation: "NFM",
                bandwidth: "25 kHz",
                polarization: "Circular / Lin",
                notes: "Very strong signal even on whip/V-dipole · Decode PD120 SSTV via QSSTV",
            },
            DownlinkChannel {
                freq_mhz: 437.800,
                band: RfBand::Uhf,
                service: "Crossband FM Repeater",
                modulation: "NFM",
                bandwidth: "25 kHz",
                polarization: "Circular / Lin",
                notes: "Voice repeater, on only when ARISS enables it (±10 kHz UHF Doppler)",
            },
            DownlinkChannel {
                freq_mhz: 145.825,
                band: RfBand::Vhf,
                service: "APRS Packet Digipeater",
                modulation: "AFSK 1200 bd",
                bandwidth: "15 kHz",
                polarization: "Linear",
                notes: "AX.25 packet bursts · Decode with Direwolf or SDR++",
            },
            DownlinkChannel {
                freq_mhz: 437.825,
                band: RfBand::Uhf,
                service: "APRS Packet (UHF)",
                modulation: "AFSK 1200 bd",
                bandwidth: "15 kHz",
                polarization: "Linear",
                notes: "AX.25 packet bursts, ±10 kHz Doppler",
            },
        ],
        fallback_tle: (
            "1 25544U 98067A   26346.54933051  .00012971  00000-0  23410-3 0  9994",
            "2 25544  51.6309 137.3474 0007188 122.0842 238.0845 15.49851344599409",
        ),
    },

    // ── Amateur FM & Telemetry (VHF / UHF) ─────────────────────────────────────
    SdrSatelliteSpec {
        norad_id: 27607,
        display_name: "SO-50 (SaudiSat-1C)",
        category: SdrCategory::AmateurFm,
        summary: "436.795 MHz FM voice repeater, busiest on weekends",
        downlinks: &[DownlinkChannel {
            freq_mhz: 436.795,
            band: RfBand::Uhf,
            service: "FM Voice Repeater",
            modulation: "NFM",
            bandwidth: "15 kHz",
            polarization: "Linear",
            notes: "Weak (~250 mW) · Point the V-dipole and twist it for polarization · ±10 kHz Doppler",
        }],
        fallback_tle: (
            "1 27607U 02058C   26353.50497464  .00000316  00000+0  55434-4 0  9999",
            "2 27607  64.5527 275.4674 0064872 227.9554 131.6021 14.83408006291942",
        ),
    },
    SdrSatelliteSpec {
        norad_id: 39444,
        display_name: "AO-73 (FUNcube-1)",
        category: SdrCategory::Telemetry,
        summary: "145.935 MHz BPSK telemetry beacon, good for testing your setup",
        downlinks: &[DownlinkChannel {
            freq_mhz: 145.935,
            band: RfBand::Vhf,
            service: "Telemetry Beacon",
            modulation: "BPSK 1200 bd (USB)",
            bandwidth: "3 kHz",
            polarization: "Linear",
            notes: "Decode with FUNcube Dashboard · Beacon may only be on in eclipse",
        }],
        fallback_tle: (
            "1 39444U 13066AE  26353.65983606  .00003183  00000+0  18829-3 0  9997",
            "2 39444  97.8504 329.5456 0032835 293.3881  66.3896 15.11791388707666",
        ),
    },
    SdrSatelliteSpec {
        norad_id: 44909,
        display_name: "RS-44 (DOSAAF-85)",
        category: SdrCategory::AmateurFm,
        summary: "435.605 MHz Morse beacon, always a good first signal",
        downlinks: &[
            DownlinkChannel {
                freq_mhz: 435.605,
                band: RfBand::Uhf,
                service: "Morse Beacon",
                modulation: "CW",
                bandwidth: "500 Hz",
                polarization: "Linear",
                notes: "Sends RS44 about every 10 seconds",
            },
            DownlinkChannel {
                freq_mhz: 435.640,
                band: RfBand::Uhf,
                service: "Linear Transponder",
                modulation: "USB / CW",
                bandwidth: "60 kHz",
                polarization: "Linear",
                notes: "Voice and Morse from 435.610 to 435.670 MHz when someone is talking",
            },
        ],
        fallback_tle: (
            "1 44909U 19096E   26362.82977075  .00000008  00000+0 -18184-4 0  9999",
            "2 44909  82.5196 210.3621 0218241  49.4345 312.5529 12.79751149327242",
        ),
    },
    SdrSatelliteSpec {
        norad_id: 61781,
        display_name: "AO-123 (ASRTU-1)",
        category: SdrCategory::AmateurFm,
        summary: "435.400 MHz FM repeater and telemetry",
        downlinks: &[
            DownlinkChannel {
                freq_mhz: 435.400,
                band: RfBand::Uhf,
                service: "FM Repeater & Telemetry",
                modulation: "NFM / BPSK 9600 bd",
                bandwidth: "15 kHz",
                polarization: "Linear",
                notes: "The repeater is not always on; telemetry sounds like noise bursts",
            },
        ],
        fallback_tle: (
            "1 61781U 24199AY  26362.95693722  .00006570  00000+0  17514-3 0  9998",
            "2 61781  97.2701 229.8737 0012270 335.6057  24.4606 15.38422392163843",
        ),
    },
    SdrSatelliteSpec {
        norad_id: 69935,
        display_name: "KOSTKA",
        category: SdrCategory::Telemetry,
        summary: "436.870 MHz student CubeSat with telemetry and a Morse beacon",
        downlinks: &[
            DownlinkChannel {
                freq_mhz: 436.870,
                band: RfBand::Uhf,
                service: "Telemetry & Digipeater",
                modulation: "GFSK 9600 bd",
                bandwidth: "15 kHz",
                polarization: "Linear",
                notes: "AX.25 packets, heard as short noise bursts",
            },
            DownlinkChannel {
                freq_mhz: 436.870,
                band: RfBand::Uhf,
                service: "Morse Beacon",
                modulation: "CW",
                bandwidth: "500 Hz",
                polarization: "Linear",
                notes: "Same frequency as the telemetry",
            },
        ],
        fallback_tle: (
            "1 69935U 26156BU  26362.61928140  .00001512  00000+0  15023-3 0  9994",
            "2 69935  97.7378 260.2233 0008604 301.2688  58.7689 14.93169205 26000",
        ),
    },
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_power_entry_matches_a_catalog_downlink() {
        for p in DOWNLINK_POWER {
            let spec = lookup_spec(p.norad_id).expect("power entry for unknown satellite");
            assert!(
                spec.downlinks.iter().any(|d| (d.freq_mhz - p.freq_mhz).abs() < 0.0005),
                "{} has no downlink at {} MHz",
                spec.display_name,
                p.freq_mhz
            );
            assert!((10.0..70.0).contains(&p.eirp_dbm));
        }
        assert!(downlink_power(25544, 145.800).is_some());
        assert!(downlink_power(43823, 1692.140).is_none());
    }

    #[test]
    fn doppler_approaching_shifts_frequency_up() {
        let (rx, shift_khz) = doppler_shift(137.900, -6.5);
        assert!(rx > 137.900);
        assert!(shift_khz > 2.9 && shift_khz < 3.1);
    }

    #[test]
    fn all_sdr_catalog_entries_have_downlinks_in_rtlsdr_range() {
        for spec in SDR_CATALOG {
            assert!(!spec.downlinks.is_empty());
            for dl in spec.downlinks {
                assert!(
                    (24.0..=1766.0).contains(&dl.freq_mhz),
                    "{} frequency {} MHz outside RTL-SDR range",
                    spec.display_name,
                    dl.freq_mhz
                );
            }
        }
    }
}

/// Published downlink power for one channel, with where the number came from.
#[derive(Debug, Clone, Copy)]
pub struct DownlinkPower {
    pub norad_id: u64,
    pub freq_mhz: f64,
    /// Radiated power in dBm. Where only transmitter output is published, a 0 dBi
    /// spacecraft antenna is assumed, so EIRP ≈ transmitter power.
    pub eirp_dbm: f64,
    pub source: &'static str,
}

/// Sourced transmitter powers (researched December 2026). Channels not listed have
/// no published figure, and the app says so rather than guessing.
pub const DOWNLINK_POWER: &[DownlinkPower] = &[
    // Meteor-M2 4 LRPT: generic LRPT EIRP range 3.2–8.0 dBW, midpoint used (±2.4 dB)
    DownlinkPower { norad_id: 59051, freq_mhz: 137.900, eirp_dbm: 35.6, source: "LRPT EIRP 3.2–8.0 dBW (generic LRPT range, Wikipedia), midpoint" },
    DownlinkPower { norad_id: 59051, freq_mhz: 137.100, eirp_dbm: 35.6, source: "LRPT EIRP 3.2–8.0 dBW (generic LRPT range, Wikipedia), midpoint" },
    // ISS Kenwood D710: reports say 5 W (ARRL) or 25 W (AMSAT-UK); the lower is used
    DownlinkPower { norad_id: 25544, freq_mhz: 145.800, eirp_dbm: 37.0, source: "ISS D710 about 5 W (ARRL); AMSAT-UK reports 25 W, so it may be up to 7 dB stronger" },
];

pub fn downlink_power(norad_id: u64, freq_mhz: f64) -> Option<&'static DownlinkPower> {
    DOWNLINK_POWER
        .iter()
        .find(|p| p.norad_id == norad_id && (p.freq_mhz - freq_mhz).abs() < 0.0005)
}
