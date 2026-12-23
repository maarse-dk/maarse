//! The colour screen of the Heltec Mesh Node T114: an ST7789 panel, 135 x 240 pixels, used in landscape
//! (240 x 135).
//!
//! No frame buffer: a page is drawn five times into a band of 27 rows (13 KB), and every band is sent to the
//! panel by DMA. The pages read the same numbers as the OLED pages of the ESP32 boards (`bus.rs`), and are
//! drawn again only when one of them has changed, so the node spends almost nothing on the screen.
//!
//! The button (P1.10) steps through the pages (hold it for a second to step back). The backlight goes off
//! after a minute without a press; a new message wakes it and shows the message page.

use core::convert::Infallible;
use core::fmt::Write as _;
use core::sync::atomic::Ordering::Relaxed;

use embassy_nrf::gpio::{Input, Output};
use embassy_nrf::spim::Spim;
use embassy_time::{Duration, Instant, Timer};
use embedded_graphics::image::{Image, ImageRaw};
use embedded_graphics::mono_font::iso_8859_1::{FONT_6X10, FONT_9X15_BOLD, FONT_10X20};
use embedded_graphics::mono_font::{MonoFont, MonoTextStyle};
use embedded_graphics::pixelcolor::{BinaryColor, Rgb565};
use embedded_graphics::prelude::*;
use embedded_graphics::primitives::{PrimitiveStyle, Rectangle};
use embedded_graphics::text::{Alignment, Baseline, Text, TextStyleBuilder};
use maarse_fw_common::bus::{
    BLE_ACTIVE, BLE_CONNECTED, KNOWN_NODES, MODEM_HOST_SHORT, MSG_COUNT, MY_SHORT, NEIGHBORS_SHOW, NODE_NAME, Preview, RADIO_BW,
    RADIO_FREQ, RADIO_MISC, RECENT_MSGS, ROLE_SHOW, RSTATS,
};
use static_cell::StaticCell;

use crate::art;

const W: i32 = 240;
const H: i32 = 135;
/// Where the 135 x 240 glass starts inside the controller's 240 x 320 memory, in landscape.
const COL0: u16 = 40;
const ROW0: u16 = 53;
/// Rows per band.
const BAND_H: i32 = 27;
const BANDS: i32 = H / BAND_H;

/// The backlight goes off this long after the last press or new message.
const BACKLIGHT_OFF_AFTER: Duration = Duration::from_secs(60);
const NEW_MESSAGE_FOR: Duration = Duration::from_secs(15);
const BOOT_SCREEN: Duration = Duration::from_millis(2500);

// Palette (RGB565 components: 5, 6, 5 bits).
const BG: Rgb565 = Rgb565::new(0, 0, 0);
const BAR: Rgb565 = Rgb565::new(1, 8, 6);
const TEXT: Rgb565 = Rgb565::new(31, 63, 31);
const DIM: Rgb565 = Rgb565::new(15, 31, 15);
const ACCENT: Rgb565 = Rgb565::new(0, 50, 31);
const GOOD: Rgb565 = Rgb565::new(3, 58, 4);
const WARN: Rgb565 = Rgb565::new(31, 46, 0);
const BAD: Rgb565 = Rgb565::new(31, 12, 2);

const PAGE_HOME: u8 = 0;
const PAGE_SIGNAL: u8 = 1;
const PAGE_MESSAGES: u8 = 2;
const PAGE_RADIO: u8 = 3;
const PAGE_SYSTEM: u8 = 4;
const PAGES: u8 = 5;
const PAGE_BOOT: u8 = 255;

const VERSION: &str = match option_env!("MAARSE_FW_VERSION") {
    Some(v) => v,
    None => include_str!("../../../version.txt").trim_ascii(),
};

// ---------------------------------------------------------------------------------------------------------------
// The panel

/// The ST7789 panel on its SPI bus, with chip select and data/command pins.
struct Panel {
    spi: Spim<'static>,
    cs: Output<'static>,
    dc: Output<'static>,
}

