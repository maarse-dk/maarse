//! Planning a spectrum scan: what a radio can tune to, how one sweep over a range is measured and how long it takes.
//!
//! A sweep has `count` steps of `step_khz` from `start_khz`. Inside the board's designed band with a step of at most
//! [`SAMPLE_KHZ`]/2 a step is one reading and the receiver keeps its normal settings (a *plain* sweep). Any other
//! sweep reads every step at several frequencies (at most [`SAMPLE_KHZ`] apart, the strongest counts), calibrates the
//! receiver's image rejection for each part of the range and needs the radio to be set up again afterwards. Receiving
//! only: nothing here ever transmits.
//!
//! The web client (`maarse-client/index.html`) and the Android app (`SpectrumRange.kt`) port [`Plan::estimate_ms`];
//! their tests use the same numbers as the tests below.

/// What a radio can tune to and the band its matching and antenna are made for, all in kHz.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Limits {
    pub min_khz: u32,
    pub max_khz: u32,
    pub design_lo_khz: u32,
    pub design_hi_khz: u32,
}

/// Semtech SX1262 (datasheet: 150 to 960 MHz) on the 868/915 MHz boards Må:rse supports.
pub const SX1262_868: Limits = Limits { min_khz: 150_000, max_khz: 960_000, design_lo_khz: 863_000, design_hi_khz: 928_000 };

/// Largest distance between two readings inside a step that is read at several frequencies. Half of it is the
/// largest step of a plain sweep.
pub const SAMPLE_KHZ: u32 = 500;
/// Largest step of a plain sweep.
pub const PLAIN_STEP_KHZ: u32 = SAMPLE_KHZ / 2;
/// The receiver is set up again after moving this far, so the synthesiser is calibrated for where it is.
pub const REARM_KHZ: u32 = 4_000;
/// Estimated time in ms of a reading that sets the receiver up, used by `Plan::estimate_ms`.
pub const ARM_MS: u32 = 13; // measured: 64 such steps took 835 ms
/// Estimated time in microseconds of a reading that only moves the frequency, used by `Plan::estimate_ms`.
pub const MOVE_US: u32 = 1_500; // measured: 64 took about 100 ms
/// Time for one image calibration.
pub const CAL_MS: u32 = 4;

/// The two bytes of the SX126x image calibration command (the band from 4 x `.0` to 4 x `.1` MHz) for a frequency:
/// the datasheet's bands, and blocks of 20 MHz between them.
pub fn image_cal(khz: u32) -> (u8, u8) {
    match khz {
        430_000..=440_000 => (0x6B, 0x6F),
        470_000..=510_000 => (0x75, 0x81),
        779_000..=787_000 => (0xC1, 0xC5),
        863_000..=870_000 => (0xD7, 0xDB),
        902_000..=928_000 => (0xE1, 0xE9),
        _ => {
            let block = (khz / 20_000).min(47) * 20;
            ((block / 4) as u8, ((block + 20) / 4) as u8)
        }
    }
}

/// One reading of a sweep.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Sample {
    /// Which step of the sweep this reading belongs to.
    pub bin: u8,
    pub khz: u32,
    /// Set the receiver up again before reading (else only the frequency moves).
    pub arm: bool,
    /// Calibrate the image rejection first (only ever together with `arm`).
    pub cal: Option<(u8, u8)>,
}

/// How one sweep is measured.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Plan {
    pub start_khz: u32,
    pub step_khz: u16,
    pub count: u8,
    /// Readings for each step.
    pub per_bin: u16,
    /// The receiver keeps its normal settings and needs nothing restored.
    pub plain: bool,
    limits: Limits,
}

impl Plan {
    /// `None` if the steps do not lie inside what the radio can tune to.
    pub fn new(limits: Limits, start_khz: u32, step_khz: u16, count: u8) -> Option<Plan> {
        if step_khz == 0 || count == 0 || start_khz < limits.min_khz {
            return None;
        }
        let last = start_khz.checked_add(step_khz as u32 * (count as u32 - 1))?;
        if last > limits.max_khz {
            return None;
        }
        let plain = step_khz as u32 <= PLAIN_STEP_KHZ && start_khz >= limits.design_lo_khz && last <= limits.design_hi_khz;
        let per_bin = if plain { 1 } else { (step_khz as u32).div_ceil(SAMPLE_KHZ).max(1) as u16 };
        Some(Plan { start_khz, step_khz, count, per_bin, plain, limits })
    }

    /// The receiver bandwidth for a reading of a sweep that is not plain: wide enough to leave no big gaps between
    /// readings; the chip does only 125 kHz below 400 MHz.
    pub fn bandwidth_khz(self, khz: u32) -> u32 {
        let spacing = self.step_khz as u32 / self.per_bin as u32;
        match spacing {
            _ if khz < 400_000 => 125,
            0..=150 => 125,
            151..=300 => 250,
            _ => 500,
        }
    }

