//! The memory layout: the app is linked for firmware slot A, the same on both
//! boards (`maarse_nrfboot::map`; see src/ota.rs). The boot guard in front of
//! it (firmware/nrf-boot) is built on its own and joined with the app by
//! maarse-uf2. LENGTH is the slot's size, so a build that links is also one the
//! update accepts.
use maarse_nrfboot::map;
use std::{env, fs, path::PathBuf};

/// Checks that exactly one board feature is chosen, writes `memory.x` for slot A and passes the link
/// arguments.
///
/// Panics without exactly one board; warns when `MAARSE_RELEASE_PUBKEY` is missing or empty.
fn main() {
    let out = PathBuf::from(env::var_os("OUT_DIR").unwrap());
    let wismesh = env::var_os("CARGO_FEATURE_BOARD_WISMESH_TAG").is_some();
    let xiao = env::var_os("CARGO_FEATURE_BOARD_XIAO_NRF52840").is_some();
    let t114 = env::var_os("CARGO_FEATURE_BOARD_HELTEC_T114").is_some();
    if [wismesh, xiao, t114].iter().filter(|&&b| b).count() != 1 {
        panic!(
            "Choose exactly one board: --features board-wismesh-tag, board-xiao-nrf52840 or board-heltec-t114"
        );
    }
    let memory = format!(
        "MEMORY\n{{\n  FLASH : ORIGIN = 0x{:X}, LENGTH = 0x{:X}\n  RAM : ORIGIN = 0x20000008, LENGTH = 0x3FFF8\n}}\n",
        map::APP,
        map::APP_SIZE
    );
    fs::write(out.join("memory.x"), memory).unwrap();
    println!("cargo:rustc-link-search={}", out.display());
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-env-changed=MAARSE_RELEASE_PUBKEY");
    println!("cargo:rerun-if-env-changed=MAARSE_FW_VERSION");
    if env::var("MAARSE_RELEASE_PUBKEY").map_or(true, |key| key.is_empty()) {
        println!(
            "cargo:warning=MAARSE_RELEASE_PUBKEY is not set: over-the-air firmware updates are disabled."
        );
    }
    println!("cargo:rustc-link-arg=--nmagic");
    println!("cargo:rustc-link-arg=-Tlink.x");
}
