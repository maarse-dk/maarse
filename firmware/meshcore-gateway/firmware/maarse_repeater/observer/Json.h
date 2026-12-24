// Tiny JSON object writer: insertion-ordered keys, escaped strings. No dependencies.
#pragma once
#include <cstdint>
#include <cstdio>
#include <string>

namespace maarse {
namespace obs {

// Appends a value as a quoted and escaped JSON string; bytes from 0x80 are copied as they are.
inline void jsonEscapeInto(std::string& s, const std::string& v) {
  s += '"';
  for (unsigned char c : v) {
    switch (c) {
      case '"': s += "\\\""; break;
      case '\\': s += "\\\\"; break;
      case '\n': s += "\\n"; break;
      case '\r': s += "\\r"; break;
      case '\t': s += "\\t"; break;
      default:
        if (c < 0x20) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); s += b; }
        else s += char(c);
    }
  }
  s += '"';
}

// Builds one JSON object with keys in insertion order.
class JsonObj {
public:
  // Adds a string member.
  JsonObj& str(const char* k, const std::string& v) { key(k); jsonEscapeInto(s_, v); return *this; }
  // Adds an unsigned number.
  JsonObj& num(const char* k, uint64_t v) { key(k); s_ += std::to_string(v); return *this; }
  // Adds a signed number.
  JsonObj& inum(const char* k, int64_t v) { key(k); s_ += std::to_string(v); return *this; }
  // Adds true or false.
  JsonObj& boolean(const char* k, bool v) { key(k); s_ += v ? "true" : "false"; return *this; }
  // Adds null.
  JsonObj& null(const char* k) { key(k); s_ += "null"; return *this; }
  // Adds ready made JSON text unchanged.
  JsonObj& raw(const char* k, const std::string& json) { key(k); s_ += json; return *this; }
  // The finished object text.
  std::string finish() const { return s_.empty() ? std::string("{}") : s_ + "}"; }

private:
  // Writes the separator and the key.
  void key(const char* k) {
    s_ += s_.empty() ? '{' : ',';
    jsonEscapeInto(s_, k);
    s_ += ':';
  }
  std::string s_;
};

}  // namespace obs
}  // namespace maarse