impl Panel {
    /// A command with up to four data bytes.
    async fn cmd(&mut self, c: u8, data: &[u8]) {
        // EasyDMA reads RAM only, so everything goes through the stack.
        let cmd = [c];
        let mut args = [0u8; 4];
        args[..data.len()].copy_from_slice(data);
        self.cs.set_low();
        self.dc.set_low();
        let _ = self.spi.write(&cmd).await;
        if !data.is_empty() {
            self.dc.set_high();
            let _ = self.spi.write(&args[..data.len()]).await;
        }
        self.cs.set_high();
    }

    /// Resets the panel and sets pixel format and orientation; the display stays off until [`Panel::on`].
    async fn init(&mut self, rst: &mut Output<'static>) {
        rst.set_high();
        Timer::after_millis(10).await;
        rst.set_low();
        Timer::after_millis(20).await;
        rst.set_high();
        Timer::after_millis(120).await;
        self.cmd(0x01, &[]).await; // software reset
        Timer::after_millis(150).await;
        self.cmd(0x11, &[]).await; // sleep out
        Timer::after_millis(120).await;
        self.cmd(0x3A, &[0x55]).await; // 16 bits per pixel
        self.cmd(0x36, &[0x60]).await; // landscape (MX + MV)
        self.cmd(0x21, &[]).await; // inversion on: this glass needs it
        self.cmd(0x13, &[]).await; // normal mode
        // Display on comes later (`on`), after the first picture is in memory: the memory holds random
        // data until then, which shows as snow.
    }

    /// Turns the display on.
    async fn on(&mut self) {
        self.cmd(0x29, &[]).await;
        Timer::after_millis(20).await;
    }

    /// Sends `rows` full rows starting at row `y`.
    async fn blit(&mut self, y: i32, rows: i32, pixels: &[u8]) {
        let x0 = COL0;
        let x1 = COL0 + W as u16 - 1;
        let y0 = ROW0 + y as u16;
        let y1 = y0 + rows as u16 - 1;
        self.cmd(0x2A, &[(x0 >> 8) as u8, x0 as u8, (x1 >> 8) as u8, x1 as u8]).await;
        self.cmd(0x2B, &[(y0 >> 8) as u8, y0 as u8, (y1 >> 8) as u8, y1 as u8]).await;
        let cmd = [0x2Cu8];
        self.cs.set_low();
        self.dc.set_low();
        let _ = self.spi.write(&cmd).await;
        self.dc.set_high();
        let _ = self.spi.write(&pixels[..(W * rows * 2) as usize]).await;
        self.cs.set_high();
    }
}

/// One band of the picture: the draw target the pages are drawn into.
struct Band<'a> {
    buf: &'a mut [u8],
    y0: i32,
}

impl OriginDimensions for Band<'_> {
    /// The size of the whole screen, not of the band.
    fn size(&self) -> Size {
        Size::new(W as u32, H as u32)
    }
}

