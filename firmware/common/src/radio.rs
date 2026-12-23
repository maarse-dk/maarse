//! The LoRa loop (shared by all boards): receives all the time and sends planned packets with
//! listen-before-talk (CAD) and a duty cycle budget. The settings can be
//! changed while it runs (`RADIO_CFG`).

use crate::fastradio::{self, FAST_JOB, FAST_UP, RawRadio, Up};
use crate::health;
use core::cell::Cell;
use core::pin::pin;
use maarse_core::spectrum::{Plan, SX1262_868 as SPECTRUM_LIMITS};
use crate::bus::{Pkt, RADIO_ASLEEP, RADIO_CANCEL, RADIO_CFG, RADIO_RX, RADIO_SLEEP, RADIO_TX, REC_REQ, REC_ROWS, REC_START_DELAY_MS, RSTATS, RecReq, RecRow, SWEEP, SweepReq, TxReq};
use core::sync::atomic::Ordering::Relaxed;
use embassy_futures::select::{Either, Either6, select, select6};
use embassy_time::{Duration, Instant, Timer};
use lora_phy::mod_params::{
    Bandwidth, CodingRate, ModulationParams, PacketParams, SpreadingFactor,
};
use lora_phy::mod_traits::RadioKind;
use lora_phy::{DelayNs, LoRa, RxMode};
use maarse_core::companion::RadioConfig;
use maarse_core::duty::{DutyCycle, eu_band_permille};
use maarse_core::fastota::BAND_PERMILLE;

/// Packets the radio loop can hold while they wait to be sent.
const QUEUE: usize = 16;

/// A packet waiting to be sent.
struct Planned {
    due: Instant,
    req: TxReq,
    /// Priority, fixed when queued (`maarse_core::qos`).
    prio: u8,
    /// Times the channel was busy or could not be checked, and times sending failed.
    busy: u8,
    failed: u8,
    /// Already given a random moment after a reception that held it back.
    spread: bool,
}

/// A packet that waited for a reception goes within this many milliseconds after it (random).
const HOLD_SPREAD_MS: u64 = 400;

/// A channel check that fails counts as busy this many times; after that the packet is sent, so that a
/// radio whose check never works is not silenced.
const CHECK_RETRIES: u8 = 3;
/// A transmission that fails is tried this many more times.
const TX_RETRIES: u8 = 2;

/// Packets on the bulletin channel jump the queue, but only this many per
/// minute: the channel key is public, so anyone can post junk there, and a
/// flood of it must not push everything else aside. Real alerts are a few
/// packets; the rest goes at normal channel priority.
const BOOSTS_PER_MIN: u8 = 8;

/// How many bulletin packets have jumped the queue in the current minute.
struct BoostQuota {
    window: Instant,
    used: u8,
}

impl BoostQuota {
    /// Uses one of the minute's [`BOOSTS_PER_MIN`]; `false` when they are used up.
    fn take(&mut self) -> bool {
        let now = Instant::now();
        if now >= self.window + Duration::from_secs(60) {
            self.window = now;
            self.used = 0;
        }
        self.used < BOOSTS_PER_MIN && {
            self.used += 1;
            true
        }
    }
}

/// Small xorshift for backoff (does not need to be cryptographic).
struct Jitter(u64);
impl Jitter {
    /// A pseudo-random number below `max` (0 if `max` is 0).
    fn next(&mut self, max: u64) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0 % max.max(1)
    }
}

/// The driver's bandwidth for `hz`; an unknown value gives 125 kHz.
fn bandwidth(hz: u32) -> Bandwidth {
    match hz {
        7800 => Bandwidth::_7KHz,
        10400 => Bandwidth::_10KHz,
        15600 => Bandwidth::_15KHz,
        20800 => Bandwidth::_20KHz,
        31250 => Bandwidth::_31KHz,
        41700 => Bandwidth::_41KHz,
        62500 => Bandwidth::_62KHz,
        250_000 => Bandwidth::_250KHz,
        500_000 => Bandwidth::_500KHz,
        _ => Bandwidth::_125KHz,
    }
}

/// The driver's spreading factor for `sf`; an unknown value gives SF9.
fn spreading(sf: u8) -> SpreadingFactor {
    match sf {
        5 => SpreadingFactor::_5,
        6 => SpreadingFactor::_6,
        7 => SpreadingFactor::_7,
        8 => SpreadingFactor::_8,
        10 => SpreadingFactor::_10,
        11 => SpreadingFactor::_11,
        12 => SpreadingFactor::_12,
        _ => SpreadingFactor::_9,
    }
}

