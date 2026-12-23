//! TOTP (RFC 6238) for the dashboard's two-factor login: HMAC-SHA-1, 6 digits, 30 s steps, plus Base32 for
//! the key an authenticator app takes. SHA-1 is written out here (a few lines) instead of adding a crate:
//! every authenticator app expects SHA-1 and nothing else in the host needs it. HMAC-SHA-1 is safe for this
//! use (a keyed MAC, not a collision-resistance use).

pub const STEP_SECS: u64 = 30;
pub const DIGITS: u32 = 6;

/// SHA-1 of `data`.
fn sha1(data: &[u8]) -> [u8; 20] {
    let mut h: [u32; 5] = [0x6745_2301, 0xEFCD_AB89, 0x98BA_DCFE, 0x1032_5476, 0xC3D2_E1F0];
    let mut msg = data.to_vec();
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&((data.len() as u64) * 8).to_be_bytes());
    for block in msg.chunks_exact(64) {
        let mut w = [0u32; 80];
        for (i, word) in block.chunks_exact(4).enumerate() {
            w[i] = u32::from_be_bytes([word[0], word[1], word[2], word[3]]);
        }
        for i in 16..80 {
            w[i] = (w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16]).rotate_left(1);
        }
        let [mut a, mut b, mut c, mut d, mut e] = h;
        for (i, wi) in w.iter().enumerate() {
            let (f, k) = match i {
                0..=19 => ((b & c) | (!b & d), 0x5A82_7999),
                20..=39 => (b ^ c ^ d, 0x6ED9_EBA1),
                40..=59 => ((b & c) | (b & d) | (c & d), 0x8F1B_BCDC),
                _ => (b ^ c ^ d, 0xCA62_C1D6u32),
            };
            let t = a.rotate_left(5).wrapping_add(f).wrapping_add(e).wrapping_add(k).wrapping_add(*wi);
            e = d;
            d = c;
            c = b.rotate_left(30);
            b = a;
            a = t;
        }
        for (x, y) in h.iter_mut().zip([a, b, c, d, e]) {
            *x = x.wrapping_add(y);
        }
    }
    let mut out = [0u8; 20];
    for (i, x) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&x.to_be_bytes());
    }
    out
}

/// HMAC-SHA-1 of `msg` under `key`.
fn hmac_sha1(key: &[u8], msg: &[u8]) -> [u8; 20] {
    let mut k = [0u8; 64];
    if key.len() > 64 {
        k[..20].copy_from_slice(&sha1(key));
    } else {
        k[..key.len()].copy_from_slice(key);
    }
    let mut inner: Vec<u8> = k.iter().map(|b| b ^ 0x36).collect();
    inner.extend_from_slice(msg);
    let inner = sha1(&inner);
    let mut outer: Vec<u8> = k.iter().map(|b| b ^ 0x5c).collect();
    outer.extend_from_slice(&inner);
    sha1(&outer)
}

/// The code for one time step counter, with `digits` digits (RFC 4226 dynamic truncation).
pub fn code_for_counter(secret: &[u8], counter: u64, digits: u32) -> u32 {
    let mac = hmac_sha1(secret, &counter.to_be_bytes());
    let offset = (mac[19] & 0x0f) as usize;
    let bin = u32::from_be_bytes([mac[offset] & 0x7f, mac[offset + 1], mac[offset + 2], mac[offset + 3]]);
    bin % 10u32.pow(digits)
}

/// The step number at a Unix time.
pub fn step_at(unix: u64) -> u64 {
    unix / STEP_SECS
}

/// Checks a 6-digit code at `unix` with one step of drift either way. Returns the matching step, which the
/// caller stores so the same code cannot be used again (replay protection: accept only steps above the last
/// used one). Compares all three candidates without stopping at the first.
pub fn verify(secret: &[u8], code: &str, unix: u64, last_used_step: u64) -> Option<u64> {
    let code = code.trim();
    if code.len() != DIGITS as usize || !code.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let now = step_at(unix);
    let mut found = None;
    for step in now.saturating_sub(1)..=now + 1 {
        let expected = format!("{:0width$}", code_for_counter(secret, step, DIGITS), width = DIGITS as usize);
        let same = expected.len() == code.len()
            && expected.bytes().zip(code.bytes()).fold(0u8, |acc, (a, b)| acc | (a ^ b)) == 0;
        if same && step > last_used_step && found.is_none_or(|s| step > s) {
            found = Some(step);
        }
    }
    found
}

const B32: &[u8; 32] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

