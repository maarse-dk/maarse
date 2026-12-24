//! Proof that a Wi-Fi LoRa modem belongs to the host it connects to.
//!
//! A node in Wi-Fi modem mode connects to a host's backbone port and sends
//! `MM`; the host would then treat it as its own radio. Anyone could do that,
//! so a host with a modem key asks first:
//!
//! ```text
//! host  -> modem: length | 0xFF 'M' 'K' | nonce (16)              (a challenge)
//! modem -> host:  length | 0x7F | 0xFF 'M' 'R' | tag (16)          (in the snr byte's place)
//! tag = first 16 bytes of SHA-256("maarse/modem-auth" | key | nonce)
//! key = SHA-256("maarse/modem-key" | passphrase)
//! ```
//!
//! A modem that listens for its host (`listen:<port>`) asks the same the other
//! way round, before it sends or takes anything, so that whoever reaches its
//! port cannot use the radio:
//!
//! ```text
//! modem -> host: 'M' 'H' | nonce (16)                               (in place of `MM`)
//! host  -> modem: tag (16)
//! tag = first 16 bytes of SHA-256("maarse/modem-host" | key | nonce)
//! ```
//!
//! Then `MM` and the stream follow as above. The other label keeps one side's
//! answer from being used as the other's.
//!
//! The passphrase itself never crosses the network, and a recorded answer is
//! worthless for the next (random) challenge. The stream itself is neither
//! encrypted nor signed: someone on the path can still take it over.

use sha2::{Digest, Sha256};

/// Start of the host's challenge.
pub const CHALLENGE: [u8; 3] = [0xFF, b'M', b'K'];
/// Start of the modem's answer (after its 0x7F marker byte).
pub const RESPONSE: [u8; 3] = [0xFF, b'M', b'R'];
/// The marker in the modem's "snr" byte for an answer.
pub const RESPONSE_MARK: u8 = 0x7F;
pub const NONCE_LEN: usize = 16;
pub const TAG_LEN: usize = 16;
/// Start of a listening modem's challenge to the host.
pub const HOST_CHALLENGE: [u8; 2] = *b"MH";

/// The key a passphrase gives (stored in the modem, kept by the host).
pub fn key(passphrase: &[u8]) -> [u8; 32] {
    Sha256::new().chain_update(b"maarse/modem-key").chain_update(passphrase).finalize().into()
}

/// The answer to a challenge.
pub fn tag(key: &[u8; 32], nonce: &[u8]) -> [u8; TAG_LEN] {
    let h: [u8; 32] = Sha256::new().chain_update(b"maarse/modem-auth").chain_update(key).chain_update(nonce).finalize().into();
    let mut t = [0u8; TAG_LEN];
    t.copy_from_slice(&h[..TAG_LEN]);
    t
}

/// The host's answer to a listening modem's challenge.
pub fn host_tag(key: &[u8; 32], nonce: &[u8]) -> [u8; TAG_LEN] {
    let h: [u8; 32] = Sha256::new().chain_update(b"maarse/modem-host").chain_update(key).chain_update(nonce).finalize().into();
    let mut t = [0u8; TAG_LEN];
    t.copy_from_slice(&h[..TAG_LEN]);
    t
}

/// Whether two tags are the same, compared in constant time.
fn same(tag: &[u8; TAG_LEN], answer: &[u8]) -> bool {
    answer.len() == TAG_LEN && tag.iter().zip(answer).fold(0u8, |acc, (a, b)| acc | (a ^ b)) == 0
}

/// Whether `answer` is the modem's answer to `nonce`.
pub fn check(key: &[u8; 32], nonce: &[u8], answer: &[u8]) -> bool {
    same(&tag(key, nonce), answer)
}

/// Whether `answer` is the host's answer to `nonce`.
pub fn check_host(key: &[u8; 32], nonce: &[u8], answer: &[u8]) -> bool {
    same(&host_tag(key, nonce), answer)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn answer_matches_only_the_right_key_and_nonce() {
        let k = key(b"long modem passphrase");
        let n = [7u8; NONCE_LEN];
        assert!(check(&k, &n, &tag(&k, &n)));
        assert!(!check(&key(b"other"), &n, &tag(&k, &n)));
        assert!(!check(&k, &[8u8; NONCE_LEN], &tag(&k, &n)));
        assert!(!check(&k, &n, &tag(&k, &n)[..15]));
        assert!(check_host(&k, &n, &host_tag(&k, &n)));
        // Neither side's answer passes for the other's.
        assert!(!check_host(&k, &n, &tag(&k, &n)));
        assert!(!check(&k, &n, &host_tag(&k, &n)));
    }
}