/// The driver's coding rate for 4/`cr`; an unknown value gives 4/5.
fn coding(cr: u8) -> CodingRate {
    match cr {
        6 => CodingRate::_4_6,
        7 => CodingRate::_4_7,
        8 => CodingRate::_4_8,
        _ => CodingRate::_4_5,
    }
}

/// The radio settings and the driver parameters made from them.
struct Params {
    cfg: RadioConfig,
    mdltn: ModulationParams,
    tx: PacketParams,
    rx: PacketParams,
}

/// Makes the driver parameters for `cfg`; `None` if the driver refuses one.
fn params<RK: RadioKind, D: DelayNs>(lora: &mut LoRa<RK, D>, cfg: RadioConfig) -> Option<Params> {
    let mdltn = lora
        .create_modulation_params(
            spreading(cfg.sf),
            bandwidth(cfg.bw_hz),
            coding(cfg.cr),
            cfg.freq_hz,
        )
        .ok()?;
    let tx = lora
        .create_tx_packet_params(cfg.preamble, false, true, false, &mdltn)
        .ok()?;
    let rx = lora
        .create_rx_packet_params(cfg.preamble, false, 255, true, false, &mdltn)
        .ok()?;
    Some(Params { cfg, mdltn, tx, rx })
}

/// The radio's main loop. Called from a board-specific task.
/// `led` is lit during transmission.
pub async fn radio_loop<RK: RadioKind + RawRadio, D: DelayNs>(
    lora: &mut LoRa<RK, D>,
    mut led: impl FnMut(bool),
    seed: u64,
    cfg: RadioConfig,
) {
    let Some(mut p) = params(lora, cfg).or_else(|| params(lora, RadioConfig::EU_DEFAULT)) else {
        return;
    };
    let mut duty = DutyCycle::new(p.cfg.duty_permille as u32, Instant::now().as_millis());
    let mut jitter = Jitter(seed | 1);
    let mut queue: heapless::Vec<Planned, QUEUE> = heapless::Vec::new();
    // Signed bulletins go before other channel traffic (see maarse_core::qos).
    let urgent = maarse_crypto::bulletin::channel();
    let mut boost = BoostQuota { window: Instant::now(), used: 0 };
    let mut buf = [0u8; 255];
    // The duty cycle of the fast update's band when LoRa is on another one.
    let mut fast_duty = DutyCycle::new(BAND_PERMILLE, Instant::now().as_millis());
    // The sweeps of a spectrum recording in progress (the node keeps the cells; see `rec_step`).
    let mut rec: Option<RecRun> = None;

    loop {
        RSTATS.loops.fetch_add(1, Relaxed);
        health::RADIO.expect(health::now_s(), 0);
        if let Some(r) = REC_REQ.try_take() {
            rec = r.map(rec_begin);
        }
        while let Ok(id) = RADIO_CANCEL.try_receive() {
            queue.retain(|q| q.req.id != id);
        }
        while let Ok(req) = RADIO_TX.try_receive() {
            plan(&mut queue, req, &urgent, &mut boost);
        }
        RSTATS.tx_queue.store(queue.len() as u32, Relaxed);
        RSTATS
            .duty_used_permille
            .store(duty.used_permille(Instant::now().as_millis()), Relaxed);

        // Is there anything to send now?
        let now = Instant::now();
        // Of the packets that are due, the most urgent goes first (acks before
        // data, data before channel traffic, floods last), then the oldest.
        if let Some(i) = queue
            .iter()
            .enumerate()
            // Nothing is sent while a recording runs: the radio would hear itself.
            .filter(|(_, q)| q.due <= now && !rec.as_ref().is_some_and(|r| now >= r.began))
            .min_by_key(|(_, q)| (q.prio, q.due))
            .map(|(i, _)| i)
        {
            let q = queue.swap_remove(i);
            stage(1);
            let _ = lora.enter_standby().await;
            stage(2);
            // Listen-before-talk: if the channel is busy, try a little later.
            let busy = match lora.prepare_for_cad(&p.mdltn).await {
                Ok(()) => {
                    stage(3);
                    lora.cad(&p.mdltn).await.unwrap_or(q.busy < CHECK_RETRIES)
                }
                Err(_) => q.busy < CHECK_RETRIES,
            };
            let now_ms = Instant::now().as_millis();
            let air = p.cfg.airtime().airtime_us(q.req.packet.len());
            if busy {
                RSTATS.cad_busy.fetch_add(1, Relaxed);
                // The longer the channel stays busy, the further apart the tries (up to 4 s).
                let back = 100 + jitter.next(500 << q.busy.min(3));
                let _ = queue.push(Planned {
                    due: Instant::now() + Duration::from_millis(back),
                    busy: q.busy.saturating_add(1),
                    ..q
                });
            } else if !duty.try_consume(now_ms, air) {
                RSTATS.duty_deferred.fetch_add(1, Relaxed);
                let wait = duty.wait_ms(now_ms, air).min(600_000);
                let _ = queue.push(Planned {
                    due: Instant::now() + Duration::from_millis(wait),
                    ..q
                });
            } else {
                led(true);
                stage(4);
                // At narrow bandwidths one packet can be on air longer than the watchdog's slack.
                health::RADIO.expect(health::now_s(), air.div_ceil(1_000_000) as u32);
                let ok = lora
                    .prepare_for_tx(
                        &p.mdltn,
                        &mut p.tx,
                        p.cfg.tx_power_dbm as i32,
                        &q.req.packet,
                    )
                    .await
                    .is_ok()
                    && {
                        stage(5);
                        lora.tx().await.is_ok()
                    };
                led(false);
                if ok {
                    RSTATS.tx_ok.fetch_add(1, Relaxed);
                    RSTATS
                        .bytes_tx
                        .fetch_add(q.req.packet.len() as u32, Relaxed);
                    RSTATS.airtime_ms.fetch_add(air.div_ceil(1000), Relaxed);
                } else {
                    RSTATS.tx_err.fetch_add(1, Relaxed);
                    if q.failed < TX_RETRIES {
                        let _ = queue.push(Planned {
                            due: Instant::now() + Duration::from_millis(100 + jitter.next(500)),
                            failed: q.failed + 1,
                            ..q
                        });
                    }
                }
            }
            continue;
        }

        // Listen until a packet arrives, new settings or the next planned time.
        let mut next = next_wake(&queue, rec.as_ref(), now);
        stage(6);
        if lora
            .prepare_for_rx(RxMode::Continuous, &p.mdltn, &p.rx)
            .await
            .is_err()
        {
            Timer::after_millis(100).await;
            continue;
        }
        stage(7);
        // Longer than any packet at these settings stays on the air.
        let longest = Duration::from_micros(p.cfg.airtime().airtime_us(255) as u64 + 100_000);
        // Until when a packet being received may still be arriving.
        let hearing = Cell::new(now);
        let event = {
            let mut rx = pin!(lora.rx_noting(&p.rx, &mut buf, || hearing.set(Instant::now() + longest)));
            loop {
                // Leaving receive mode in the middle of a packet loses it: new jobs are queued while
                // listening goes on, and a due packet waits for the one arriving, though never for long
                // (noise can look like a preamble).
                let wake = match rec {
                    None => hearing.get().min(next + longest * 2).max(next),
                    Some(_) => next,
                };
                // Listening ends at `wake` at the latest (it can be minutes away when the duty cycle is used up).
                health::RADIO.expect(health::now_s(), wake.saturating_duration_since(Instant::now()).as_secs() as u32);
                match select6(
                    rx.as_mut(),
                    RADIO_TX.receive(),
                    RADIO_CFG.wait(),
                    Timer::at(wake),
                    RADIO_SLEEP.wait(),
                    select(SWEEP.wait(), FAST_JOB.wait()),
                )
                .await
                {
                    Either6::Second(req) => {
                        // Cancellations first: they were sent before this job.
                        while let Ok(id) = RADIO_CANCEL.try_receive() {
                            queue.retain(|q| q.req.id != id);
                        }
                        plan(&mut queue, req, &urgent, &mut boost);
                        RSTATS.tx_queue.store(queue.len() as u32, Relaxed);
                        next = next_wake(&queue, rec.as_ref(), Instant::now());
                    }
                    // A preamble may have arrived since the timer was set.
                    Either6::Fourth(()) if rec.is_none() && Instant::now() < hearing.get().min(next + longest * 2) => {}
                    event => break event,
                }
            }
        };
        if matches!(event, Either6::First(_)) {
            // What waited for this packet gets a random moment before it goes: the packet may call it off, and
            // others who waited for the same packet would otherwise all start at once. Only once, so that steady
            // traffic cannot hold it back for ever.
            let now = Instant::now();
            for q in queue.iter_mut().filter(|q| q.due <= now && !q.spread) {
                q.due = now + Duration::from_millis(20 + jitter.next(HOLD_SPREAD_MS));
                q.spread = true;
            }
        }
        match event {
            Either6::First(Ok((len, status))) => {
                let len = len as usize;
                RSTATS.received(len, status.rssi as i32, status.snr as i32);
                match Pkt::from_slice(&buf[..len]) {
                    Ok(pkt) => {
                        let snr = status.snr.clamp(-30, 30) as i8;
                        if RADIO_RX.try_send((pkt, snr)).is_err() {
                            RSTATS.dropped.fetch_add(1, Relaxed);
                        }
                    }
                    Err(_) => {
                        RSTATS.dropped.fetch_add(1, Relaxed);
                    }
                }
            }
            Either6::First(Err(_)) => {
                RSTATS.rx_err.fetch_add(1, Relaxed);
            }
            // Queued while listening, above.
            Either6::Second(_) => {}
            Either6::Third(cfg) => {
                let _ = lora.enter_standby().await;
                if let Some(np) = params(lora, cfg) {
                    // Keep the airtime already used unless the limit itself
                    // changed: a fresh budget on every settings change would
                    // defeat the limiter.
                    if np.cfg.duty_permille != p.cfg.duty_permille {
                        duty = DutyCycle::new(np.cfg.duty_permille as u32, Instant::now().as_millis());
                    }
                    p = np;
                }
            }
            Either6::Fourth(()) => {
                if let Some(r) = rec.as_mut()
                    && rec_step(lora, &p, r).await
                {
                    rec = None;
                }
            }
            Either6::Fifth(true) => {
                // A sensor node sleeps: nothing is sent or heard until woken.
                queue.clear();
                let _ = lora.sleep(true).await;
                RADIO_ASLEEP.signal(());
                // Asleep until woken, which may be hours.
                health::RADIO.rest();
                loop {
                    match select(RADIO_SLEEP.wait(), RADIO_TX.receive()).await {
                        Either::First(false) => break,
                        // Anything asked to be sent while asleep is dropped.
                        _ => {}
                    }
                }
            }
            Either6::Fifth(false) => {}
            Either6::Sixth(Either::First(req)) => sweep(lora, &p, req).await,
            Either6::Sixth(Either::Second(job)) => {
                let _ = lora.enter_standby().await;
                // LoRa and the update share one budget when they share the band.
                let same_band = eu_band_permille(p.cfg.freq_hz, p.cfg.bw_hz) == BAND_PERMILLE;
                let budget = if same_band { &mut duty } else { &mut fast_duty };
                let (end, buf) = fastradio::run(lora.radio_kind_mut(), budget, job).await;
                // Reset the chip and let lora-phy set it up again; the
                // next listening round applies the LoRa settings.
                while lora.init().await.is_err() {
                    health::RADIO.expect(health::now_s(), 0);
                    Timer::after_millis(100).await;
                }
                if let Some(np) = params(lora, p.cfg) {
                    p = np;
                }
                FAST_UP.send(Up::Ended { end, buf }).await;
            }
        }
    }
}