/// Base32 (RFC 4648, no padding), the form authenticator apps take as the key.
pub fn base32(data: &[u8]) -> String {
    let mut out = String::new();
    let (mut buffer, mut bits) = (0u32, 0u32);
    for &b in data {
        buffer = (buffer << 8) | b as u32;
        bits += 8;
        while bits >= 5 {
            out.push(B32[((buffer >> (bits - 5)) & 31) as usize] as char);
            bits -= 5;
        }
    }
    if bits > 0 {
        out.push(B32[((buffer << (5 - bits)) & 31) as usize] as char);
    }
    out
}

#[cfg_attr(not(test), allow(dead_code))]
/// Decodes Base32, ignoring spaces, dashes, padding and case; None for any other character.
pub fn base32_decode(text: &str) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    let (mut buffer, mut bits) = (0u32, 0u32);
    for c in text.chars() {
        if matches!(c, ' ' | '-' | '=') {
            continue;
        }
        let v = B32.iter().position(|&x| x as char == c.to_ascii_uppercase())? as u32;
        buffer = (buffer << 5) | v;
        bits += 5;
        if bits >= 8 {
            out.push((buffer >> (bits - 8)) as u8);
            bits -= 8;
        }
    }
    Some(out)
}

/// Percent-encodes everything except unreserved characters (the colon in "Må:rse" must be encoded in an otpauth label).
pub fn pct(text: &str) -> String {
    let mut out = String::new();
    for b in text.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

/// The `otpauth://` address the QR code holds.
pub fn otpauth_uri(issuer: &str, account: &str, secret: &[u8]) -> String {
    format!(
        "otpauth://totp/{}:{}?secret={}&issuer={}&algorithm=SHA1&digits={DIGITS}&period={STEP_SECS}",
        pct(issuer),
        pct(account),
        base32(secret),
        pct(issuer)
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    const RFC_SECRET: &[u8] = b"12345678901234567890";

    #[test]
    fn sha1_known_answers() {
        let hex = |b: [u8; 20]| b.iter().map(|x| format!("{x:02x}")).collect::<String>();
        assert_eq!(hex(sha1(b"")), "da39a3ee5e6b4b0d3255bfef95601890afd80709");
        assert_eq!(hex(sha1(b"abc")), "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert_eq!(hex(sha1(&[b'a'; 1000])), "291e9a6c66994949b57ba5e650361e98fc36b1ba");
    }

    /// RFC 6238 appendix B, SHA-1 column, 8 digits.
    #[test]
    fn rfc6238_vectors() {
        for (t, want) in [
            (59u64, 94_287_082u32),
            (1_111_111_109, 7_081_804),
            (1_111_111_111, 14_050_471),
            (1_234_567_890, 89_005_924),
            (2_000_000_000, 69_279_037),
            (20_000_000_000, 65_353_130),
        ] {
            assert_eq!(code_for_counter(RFC_SECRET, step_at(t), 8), want, "t={t}");
        }
    }

    #[test]
    fn six_digit_code_drift_and_replay() {
        let t = 1_111_111_109u64;
        let code = format!("{:06}", code_for_counter(RFC_SECRET, step_at(t), 6));
        assert_eq!(code, "081804");
        assert_eq!(verify(RFC_SECRET, &code, t, 0), Some(step_at(t)));
        // One step of drift either way is accepted, two are not.
        assert!(verify(RFC_SECRET, &code, t + 30, 0).is_some());
        assert!(verify(RFC_SECRET, &code, t - 30, 0).is_some());
        assert!(verify(RFC_SECRET, &code, t + 90, 0).is_none());
        assert!(verify(RFC_SECRET, &code, t - 90, 0).is_none());
        // Replay: the same step cannot be used twice, and nothing older than the last used step.
        assert!(verify(RFC_SECRET, &code, t, step_at(t)).is_none());
        assert!(verify(RFC_SECRET, &code, t, step_at(t) + 5).is_none());
        // Malformed codes.
        for bad in ["", "12345", "1234567", "08180a", "081 804"] {
            assert!(verify(RFC_SECRET, bad, t, 0).is_none(), "{bad}");
        }
        assert!(verify(RFC_SECRET, "000000", t, 0).is_none() || code == "000000");
    }

    #[test]
    fn base32_roundtrip_and_uri() {
        assert_eq!(base32(b"foobar"), "MZXW6YTBOI");
        assert_eq!(base32(b"fooba"), "MZXW6YTB");
        assert_eq!(base32_decode("mzxw 6ytb-oi==").unwrap(), b"foobar");
        assert!(base32_decode("MZ1W").is_none());
        let uri = otpauth_uri("Må:rse", "morgan", RFC_SECRET);
        assert!(uri.starts_with("otpauth://totp/M%C3%A5%3Arse:morgan?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=M%C3%A5%3Arse"), "{uri}");
        assert!(uri.contains("algorithm=SHA1&digits=6&period=30"));
    }
}