impl DrawTarget for Band<'_> {
    type Color = Rgb565;
    type Error = Infallible;

    /// Stores the pixels that fall inside this band; the rest are skipped.
    fn draw_iter<I: IntoIterator<Item = Pixel<Rgb565>>>(&mut self, pixels: I) -> Result<(), Infallible> {
        for Pixel(p, c) in pixels {
            let y = p.y - self.y0;
            if p.x < 0 || p.x >= W || !(0..BAND_H).contains(&y) {
                continue;
            }
            let i = ((y * W + p.x) * 2) as usize;
            let b = c.into_storage().to_be_bytes();
            self.buf[i] = b[0];
            self.buf[i + 1] = b[1];
        }
        Ok(())
    }

    /// Fills the part of `area` that lies in this band.
    fn fill_solid(&mut self, area: &Rectangle, color: Rgb565) -> Result<(), Infallible> {
        let band = Rectangle::new(Point::new(0, self.y0), Size::new(W as u32, BAND_H as u32));
        let a = area.intersection(&band);
        if a.is_zero_sized() {
            return Ok(());
        }
        let b = color.into_storage().to_be_bytes();
        for y in a.top_left.y..a.top_left.y + a.size.height as i32 {
            let row = (((y - self.y0) * W + a.top_left.x) * 2) as usize;
            for k in 0..a.size.width as usize {
                self.buf[row + 2 * k] = b[0];
                self.buf[row + 2 * k + 1] = b[1];
            }
        }
        Ok(())
    }

    /// Fills the whole band with one colour.
    fn clear(&mut self, color: Rgb565) -> Result<(), Infallible> {
        self.fill_solid(&Rectangle::new(Point::zero(), Size::new(W as u32, H as u32)), color)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// What the pages show

/// The values a page shows; the screen is drawn again only when they differ.
#[derive(Clone, PartialEq, Default)]
struct Snap {
    page: u8,
    alert: bool,
    my_id: u32,
    modem: bool,
    name: heapless::String<24>,
    role_now: u8,
    nodes: u32,
    msg_count: u32,
    /// Sender, text, minutes ago.
    recent: heapless::Vec<(u32, Preview, u32), 3>,
    /// ID, RSSI, SNR, minutes ago.
    neighbours: heapless::Vec<(u32, i16, i8, u32), 4>,
    freq_hz: u32,
    bw_hz: u32,
    sf: u8,
    tx_dbm: i8,
    duty_limit: u32,
    duty_used: u32,
    rssi: i32,
    snr: i32,
    rx: u32,
    tx: u32,
    up_min: u32,
    batt_mv: u32,
    usb: bool,
    bt_on: bool,
    bt_conn: bool,
}

/// Reads the values for `page` from the bus; radio counters are zero on other pages than the radio page.
fn snapshot(page: u8, alert: bool) -> Snap {
    let now = Instant::now().as_secs() as u32;
    let misc = RADIO_MISC.load(Relaxed);
    let role = ROLE_SHOW.load(Relaxed);
    let mut s = Snap {
        page,
        alert,
        my_id: MY_SHORT.load(Relaxed),
        modem: MODEM_HOST_SHORT.load(Relaxed) != 0,
        role_now: (role >> 8) as u8,
        nodes: KNOWN_NODES.load(Relaxed),
        msg_count: MSG_COUNT.load(Relaxed),
        freq_hz: RADIO_FREQ.load(Relaxed),
        bw_hz: RADIO_BW.load(Relaxed),
        sf: misc as u8,
        tx_dbm: (misc >> 16) as u8 as i8,
        duty_limit: misc >> 24,
        duty_used: RSTATS.duty_used_permille.load(Relaxed),
        rssi: RSTATS.last_rssi.load(Relaxed),
        snr: RSTATS.last_snr.load(Relaxed),
        rx: RSTATS.rx_ok.load(Relaxed),
        tx: RSTATS.tx_ok.load(Relaxed),
        up_min: now / 60,
        batt_mv: maarse_fw_common::power::BATTERY_MV.load(Relaxed),
        usb: crate::battery::vbus_present(),
        bt_on: BLE_ACTIVE.load(Relaxed),
        bt_conn: BLE_CONNECTED.load(Relaxed),
        ..Snap::default()
    };
    // Numbers that only the radio page shows must not make the other pages draw again at every packet.
    if page != PAGE_RADIO {
        s.rssi = 0;
        s.snr = 0;
        s.rx = 0;
        s.tx = 0;
        s.duty_used = 0;
    }
    NODE_NAME.lock(|n| s.name = n.borrow().clone());
    RECENT_MSGS.lock(|r| {
        for (from, t, at) in r.borrow().iter() {
            let _ = s.recent.push((*from, t.clone(), now.saturating_sub(*at) / 60));
        }
    });
    NEIGHBORS_SHOW.lock(|n| {
        for (id, rssi, snr, secs) in n.borrow().iter() {
            let _ = s.neighbours.push((*id, *rssi, *snr, secs / 60));
        }
    });
    s
}

/// Battery charge in percent from the voltage, 3300 mV empty and 850 mV more full.
fn battery_percent(mv: u32) -> u32 {
    // A LiPo cell: about 3.3 V empty, 4.15 V full.
    mv.saturating_sub(3300).saturating_mul(100).div_ceil(850).min(100)
}

/// The colour of the battery: by charge, or the accent colour on USB power.
fn battery_colour(pct: u32, usb: bool) -> Rgb565 {
    if usb {
        ACCENT
    } else if pct > 40 {
        GOOD
    } else if pct > 15 {
        WARN
    } else {
        BAD
    }
}

/// "2 min", "3 h" ... for a number of minutes (less than one minute: "now").
fn ago(min: u32) -> heapless::String<8> {
    let mut s = heapless::String::new();
    if min == 0 {
        let _ = s.push_str("now");
    } else if min < 60 {
        let _ = write!(s, "{min} min");
    } else {
        let _ = write!(s, "{} h", min / 60);
    }
    s
}

// ---------------------------------------------------------------------------------------------------------------
// Drawing

/// A line of text on the screen.
type Str = heapless::String<48>;

/// Draws `s` with its top at `y`, aligned at `x`.
fn text<D: DrawTarget<Color = Rgb565>>(d: &mut D, s: &str, x: i32, y: i32, font: &MonoFont<'_>, colour: Rgb565, align: Alignment) {
    let style = MonoTextStyle::new(font, colour);
    let layout = TextStyleBuilder::new().alignment(align).baseline(Baseline::Top).build();
    let _ = Text::with_text_style(s, Point::new(x, y), style, layout).draw(d);
}

/// Draws a filled rectangle.
fn rect<D: DrawTarget<Color = Rgb565>>(d: &mut D, x: i32, y: i32, w: u32, h: u32, colour: Rgb565) {
    let _ = Rectangle::new(Point::new(x, y), Size::new(w, h)).into_styled(PrimitiveStyle::with_fill(colour)).draw(d);
}

/// Draws a rectangle outline one pixel wide.
fn outline<D: DrawTarget<Color = Rgb565>>(d: &mut D, x: i32, y: i32, w: u32, h: u32, colour: Rgb565) {
    let _ = Rectangle::new(Point::new(x, y), Size::new(w, h)).into_styled(PrimitiveStyle::with_stroke(colour, 1)).draw(d);
}

/// The name of a role number; unknown numbers are "auto".
fn role_name(r: u8) -> &'static str {
    match r {
        0 => "client",
        1 => "repeater",
        2 => "relay",
        3 => "anchor",
        _ => "auto",
    }
}

