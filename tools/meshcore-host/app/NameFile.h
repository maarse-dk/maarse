// The pending rename of the node: the host writes name.txt, the worker takes it.
#pragma once
#include <filesystem>
#include <fstream>
#include <functional>
#include <string>
#include <system_error>

// Takes the name out of `path` ("" if there is none). The file is moved aside
// before it is read, so that a newer name written meanwhile stays for the next
// round instead of being deleted unread. `claimed` is for the test.
inline std::string takeNameFile(const std::filesystem::path& path, const std::function<void()>& claimed = {}) {
  std::error_code error;
  auto working = path;
  working += ".taking";
  std::filesystem::rename(path, working, error);
  if (error) return {};
  if (claimed) claimed();
  std::string name;
  {
    std::ifstream input(working, std::ios::binary);
    std::getline(input, name);
  }
  std::filesystem::remove(working, error);
  return name;
}
