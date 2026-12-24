#include "TunnelLink.h"

#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include <mbedtls/x509_crt.h>
#include <new>

#include "DateFloor.h"

namespace maarse {
namespace net {

namespace {

// What the certificate callback needs.
struct VerifyCtx { bool checkDates; };

// Certificate verification callback: without a synced clock the date errors are cleared, except for a
// certificate that had expired before the firmware was built.
int verifyCallback(void* p, mbedtls_x509_crt* crt, int, uint32_t* flags) {
  if (!static_cast<VerifyCtx*>(p)->checkDates) {
    // Clock not synced: the current date is unknown, so "not yet valid" and "expired" cannot be judged
    // against it. Every other failure (untrusted chain, bad signature, name mismatch, not a CA) stays in
    // `flags`. One date fact is still certain: a certificate whose notAfter lies before the day this
    // firmware was built has expired, whatever today is (floor date).
    *flags &= ~(uint32_t)(MBEDTLS_X509_BADCERT_EXPIRED | MBEDTLS_X509_BADCERT_FUTURE);
    Ymd floor;
    if (crt && parseCDate(__DATE__, floor)) {
      Ymd to;
      to.y = crt->valid_to.year; to.m = crt->valid_to.mon; to.d = crt->valid_to.day;
      if (expiredBeforeFloor(to, floor)) *flags |= (uint32_t)MBEDTLS_X509_BADCERT_EXPIRED;
    }
  }
  return 0;
}

// Reads one line without its newline.
bool readLine(WiFiClientSecure& client, char* out, size_t size, uint32_t timeoutMs) {
  size_t used = 0;
  const uint32_t started = millis();
  while (millis() - started < timeoutMs) {
    const int byte = client.read();
    if (byte < 0) {
      if (!client.connected() && !client.available()) break;
      delay(5);
    } else if (byte == '\n') {
      out[used] = 0;
      return true;
    } else if (used + 1 < size) {
      out[used++] = static_cast<char>(byte);
    } else {
      break;
    }
  }
  out[used] = 0;
  return false;
}

}  // namespace

// Checks the server certificate chain and host name against the stored authority certificate only.
bool verifyAuthority(WiFiClientSecure& client, const char* caPem, const char* host, bool checkDates) {
  const mbedtls_x509_crt* peer = client.getPeerCertificate();
  if (!peer || !caPem || !caPem[0]) return false;
  mbedtls_x509_crt trust;
  mbedtls_x509_crt_init(&trust);
  bool ok = false;
  if (mbedtls_x509_crt_parse(&trust, reinterpret_cast<const unsigned char*>(caPem), strlen(caPem) + 1) == 0) {
    uint32_t flags = 0;
    VerifyCtx ctx{checkDates};
    ok = mbedtls_x509_crt_verify(const_cast<mbedtls_x509_crt*>(peer), &trust, nullptr, host, &flags,
                                 verifyCallback, &ctx) == 0 && flags == 0;
  }
  mbedtls_x509_crt_free(&trust);
  return ok;
}

// The tunnel came up while the clock was unsynced; now that it is, check the dates of the live session's
// certificate chain. False = the chain has expired (the caller drops the session).
bool TunnelLink::revalidateDates() {
  if (!_client || !_s) return true;
  const bool ok = verifyAuthority(*_client, _s->ca, _s->host, true);
  if (ok) _datesChecked = true;
  return ok;
}

// Starts the connect worker at priority 0 unless one is running.
bool TunnelLink::start(bool checkDates) {
  bool expected = false;
  if (!_working.compare_exchange_strong(expected, true)) return false;
  _checkDates = checkDates;
  _finished.store(false);
  _paired.store(false);
  _problem.store((uint8_t)TunnelProblem::None);
  // Priority 0 on purpose: the TLS handshake (software ECC) must not starve the IDLE0 task watchdog.
  if (xTaskCreatePinnedToCore(worker, "net-tls", 10240, this, 0, nullptr, 0) != pdPASS) {
    _working.store(false);
    _problem.store((uint8_t)TunnelProblem::Unreachable);
    return false;
  }
  return true;
}

// FreeRTOS task: pairs or connects a session, leaves the result and deletes itself.
void TunnelLink::worker(void* self) {
  auto& l = *static_cast<TunnelLink*>(self);
  if (l._s->pairing()) {
    l.pair();
    l._ready = nullptr;
  } else {
    l._ready = l.connectSession().release();
  }
  // G: stack high-water mark of a full TLS handshake (10 KB task, 80 MHz): read it on the first boot.
  Serial.printf("[net] tls worker stack free (min) %u B\n", (unsigned)(uxTaskGetStackHighWaterMark(nullptr) * sizeof(StackType_t)));
  l._finished.store(true);
  l._working.store(false);
  vTaskDelete(nullptr);
}

// Takes over the result of a finished worker.
TunnelLink::Result TunnelLink::poll() {
  if (!_finished.exchange(false)) return Result::None;
  if (_paired.load()) return Result::Paired;
  if (_ready) {
    _client.reset(_ready);
    _ready = nullptr;
    _datesChecked = _checkDates;
    if (_client->connected()) return Result::Connected;
    close();
  }
  return Result::Failed;
}

// Reads waiting bytes from the tunnel.
int TunnelLink::read(uint8_t* buf, size_t cap) {
  if (!_client) return 0;
  int avail = _client->available();
  if (avail <= 0) return 0;
  if ((size_t)avail < cap) cap = (size_t)avail;
  int n = _client->read(buf, cap);
  return n > 0 ? n : 0;
}

// Writes to the tunnel; a short write closes it.
bool TunnelLink::write(const uint8_t* data, size_t len) {
  if (!_client) return false;
  if (_client->write(data, len) != len) {
    close();
    return false;
  }
  return true;
}

// Drops the connection.
void TunnelLink::close() {
  _client.reset();
}

// Connects with TLS, verifies the server before sending anything, then logs in with the token.
std::unique_ptr<WiFiClientSecure> TunnelLink::connectSession() {
  std::unique_ptr<WiFiClientSecure> client(new (std::nothrow) WiFiClientSecure);
  if (!client) { _problem.store((uint8_t)TunnelProblem::Unreachable); return nullptr; }
  client->setInsecure();  // chain and name are verified below, before the token is sent
  client->setHandshakeTimeout(8);
  if (!client->connect(_s->host, _s->port, 5000)) {
    Serial.println("[net] tunnel: could not connect (TCP or TLS handshake failed)");
    _problem.store((uint8_t)TunnelProblem::Unreachable);
    return nullptr;
  }
  client->setTimeout(1);
  if (!verifyAuthority(*client, _s->ca, _s->host, _checkDates)) {
    Serial.printf("[net] tunnel: certificate rejected (dates %s)\n", _checkDates ? "checked" : "not checked, clock unsynced");
    _problem.store((uint8_t)TunnelProblem::CertificateRejected);
    return nullptr;
  }
  char hello[sizeof("MAARSE-KISS/1 \n") + sizeof(_s->token)];
  const int length = snprintf(hello, sizeof(hello), "MAARSE-KISS/1 %s\n", _s->token);
  if (length < 0 || static_cast<size_t>(length) >= sizeof(hello) ||
      client->write(reinterpret_cast<const uint8_t*>(hello), length) != static_cast<size_t>(length)) {
    _problem.store((uint8_t)TunnelProblem::NoAnswer);
    return nullptr;
  }
  char line[48];
  if (!readLine(*client, line, sizeof(line), 4000)) {
    Serial.println("[net] tunnel: no answer from the server");
    _problem.store((uint8_t)TunnelProblem::NoAnswer);
    return nullptr;
  }
  if (strcmp(line, "OK") != 0) {
    Serial.printf("[net] tunnel: server answered \"%s\"\n", line);
    _problem.store((uint8_t)(strcmp(line, "ERR token") == 0 ? TunnelProblem::TokenRefused
                           : strcmp(line, "ERR worker") == 0 ? TunnelProblem::NoWorker : TunnelProblem::NoAnswer));
    return nullptr;
  }
  return client;
}

// Redeems a pairing code: checks the server certificate against the pin before sending the secret,
// then receives the gateway token and authority certificate.
// Pairing: token "pair-<secret 20 hex>-<pin 32 hex>". The authority is not known yet, so the
// certificate is accepted only if the start of its SHA-256 equals the pin, which is checked
// BEFORE the secret is sent (pin checking is mandatory here, dates are irrelevant to a pin).
void TunnelLink::pair() {
  if (strlen(_s->token) != 58) {  // 5 + 20 + 1 + 32
    _problem.store((uint8_t)TunnelProblem::PairingRefused);
    return;
  }
  char secret[21];
  memcpy(secret, _s->token + 5, 20);
  secret[20] = 0;
  const char* pin = _s->token + 26;
  std::unique_ptr<WiFiClientSecure> client(new (std::nothrow) WiFiClientSecure);
  if (!client) return;
  client->setInsecure();
  client->setHandshakeTimeout(8);
  if (!client->connect(_s->host, _s->port, 5000)) {
    _problem.store((uint8_t)TunnelProblem::Unreachable);
    return;
  }
  client->setTimeout(1);
  uint8_t sha[32];
  if (!client->getFingerprintSHA256(sha)) return;
  char seen[33];
  for (int i = 0; i < 16; ++i) snprintf(seen + 2 * i, 3, "%02x", sha[i]);
  if (memcmp(seen, pin, 32) != 0) {
    Serial.printf("[net] pairing: wrong server (pin %.8s.. expected %.8s..)\n", seen, pin);
    _problem.store((uint8_t)TunnelProblem::WrongServer);
    return;
  }
  char hello[48];
  const size_t length = snprintf(hello, sizeof(hello), "MAARSE-PAIR/1 %s\n", secret);
  if (client->write(reinterpret_cast<const uint8_t*>(hello), length) != length) return;
  char line[200];
  if (!readLine(*client, line, sizeof(line), 4000)) return;
  if (strcmp(line, "ERR") == 0) {
    _problem.store((uint8_t)TunnelProblem::PairingRefused);
    return;
  }
  constexpr char paired[] = "PAIRED ";
  if (strncmp(line, paired, sizeof(paired) - 1) != 0) return;
  const char* token = line + sizeof(paired) - 1;
  const size_t tl = strlen(token);
  if (tl < 32 || tl >= sizeof(_newToken)) return;
  for (size_t i = 0; i < tl; ++i) {
    const char c = token[i];
    if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '-' || c == '_')) return;
  }
  if (!readLine(*client, _newAuthority, sizeof(_newAuthority), 4000)) return;
  memcpy(_newToken, token, tl + 1);
  _paired.store(true);
}

}  // namespace net
}  // namespace maarse