/// Signal quality from the SNR: how much margin the link has.
fn snr_colour(snr: i32) -> Rgb565 {
    if snr >= 5 {
        GOOD
    } else if snr >= -5 {
        WARN
    } else {
        BAD
    }
}

/// Draws the whole page: the boot picture, or header, page content and page dots.
fn draw<D: DrawTarget<Color = Rgb565>>(d: &mut D, s: &Snap) {
    let _ = d.clear(BG);
    if s.page == PAGE_BOOT {
        let raw = ImageRaw::<BinaryColor>::new(&art::BOOT_T114, 128);
        let _ = Image::new(&raw, Point::new((W - 128) / 2, (H - 64) / 2)).draw(&mut d.color_converted());
        outline(d, 0, 0, W as u32, H as u32, ACCENT);
        return;
    }

    // Header: the name, the page, the battery.
    rect(d, 0, 0, W as u32, 21, if s.alert { WARN } else { BAR });
    text(d, "MÅ:RSE", 5, 3, &FONT_9X15_BOLD, if s.alert { BG } else { TEXT }, Alignment::Left);
    let mut mid = Str::new();
    let _ = match s.page {
        PAGE_HOME => mid.push_str("Home"),
        PAGE_SIGNAL => mid.push_str("Nearby"),
        PAGE_MESSAGES => mid.push_str("Messages"),
        PAGE_RADIO => mid.push_str("Radio"),
        _ => mid.push_str("System"),
    };
    text(d, &mid, 100, 6, &FONT_6X10, if s.alert { BG } else { DIM }, Alignment::Left);
    let pct = battery_percent(s.batt_mv);
    let mut b = Str::new();
    if s.batt_mv < 2500 {
        let _ = b.push_str("no batt");
    } else {
        let _ = write!(b, "{pct}%");
    }
    let bc = if s.batt_mv < 2500 { DIM } else { battery_colour(pct, s.usb) };
    text(d, &b, W - 6, 6, &FONT_6X10, if s.alert { BG } else { bc }, Alignment::Right);
    // Bluetooth dot.
    let dot = if s.bt_conn { ACCENT } else if s.bt_on { DIM } else { BAR };
    rect(d, W - 62, 8, 5, 5, if s.alert { BG } else { dot });

    match s.page {
        PAGE_HOME => home(d, s, pct),
        PAGE_SIGNAL => signal(d, s),
        PAGE_MESSAGES => messages(d, s),
        PAGE_RADIO => radio(d, s),
        _ => system(d, s, pct),
    }

    // Page dots.
    for i in 0..PAGES {
        let x = W / 2 - (PAGES as i32 * 10) / 2 + i as i32 * 10;
        rect(d, x, H - 5, 4, 3, if i == s.page { TEXT } else { BAR });
    }
}