/// When listening has to end for the next thing to do: the earliest queued packet, else 30 s from now.
fn next_wake(queue: &[Planned], rec: Option<&RecRun>, now: Instant) -> Instant {
    let due = queue.iter().map(|q| q.due).min().unwrap_or(now + Duration::from_secs(30));
    match rec {
        // While a recording sweeps only its sweeps matter: whatever waits to be sent waits.
        Some(r) if now >= r.began => r.next.min(r.end),
        Some(r) => due.min(r.began),
        None => due,
    }
}

/// How long the radio listens on each step before it reads the strength (µs).
/// Measured on the tag (RAK4630, SX1262): while the receiver stays on and only the frequency moves, 1 ms
/// after each step gives every value (300 µs loses the first); a sweep of 64 steps takes about 100 ms. Setting
/// the receiver up again on every step took 835 ms per sweep and needed 2 ms.
const SWEEP_SETTLE_US: u32 = 1000;
/// A run of sweeps ends by itself after this long, so messages are not missed by accident.
const SWEEP_MAX: Duration = Duration::from_secs(120);

/// Measures one sweep as `plan` says into `row` (one byte per step, `-dBm x 2`; the strongest reading of a step
/// counts). `interrupted` is asked before every step; `false` = it was, and the row is not complete. A sweep that
/// is not plain ([`Plan::plain`]) leaves the radio with another bandwidth and calibration: call [`restore`] after.
async fn measure<RK: RadioKind, D: DelayNs>(lora: &mut LoRa<RK, D>, p: &Params, plan: Plan, row: &mut [u8], interrupted: fn() -> bool) -> bool {
    let mut bandwidth_khz = 0;
    for s in plan.samples() {
        let first_of_bin = row.get(s.bin as usize) == Some(&255);
        if first_of_bin {
            health::RADIO.expect(health::now_s(), 0);
            if interrupted() {
                return false;
            }
        }
        if !plan.plain {
            let want = plan.bandwidth_khz(s.khz);
            if want != bandwidth_khz {
                bandwidth_khz = want;
                // The frequency here only passes the driver's check; each reading tunes by itself.
                let check_hz = if want == 125 { 150_000_000 } else { 868_000_000 };
                if let Ok(m) = lora.create_modulation_params(spreading(p.cfg.sf), bandwidth(want * 1000), coding(p.cfg.cr), check_hz) {
                    let _ = lora.prepare_for_rx(RxMode::Continuous, &m, &p.rx).await;
                }
            }
            if let Some((f1, f2)) = s.cal {
                let _ = lora.sweep_calibrate(f1, f2).await;
            }
        }
        // Setting the receiver up needs a longer wait; moving the frequency a short one.
        let settle = if s.arm { 2000 } else { SWEEP_SETTLE_US };
        let v = lora.sweep_step_fast(s.khz.saturating_mul(1000), settle, s.arm).await.unwrap_or(255);
        if let Some(cell) = row.get_mut(s.bin as usize) {
            // A smaller byte is a stronger signal; 248 and up are failures, kept only if nothing was read.
            *cell = (*cell).min(v);
        }
    }
    true
}

