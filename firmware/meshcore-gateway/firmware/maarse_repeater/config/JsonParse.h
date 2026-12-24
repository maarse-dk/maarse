// Minimal JSON reader (objects, arrays, strings, numbers, bool, null). Numbers keep their source text
// so "869.618" round-trips exactly. Depth limited; input size is the caller's business.
#pragma once
#include <cstdlib>
#include <string>
#include <utility>
#include <vector>

namespace maarse {
namespace cfg {

// One parsed JSON value.
struct JVal {
  // The kind of a JSON value.
  enum T { Null, Bool, Num, Str, Obj, Arr } t = Null;
  bool b = false;
  std::string s;  // string value, or number source text
  std::vector<std::pair<std::string, JVal>> obj;
  std::vector<JVal> arr;
  // The member with the key, or null.
  const JVal* get(const std::string& k) const {
    for (auto& kv : obj) if (kv.first == k) return &kv.second;
    return nullptr;
  }
  // Scalar to the string form the settings use. False for null/object/array.
  bool scalar(std::string& out) const {
    switch (t) {
      case Str: case Num: out = s; return true;
      case Bool: out = b ? "on" : "off"; return true;
      default: return false;
    }
  }
};

// Recursive descent JSON parser.
class JsonParser {
public:
  // Parses a whole text; data after the value is an error.
  static bool parse(const std::string& in, JVal& out, std::string* err = nullptr) {
    JsonParser p(in);
    p.ws();
    if (!p.value(out, 0)) { if (err) *err = p.err_.empty() ? "bad json" : p.err_; return false; }
    p.ws();
    if (p.i_ != in.size()) { if (err) *err = "trailing data"; return false; }
    return true;
  }

private:
  // Parses over the given text, which must outlive the parser.
  explicit JsonParser(const std::string& s) : s_(s) {}
  const std::string& s_;
  size_t i_ = 0;
  std::string err_;
  // Skips white space.
  void ws() { while (i_ < s_.size() && (s_[i_] == ' ' || s_[i_] == '\n' || s_[i_] == '\r' || s_[i_] == '\t')) i_++; }
  // Consumes the word when it comes next.
  bool lit(const char* w) {
    size_t n = std::char_traits<char>::length(w);
    if (s_.compare(i_, n, w) == 0) { i_ += n; return true; }
    return false;
  }
  // Appends a code point below 0x10000 as UTF-8. Surrogate halves are encoded one by one.
  static void utf8(std::string& o, unsigned c) {
    if (c < 0x80) o += char(c);
    else if (c < 0x800) { o += char(0xC0 | (c >> 6)); o += char(0x80 | (c & 63)); }
    else { o += char(0xE0 | (c >> 12)); o += char(0x80 | ((c >> 6) & 63)); o += char(0x80 | (c & 63)); }
  }
  // Reads a JSON string with its escapes; raw control characters are refused.
  bool str(std::string& o) {
    if (i_ >= s_.size() || s_[i_] != '"') return false;
    i_++;
    while (i_ < s_.size()) {
      char c = s_[i_++];
      if (c == '"') return true;
      if (c == '\\') {
        if (i_ >= s_.size()) return false;
        char e = s_[i_++];
        switch (e) {
          case 'n': o += '\n'; break; case 't': o += '\t'; break; case 'r': o += '\r'; break;
          case 'b': o += '\b'; break; case 'f': o += '\f'; break;
          case '"': case '\\': case '/': o += e; break;
          case 'u': {
            if (i_ + 4 > s_.size()) return false;
            unsigned v = 0;
            for (int k = 0; k < 4; k++) {
              char h = s_[i_++];
              v <<= 4;
              if (h >= '0' && h <= '9') v |= h - '0';
              else if (h >= 'a' && h <= 'f') v |= h - 'a' + 10;
              else if (h >= 'A' && h <= 'F') v |= h - 'A' + 10;
              else return false;
            }
            utf8(o, v);
            break;
          }
          default: return false;
        }
      } else if ((unsigned char)c < 0x20) return false;
      else o += c;
    }
    return false;
  }
  // Reads one value into v, at most 8 levels deep.
  bool value(JVal& v, int depth) {
    if (depth > 8) { err_ = "too deep"; return false; }
    ws();
    if (i_ >= s_.size()) return false;
    char c = s_[i_];
    if (c == '{') {
      i_++; v.t = JVal::Obj; ws();
      if (i_ < s_.size() && s_[i_] == '}') { i_++; return true; }
      for (;;) {
        ws();
        std::string k;
        if (!str(k)) return false;
        ws();
        if (i_ >= s_.size() || s_[i_++] != ':') return false;
        JVal c2;
        if (!value(c2, depth + 1)) return false;
        v.obj.emplace_back(std::move(k), std::move(c2));
        ws();
        if (i_ >= s_.size()) return false;
        if (s_[i_] == ',') { i_++; continue; }
        if (s_[i_] == '}') { i_++; return true; }
        return false;
      }
    }
    if (c == '[') {
      i_++; v.t = JVal::Arr; ws();
      if (i_ < s_.size() && s_[i_] == ']') { i_++; return true; }
      for (;;) {
        JVal c2;
        if (!value(c2, depth + 1)) return false;
        v.arr.push_back(std::move(c2));
        ws();
        if (i_ >= s_.size()) return false;
        if (s_[i_] == ',') { i_++; continue; }
        if (s_[i_] == ']') { i_++; return true; }
        return false;
      }
    }
    if (c == '"') { v.t = JVal::Str; return str(v.s); }
    if (lit("true")) { v.t = JVal::Bool; v.b = true; return true; }
    if (lit("false")) { v.t = JVal::Bool; v.b = false; return true; }
    if (lit("null")) { v.t = JVal::Null; return true; }
    size_t st = i_;
    if (s_[i_] == '-') i_++;
    while (i_ < s_.size() && ((s_[i_] >= '0' && s_[i_] <= '9') || s_[i_] == '.' || s_[i_] == 'e' || s_[i_] == 'E' || s_[i_] == '+' || s_[i_] == '-')) i_++;
    if (i_ == st) return false;
    v.t = JVal::Num;
    v.s = s_.substr(st, i_ - st);
    char* e;
    strtod(v.s.c_str(), &e);
    return *e == 0;
  }
};

}  // namespace cfg
}  // namespace maarse