/// The home page: name, ID, counts, role and battery bar.
fn home<D: DrawTarget<Color = Rgb565>>(d: &mut D, s: &Snap, pct: u32) {
    let name = if s.name.is_empty() { "Må:rse node" } else { s.name.as_str() };
    text(d, name, 8, 28, &FONT_10X20, TEXT, Alignment::Left);
    let mut id = Str::new();
    let _ = write!(id, "ID {:08x}", s.my_id);
    text(d, &id, 8, 54, &FONT_9X15_BOLD, ACCENT, Alignment::Left);
    let mut l = Str::new();
    let _ = write!(l, "Heard {}   Messages {}", s.nodes, s.msg_count);
    text(d, &l, 8, 76, &FONT_9X15_BOLD, TEXT, Alignment::Left);
    let mut r = Str::new();
    let _ = write!(r, "Role: {}{}", role_name(s.role_now), if s.modem { "  (modem for a host)" } else { "" });
    text(d, &r, 8, 96, &FONT_6X10, DIM, Alignment::Left);
    // Battery bar.
    if s.batt_mv >= 2500 {
        outline(d, 8, 112, 204, 10, DIM);
        rect(d, 10, 114, (pct * 200 / 100).max(1), 6, battery_colour(pct, s.usb));
        let mut v = Str::new();
        let _ = write!(v, "{}.{:02} V", s.batt_mv / 1000, s.batt_mv % 1000 / 10);
        text(d, &v, W - 6, 112, &FONT_6X10, DIM, Alignment::Right);
    }
}

/// The "Nearby" page: each neighbour with RSSI, SNR, a bar and its age.
fn signal<D: DrawTarget<Color = Rgb565>>(d: &mut D, s: &Snap) {
    if s.neighbours.is_empty() {
        text(d, "Nobody heard yet", W / 2, 58, &FONT_9X15_BOLD, DIM, Alignment::Center);
        text(d, "Nodes within radio range show up here", W / 2, 80, &FONT_6X10, DIM, Alignment::Center);
        return;
    }
    for (i, (id, rssi, snr, min)) in s.neighbours.iter().enumerate() {
        let y = 25 + i as i32 * 26;
        let c = snr_colour(*snr as i32);
        let mut l = Str::new();
        let _ = write!(l, "{id:08x}");
        text(d, &l, 6, y, &FONT_9X15_BOLD, TEXT, Alignment::Left);
        let mut r = Str::new();
        let _ = write!(r, "{rssi} dBm  SNR {snr}");
        text(d, &r, W - 6, y + 2, &FONT_6X10, c, Alignment::Right);
        // The bar: SNR from -20 to +10 dB.
        let w = (((*snr as i32 + 20).clamp(1, 30)) * 150 / 30) as u32;
        outline(d, 6, y + 17, 152, 5, BAR);
        rect(d, 7, y + 18, w, 3, c);
        text(d, &ago(*min), W - 6, y + 14, &FONT_6X10, DIM, Alignment::Right);
    }
}