/// After a sweep that was not plain: the chip is reset and set up again as at start-up, so its bandwidth, image
/// calibration and everything else are what they were. The next listening applies the LoRa settings and calibrates
/// for them.
async fn restore<RK: RadioKind, D: DelayNs>(lora: &mut LoRa<RK, D>) {
    let _ = lora.enter_standby().await;
    while lora.init().await.is_err() {
        health::RADIO.expect(health::now_s(), 0);
        Timer::after_millis(100).await;
    }
}

/// A spectrum sweep: measures the strength on `count` frequencies, `sweeps` times, and sends each row as a
/// `Sweep` event. A new request while it runs replaces it (`sweeps` 0 stops it). The radio hears no packets
/// meanwhile and never transmits on the frequencies it sweeps.
async fn sweep<RK: RadioKind, D: DelayNs>(lora: &mut LoRa<RK, D>, p: &Params, first: SweepReq) {
    let mut req = first;
    let began = Instant::now();
    let mut seq: u16 = 0;
    'run: while req.sweeps > 0 && Instant::now() < began + SWEEP_MAX {
        // Frequencies the radio cannot tune to are not swept at all.
        let Some(plan) = Plan::new(SPECTRUM_LIMITS, req.start_khz, req.step_khz, req.count.min(128)) else {
            break;
        };
        if plan.plain && lora.prepare_for_rx(RxMode::Continuous, &p.mdltn, &p.rx).await.is_err() {
            break;
        }
        let mut left = req.sweeps;
        let mut next = None;
        while left > 0 && Instant::now() < began + SWEEP_MAX {
            let mut row: maarse_core::companion::Text = maarse_core::companion::Text::new();
            let _ = row.resize(plan.count as usize, 255);
            if measure(lora, p, plan, &mut row, || SWEEP.signaled()).await {
                crate::node::emit(&maarse_core::companion::Event::Sweep { seq, start_khz: req.start_khz, step_khz: req.step_khz, rssi: row });
                seq = seq.wrapping_add(1);
                if left != 255 {
                    left -= 1;
                }
            }
            // A new request replaces this one.
            next = SWEEP.try_take();
            if next.is_some() {
                break;
            }
            // Let the link carry the row before the next one, so rows are not dropped on the way
            // (Bluetooth may move as little as 20 bytes per notification); at most 150 ms.
            let wait_until = Instant::now() + Duration::from_millis(150);
            let usb_recent = {
                let t = crate::bus::USB_LAST_RX.load(Relaxed);
                t != 0 && (Instant::now().as_secs() as u32).saturating_sub(t) < 30
            };
            while ((crate::bus::BLE_CONNECTED.load(Relaxed) && crate::bus::BLE_OUT.len() > 3) || (usb_recent && crate::bus::USB_OUT.len() > 3))
                && Instant::now() < wait_until
            {
                Timer::after_millis(2).await;
            }
            Timer::after_millis(1).await;
        }
        if !plan.plain {
            restore(lora).await;
        }
        match next {
            Some(n) => req = n,
            None => break 'run,
        }
    }
    let _ = lora.enter_standby().await;
}