    /// The readings in order.
    pub fn samples(self) -> impl Iterator<Item = Sample> {
        let total = self.count as u32 * self.per_bin as u32;
        let mut armed_khz = 0u32;
        let mut calibrated = None;
        (0..total).map(move |i| {
            let bin = i / self.per_bin as u32;
            let part = i % self.per_bin as u32;
            let step = self.step_khz as u32;
            let khz = (self.start_khz + bin * step + part * step / self.per_bin as u32).min(self.limits.max_khz);
            let (cal, arm) = if self.plain {
                (None, i == 0)
            } else {
                let want = image_cal(khz);
                let cal = (calibrated != Some(want)).then_some(want);
                calibrated = Some(want);
                (cal, i == 0 || cal.is_some() || khz - armed_khz >= REARM_KHZ)
            };
            if arm {
                armed_khz = khz;
            }
            Sample { bin: bin as u8, khz, arm, cal }
        })
    }

    /// About how long one sweep takes.
    pub fn estimate_ms(self) -> u32 {
        let (mut arms, mut moves, mut cals) = (0u32, 0u32, 0u32);
        for s in self.samples() {
            if s.arm {
                arms += 1;
            } else {
                moves += 1;
            }
            cals += s.cal.is_some() as u32;
        }
        arms * ARM_MS + moves * MOVE_US / 1000 + cals * CAL_MS
    }
}

#[cfg(test)]
mod tests {
    extern crate std;
    use super::*;
    use std::vec::Vec;

    const L: Limits = SX1262_868;

    fn plan(start: u32, step: u16) -> Plan {
        Plan::new(L, start, step, 64).unwrap()
    }

    /// The step the apps choose for a range.
    fn step(lo: u32, hi: u32) -> u16 {
        (hi - lo).div_ceil(64) as u16
    }

    #[test]
    fn the_default_sweep_is_plain_and_reads_the_same_frequencies_as_before() {
        let p = plan(863_000, 110);
        assert!(p.plain);
        assert_eq!(p.per_bin, 1);
        let s: Vec<Sample> = p.samples().collect();
        assert_eq!(s.len(), 64);
        for (i, v) in s.iter().enumerate() {
            assert_eq!((v.khz, v.arm, v.cal), (863_000 + 110 * i as u32, i == 0, None));
        }
    }

    #[test]
    fn a_range_outside_the_design_band_is_calibrated_and_covered() {
        let p = plan(430_000, step(430_000, 440_000));
        assert!(!p.plain);
        let s: Vec<Sample> = p.samples().collect();
        assert_eq!(s[0].cal, Some((0x6B, 0x6F)));
        assert!(s[0].arm);
        assert!(s.iter().all(|v| v.cal.is_none() || v.arm));
        assert_eq!(p.bandwidth_khz(435_000), 250);
        assert_eq!(plan(150_000, 12_657).bandwidth_khz(399_000), 125);
        assert_eq!(plan(150_000, 12_657).bandwidth_khz(400_000), 500);
    }

    #[test]
    fn the_whole_range_stays_inside_the_limits_with_no_gap_over_the_sample_width() {
        let p = plan(150_000, step(150_000, 960_000));
        assert_eq!((p.step_khz, p.per_bin), (12_657, 26));
        let s: Vec<Sample> = p.samples().collect();
        assert!(s.iter().all(|v| (150_000..=960_000).contains(&v.khz)));
        assert!(s.windows(2).all(|w| w[1].khz >= w[0].khz && w[1].khz - w[0].khz <= SAMPLE_KHZ + 1));
        assert_eq!(s.last().unwrap().bin, 63);
        // Never far from where the receiver was last set up.
        let mut armed = 0;
        for v in &s {
            if v.arm {
                armed = v.khz;
            }
            assert!(v.khz - armed < REARM_KHZ);
        }
    }

    #[test]
    fn frequencies_outside_the_radio_are_refused() {
        assert!(Plan::new(L, 149_999, 100, 64).is_none());
        assert!(Plan::new(L, 960_000, 1, 2).is_none());
        assert!(Plan::new(L, 950_000, 500, 64).is_none());
        assert!(Plan::new(L, 863_000, 0, 64).is_none());
        assert!(Plan::new(L, 863_000, 110, 0).is_none());
    }

    #[test]
    fn image_calibration_bands_cover_the_datasheet_and_everything_between() {
        for khz in (150_000..=960_000).step_by(250) {
            let (a, b) = image_cal(khz);
            assert!(a as u32 * 4_000 <= khz && khz <= b as u32 * 4_000 + 3_999, "{khz}: {a} {b}");
        }
        assert_eq!(image_cal(868_000), (0xD7, 0xDB));
        assert_eq!(image_cal(915_000), (0xE1, 0xE9));
    }

    /// The same numbers are checked in tools/spectrum_range_browser_test.mjs and SpectrumRangeTest.kt.
    #[test]
    fn sweep_times() {
        let t = |lo, hi| plan(lo, step(lo, hi)).estimate_ms();
        std::println!(
            "default {} eu-wide {} 433 {} 400-470 {} all {}",
            plan(863_000, 110).estimate_ms(),
            t(863_000, 928_000),
            t(430_000, 440_000),
            t(400_000, 470_000),
            t(150_000, 960_000)
        );
        assert_eq!(plan(863_000, 110).estimate_ms(), 107);
    }
}