/// The messages page: sender, age and up to two lines of 38 characters of each recent message.
fn messages<D: DrawTarget<Color = Rgb565>>(d: &mut D, s: &Snap) {
    if s.recent.is_empty() {
        text(d, "No messages yet", W / 2, 58, &FONT_9X15_BOLD, DIM, Alignment::Center);
        return;
    }
    for (i, (from, txt, min)) in s.recent.iter().enumerate() {
        let y = 24 + i as i32 * 36;
        let mut h = Str::new();
        let _ = write!(h, "{from:08x}  {}", ago(*min));
        text(d, &h, 6, y, &FONT_6X10, if i == 0 && s.alert { WARN } else { ACCENT }, Alignment::Left);
        // Two lines of 38 characters.
        let mut line = Str::new();
        let mut n = 0;
        let mut row = 0;
        for ch in txt.chars() {
            if n == 38 {
                text(d, &line, 6, y + 12 + row * 11, &FONT_6X10, TEXT, Alignment::Left);
                line.clear();
                n = 0;
                row += 1;
                if row == 2 {
                    break;
                }
            }
            let _ = line.push(ch);
            n += 1;
        }
        if row < 2 && !line.is_empty() {
            text(d, &line, 6, y + 12 + row * 11, &FONT_6X10, TEXT, Alignment::Left);
        }
    }
}

/// The radio page: settings, last signal, packet counts and airtime used.
fn radio<D: DrawTarget<Color = Rgb565>>(d: &mut D, s: &Snap) {
    let mut l = Str::new();
    let _ = write!(l, "{}.{:03} MHz   SF{}", s.freq_hz / 1_000_000, s.freq_hz / 1000 % 1000, s.sf);
    text(d, &l, 8, 26, &FONT_9X15_BOLD, TEXT, Alignment::Left);
    l.clear();
    let _ = write!(l, "BW {} kHz   {} dBm", s.bw_hz / 1000, s.tx_dbm);
    text(d, &l, 8, 46, &FONT_9X15_BOLD, TEXT, Alignment::Left);
    l.clear();
    let _ = write!(l, "Last RSSI {}  SNR {}", s.rssi, s.snr);
    text(d, &l, 8, 66, &FONT_9X15_BOLD, snr_colour(s.snr), Alignment::Left);
    l.clear();
    let _ = write!(l, "Heard {}   Sent {}", s.rx, s.tx);
    text(d, &l, 8, 86, &FONT_9X15_BOLD, TEXT, Alignment::Left);
    l.clear();
    let _ = write!(l, "Airtime used {}.{} % of {}.{} %", s.duty_used / 10, s.duty_used % 10, s.duty_limit / 10, s.duty_limit % 10);
    text(d, &l, 8, 108, &FONT_6X10, DIM, Alignment::Left);
}

/// The system page: version, uptime, battery, power source and Bluetooth.
fn system<D: DrawTarget<Color = Rgb565>>(d: &mut D, s: &Snap, pct: u32) {
    let mut l = Str::new();
    let _ = write!(l, "Version {VERSION}");
    text(d, &l, 8, 26, &FONT_9X15_BOLD, TEXT, Alignment::Left);
    l.clear();
    let _ = write!(l, "Up {} h {} min", s.up_min / 60, s.up_min % 60);
    text(d, &l, 8, 46, &FONT_9X15_BOLD, TEXT, Alignment::Left);
    l.clear();
    if s.batt_mv < 2500 {
        let _ = write!(l, "No battery");
    } else {
        let _ = write!(l, "Battery {}.{:02} V  {}%", s.batt_mv / 1000, s.batt_mv % 1000 / 10, pct);
    }
    text(d, &l, 8, 66, &FONT_9X15_BOLD, battery_colour(pct, s.usb), Alignment::Left);
    l.clear();
    let _ = write!(l, "Power: {}", if s.usb { "USB" } else { "battery" });
    text(d, &l, 8, 86, &FONT_9X15_BOLD, TEXT, Alignment::Left);
    let bt = if s.bt_conn { "connected" } else if s.bt_on { "waiting for a phone" } else { "off" };
    l.clear();
    let _ = write!(l, "Bluetooth: {bt}");
    text(d, &l, 8, 106, &FONT_6X10, DIM, Alignment::Left);
}