/// The sweeps of a recording on this radio (`Command::SweepRecStart`): one every `interval`, between listening.
struct RecRun {
    began: Instant,
    next: Instant,
    end: Instant,
    interval: Duration,
    start_khz: u32,
    step_khz: u16,
}

/// The plan of a recording: it starts after [`REC_START_DELAY_MS`], one sweep every `interval_ms`, held within 100 to 25_500 ms.
fn rec_begin(r: RecReq) -> RecRun {
    let now = Instant::now();
    RecRun {
        began: now + Duration::from_millis(REC_START_DELAY_MS),
        next: now + Duration::from_millis(REC_START_DELAY_MS),
        end: now + Duration::from_millis(REC_START_DELAY_MS) + Duration::from_secs(r.duration_s as u64),
        interval: Duration::from_millis(r.interval_ms.clamp(100, 25_500) as u64),
        start_khz: r.start_khz,
        step_khz: r.step_khz,
    }
}

/// Takes the next sweep if it is time and hands the row to the node. `true` = the recording is over.
async fn rec_step<RK: RadioKind, D: DelayNs>(lora: &mut LoRa<RK, D>, p: &Params, r: &mut RecRun) -> bool {
    let now = Instant::now();
    if now >= r.end {
        return true;
    }
    if now >= r.next {
        let mut row = [255u8; maarse_core::sweeprec::BINS];
        if let Some(plan) = Plan::new(SPECTRUM_LIMITS, r.start_khz, r.step_khz, maarse_core::sweeprec::BINS as u8)
            && (!plan.plain || lora.prepare_for_rx(RxMode::Continuous, &p.mdltn, &p.rx).await.is_ok())
        {
            if measure(lora, p, plan, &mut row, || REC_REQ.signaled()).await {
                REC_ROWS.signal(RecRow { t_ms: (now - r.began).as_millis() as u32, row });
            }
            if !plan.plain {
                restore(lora).await;
            }
        }
        // Keep the rhythm, but never try to catch up with a burst of sweeps.
        r.next = (r.next + r.interval).max(Instant::now());
    }
    false
}

