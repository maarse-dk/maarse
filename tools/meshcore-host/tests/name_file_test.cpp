// Standalone test of takeNameFile: a name written while one is being taken is kept.
// Build: cl /std:c++17 /EHsc name_file_test.cpp /I ..\app   or   g++ -std=c++17 -I ../app name_file_test.cpp
#include "NameFile.h"
#include <cstdio>

static int failures = 0;
#define CHECK(cond)                                                      \
  do {                                                                   \
    if (!(cond)) { printf("FAIL line %d: %s\n", __LINE__, #cond); failures++; } \
  } while (0)

int main() {
  const auto folder = std::filesystem::temp_directory_path() / "maarse-name-file-test";
  std::filesystem::remove_all(folder);
  std::filesystem::create_directories(folder);
  const auto file = folder / "name.txt";
  const auto write = [&](const char* name) { std::ofstream(file, std::ios::binary) << name; };

  CHECK(takeNameFile(file).empty());
  write("Old");
  CHECK(takeNameFile(file, [&] { write("New"); }) == "Old");
  CHECK(takeNameFile(file) == "New");
  CHECK(!std::filesystem::exists(file));
  std::filesystem::remove_all(folder);
  if (failures) return 1;
  printf("name_file_test: OK\n");
  return 0;
}