// ---------------------------------------------------------------------------------------------------------------
// The task

static BAND_BUF: StaticCell<[u8; (W * BAND_H * 2) as usize]> = StaticCell::new();

/// Draws the page band by band and sends each to the panel.
async fn paint(panel: &mut Panel, buf: &mut [u8], s: &Snap) {
    for i in 0..BANDS {
        let mut band = Band { buf: &mut *buf, y0: i * BAND_H };
        draw(&mut band, s);
        panel.blit(i * BAND_H, BAND_H, buf).await;
    }
}

/// Runs the screen and its button.
///
/// A short press steps forward, a hold of 800 ms steps back; a new message shows the message page.
/// The backlight goes off a minute after the last press or message.
#[embassy_executor::task]
pub async fn tft_task(
    spi: Spim<'static>,
    cs: Output<'static>,
    dc: Output<'static>,
    mut rst: Output<'static>,
    mut backlight: Output<'static>,
    button: Input<'static>,
) {
    let buf = BAND_BUF.init([0; (W * BAND_H * 2) as usize]);
    let mut panel = Panel { spi, cs, dc };
    panel.init(&mut rst).await;

    // Boot screen (a press skips it).
    paint(&mut panel, buf, &Snap { page: PAGE_BOOT, ..Snap::default() }).await;
    panel.on().await;
    backlight.set_low(); // the backlight is switched on by a LOW level on P0.15
    Timer::after(BOOT_SCREEN).await;

    let mut page = PAGE_HOME;
    let mut light = true;
    let mut last_input = Instant::now();
    let mut alert_until: Option<Instant> = None;
    let mut seen_msgs = MSG_COUNT.load(Relaxed);
    let mut shown: Option<Snap> = None;
    // The button is read by polling (every 30 ms): `down_since` is when it went low, `long_done` that the
    // one-second hold has already stepped back.
    let mut down_since: Option<Instant> = None;
    let mut long_done = false;
    let mut tick = 0u32;

    loop {
        // What the button did this round: None, Some(false) = a short press, Some(true) = a long hold.
        let mut action: Option<bool> = None;
        let low = button.is_low();
        match (low, down_since) {
            (true, None) => down_since = Some(Instant::now()),
            (true, Some(t)) if !long_done && t.elapsed() >= Duration::from_millis(800) => {
                long_done = true;
                action = Some(true);
            }
            (false, Some(t)) => {
                // Released: a press shorter than a second counts, if it lasted long enough not to be a glitch.
                if !long_done && t.elapsed() >= Duration::from_millis(40) {
                    action = Some(false);
                }
                down_since = None;
                long_done = false;
            }
            _ => {}
        }
        let asleep_before = last_input.elapsed() > BACKLIGHT_OFF_AFTER;
        if let Some(back) = action {
            last_input = Instant::now();
            // The first press after the backlight went off only turns it on.
            if !asleep_before {
                page = if back { (page + PAGES - 1) % PAGES } else { (page + 1) % PAGES };
                alert_until = None;
            }
        }

        // The screen is looked at twice a second, or at once after a press.
        if tick % 16 == 0 || action.is_some() {
            // A message that came since the last look.
            let msgs = MSG_COUNT.load(Relaxed);
            if msgs != seen_msgs {
                seen_msgs = msgs;
                page = PAGE_MESSAGES;
                alert_until = Some(Instant::now() + NEW_MESSAGE_FOR);
                last_input = Instant::now();
            }
            if alert_until.is_some_and(|t| Instant::now() > t) {
                alert_until = None;
            }
            if last_input.elapsed() > BACKLIGHT_OFF_AFTER {
                if light {
                    backlight.set_high();
                    light = false;
                }
            } else {
                let snap = snapshot(page, alert_until.is_some());
                if shown.as_ref() != Some(&snap) {
                    paint(&mut panel, buf, &snap).await;
                    shown = Some(snap);
                }
                if !light {
                    backlight.set_low();
                    light = true;
                }
            }
        }
        tick = tick.wrapping_add(1);
        Timer::after_millis(30).await;
    }
}
