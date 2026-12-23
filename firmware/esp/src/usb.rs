//! USB-Serial-JTAG (the ESP32-S3's built-in USB): companion frames in and out.
//! Shows up as an ordinary serial port on the PC (no driver needed).
//!
//! The Heltec V3 has no wire to the chip's USB pins: its USB-C goes to a
//! CP2102 bridge on UART0 (GPIO43 TX, GPIO44 RX), so there the same frames
//! run over that UART at 115200 baud.

use embassy_futures::join::join;
use embedded_io_async::{Read, Write};
#[cfg(not(feature = "board-heltec-v3"))]
use esp_hal::peripherals::USB_DEVICE;
#[cfg(not(feature = "board-heltec-v3"))]
use esp_hal::usb::usb_serial_jtag::UsbSerialJtag;
use maarse_core::companion::FrameDecoder;
use maarse_fw_common::bus::{USB_IN, USB_OUT};

/// Runs the frame link over the chip's built-in USB serial port.
#[cfg(not(feature = "board-heltec-v3"))]
#[embassy_executor::task]
pub async fn usb_task(usb: USB_DEVICE<'static>) {
    let (rx, tx) = UsbSerialJtag::new(usb).into_async().split();
    pump(rx, tx).await;
}

/// Runs the frame link over UART0 at 115200 baud (Heltec V3).
#[cfg(feature = "board-heltec-v3")]
#[embassy_executor::task]
pub async fn usb_task(
    uart: esp_hal::peripherals::UART0<'static>,
    rx_pin: esp_hal::peripherals::GPIO44<'static>,
    tx_pin: esp_hal::peripherals::GPIO43<'static>,
) {
    let uart = esp_hal::uart::Uart::new(uart, esp_hal::uart::Config::default().with_baudrate(115_200))
        .unwrap()
        .with_rx(rx_pin)
        .with_tx(tx_pin)
        .into_async();
    let (rx, tx) = uart.split();
    pump(rx, tx).await;
}

/// Frames in from the host and out to it, over whichever serial link the board has.
async fn pump<R: Read, W: Write>(mut rx: R, mut tx: W) {
    let reader = async {
        let mut dec = FrameDecoder::new();
        let mut buf = [0u8; 64];
        loop {
            match rx.read(&mut buf).await {
                Ok(n) if n > 0 => {
                    maarse_fw_common::bus::USB_BYTES_IN.fetch_add(n as u32, core::sync::atomic::Ordering::Relaxed);
                    dec.push(&buf[..n]);
                    while let Some(f) = dec.next_frame() {
                        maarse_fw_common::bus::USB_LAST_RX.store(
                            embassy_time::Instant::now().as_secs().max(1) as u32,
                            core::sync::atomic::Ordering::Relaxed,
                        );
                        USB_IN.send(f).await;
                    }
                }
                _ => embassy_time::Timer::after_millis(10).await,
            }
        }
    };
    let writer = async {
        loop {
            let frame = USB_OUT.receive().await;
            // If no host is connected, the FIFO fills up; write_all
            // then waits, and the frame is discarded after a second.
            let sent = embassy_time::with_timeout(
                embassy_time::Duration::from_secs(1),
                async {
                    let ok = tx.write_all(&frame).await.is_ok();
                    let _ = tx.flush().await;
                    ok
                },
            )
            .await;
            if sent == Ok(true) {
                maarse_fw_common::bus::USB_BYTES_OUT.fetch_add(frame.len() as u32, core::sync::atomic::Ordering::Relaxed);
            }
        }
    };
    join(reader, writer).await;
}