/// Debugging: 1 standby, 2 CAD preparation, 3 CAD, 4 TX preparation,
/// 5 TX, 6 RX preparation, 7 listening.
fn stage(n: u32) {
    RSTATS.stage.store(n, Relaxed);
}

/// Puts a packet in the send queue with its priority and due time. A packet already waiting is not queued twice, and
/// with a full queue the least urgent one is dropped.
fn plan(queue: &mut heapless::Vec<Planned, QUEUE>, req: TxReq, urgent: &maarse_core::Address, boost: &mut BoostQuota) {
    let plain = maarse_core::qos::priority(&req.packet);
    let mut prio = maarse_core::qos::priority_with(&req.packet, urgent);
    if prio != plain && !boost.take() {
        prio = plain;
    }
    // The same packet already waiting (a retransmission while the first copy
    // is still queued, e.g. behind the duty cycle): one copy is enough. Each
    // extra copy delayed the queue further and made the previous hop
    // retransmit again (maarse-sim: thousands of copies of one message on a
    // repeater that was out of duty cycle).
    if req.id != 0 && queue.iter().any(|q| q.req.id == req.id && q.req.packet == req.packet) {
        RSTATS.dropped.fetch_add(1, Relaxed);
        return;
    }
    let due = Instant::now() + Duration::from_millis(req.delay_ms as u64);
    if queue.is_full() {
        // Full queue: drop the least urgent packet, the latest of those. If the
        // new packet is less urgent than everything queued, drop it instead.
        RSTATS.dropped.fetch_add(1, Relaxed);
        let key = |prio: u8, due: Instant| (prio, due);
        let worst = queue
            .iter()
            .enumerate()
            .max_by_key(|(_, q)| key(q.prio, q.due))
            .map(|(i, q)| (i, key(q.prio, q.due)));
        match worst {
            Some((i, k)) if k >= key(prio, due) => {
                queue.swap_remove(i);
            }
            _ => return,
        }
    }
    let _ = queue.push(Planned { due, req, prio, busy: 0, failed: 0, spread: false });
}
