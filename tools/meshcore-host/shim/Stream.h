#pragma once
#include <stddef.h>
#include <stdint.h>
#include <string.h>

#define DEC 10
#define HEX 16
#define OCT 8
#define BIN 2

// The part of Arduino's Print that MeshCore uses.
class Print {
public:
  virtual ~Print() = default;
  virtual size_t write(uint8_t b) = 0;
  // Writes a block byte by byte.
  virtual size_t write(const uint8_t* buffer, size_t size) {
    size_t t = 0;
    for (size_t i = 0; i < size; i++) t += write(buffer[i]);
    return t;
  }
  // Writes a text; nothing for a null pointer.
  size_t write(const char* str) { return str ? write((const uint8_t*)str, strlen(str)) : 0; }
  // Writes characters as bytes.
  size_t write(const char* buffer, size_t size) { return write((const uint8_t*)buffer, size); }

  // Writes a text.
  virtual size_t print(const char* s) { return write(s); }
  // Writes one character.
  size_t print(char c) { return write((uint8_t)c); }
  // Number printing does nothing unless a subclass overrides it.
  virtual size_t print(int v, int r = DEC) { return 0; }
  // Does nothing unless overridden.
  virtual size_t print(unsigned int v, int r = DEC) { return 0; }
  // Does nothing unless overridden.
  virtual size_t print(long v, int r = DEC) { return 0; }
  // Does nothing unless overridden.
  virtual size_t print(unsigned long v, int r = DEC) { return 0; }
  // Does nothing unless overridden.
  virtual size_t print(double v, int p = 2) { return 0; }
  // Writes a newline.
  virtual size_t println() { return write((const uint8_t*)"\n", 1); }
  // Writes a text and a newline.
  virtual size_t println(const char* s) { return print(s) + println(); }
  // Nothing to flush here.
  virtual void flush() {}
};

// The part of Arduino's Stream that MeshCore uses.
class Stream : public Print {
public:
  // No input by default.
  virtual int available() { return 0; }
  // Returns -1: nothing to read by default.
  virtual int read() { return -1; }
  // Returns -1: nothing to peek by default.
  virtual int peek() { return -1; }
  // Reads up to length bytes while input is available.
  size_t readBytes(uint8_t* buffer, size_t length) {
    size_t i = 0;
    while (i < length && available()) buffer[i++] = (uint8_t)read();
    return i;
  }
  // Reads characters as bytes.
  size_t readBytes(char* buffer, size_t length) { return readBytes((uint8_t*)buffer, length); }
};
