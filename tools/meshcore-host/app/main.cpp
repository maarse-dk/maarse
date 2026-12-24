// meshcore-host: run one or more virtual MeshCore nodes on a PC, using a
// Heltec (or any board) running the official `kiss_modem` firmware as the LoRa gateway.
//
//   meshcore-host --port COM9 | --tcp 192.168.1.148:5055 --node PC-Alice [--node PC-Bob] [--data .\data] [--verbose]

#include <Arduino.h>
#include "portable.h"
#include <chrono>
#include <algorithm>
#include <chrono>
#include <ctime>
#include <filesystem>
#include <map>
#include <fstream>
#include <iostream>
#include <mutex>
#include <queue>
#include <random>
#include <string>
#include <thread>
#include <vector>
#include <memory>
#include "KissHub.h"
#include "ConfigRpc.h"
#include "OtaSender.h"
#include "RadioSettings.h"
#include "VirtualRadio.h"
#include "NameFile.h"
#include "VirtualNode.h"

// ---- Arduino shim implementations

// Steady clock reading taken when the program starts; millis() counts from it.
static const auto t0 = std::chrono::steady_clock::now();
// Milliseconds since the program started (Arduino shim).
unsigned long millis() {
  return (unsigned long)std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
}
// Sleeps (Arduino shim).
void delay(unsigned long ms) { portable::sleepMs(ms); }
static std::mt19937 g_rng{std::random_device{}()};
// A number from min_v up to but not including max_v (Arduino shim, not for secrets).
long random(long min_v, long max_v) { return max_v <= min_v ? min_v : min_v + (long)(g_rng() % (unsigned long)(max_v - min_v)); }
// A number from 0 up to but not including max_v.
long random(long max_v) { return random(0, max_v); }
// Seeds the shim's number generator.
void randomSeed(unsigned long seed) { g_rng.seed(seed); }
ConsoleSerial Serial;

// ---- console input on a background thread

// Guards g_lines, which the console input thread fills and the main loop empties.
static std::mutex g_mx;
static std::queue<std::string> g_lines;

// Prints the console commands.
static void help() {
  printf(
    "Gateway commands:\n"
    "   nodes                  list virtual nodes\n"
    "   use <name|#>           select active node\n"
    "   stats                  modem RX/TX counters\n"
    "   quit\n"
    "Node commands (active node):\n"
    "   advert | advert flood  send self advert (zero hop / flood)\n"
    "   list {n}               contacts\n"
    "   to <name prefix>       select recipient\n"
    "   send <text>            direct message to recipient\n"
    "   public <text>          message on Public channel\n"
    "   card | import <card>   share/import meshcore:// biz card\n"
    "   reset path\n"
    "   set {name|lat|lon|af} <value>\n"
    "   scan {sek}             aktiv scanning efter repeatere (default 10 s)\n"
    "   heard                  passiv liste over noder hørt via adverts\n"
    "   whoami\n");
}

// True for a person's address: 32 lower case hex digits.
static bool personAddress(const std::string& address) {
  return address.size() == 32 && std::all_of(address.begin(), address.end(), [](char ch) {
    return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f');
  });
}

// Writes the node's public key to public-key.txt through a temporary file; false on failure.
static bool publishPublicKey(const std::filesystem::path& folder, const VirtualNode& node) {
  const auto target = folder / "public-key.txt";
  const auto temporary = folder / ("public-key.new." + std::to_string(portable::processId()));
  constexpr char hexDigits[] = "0123456789abcdef";
  std::ofstream output(temporary, std::ios::binary);
  for (size_t index = 0; index < PUB_KEY_SIZE; ++index) {
    const auto byte = node.publicKey()[index];
    output.put(hexDigits[byte >> 4]);
    output.put(hexDigits[byte & 15]);
  }
  output.close();
  std::error_code renameError;
  if (output) {
    std::filesystem::rename(temporary, target, renameError);
    if (!renameError) return true;
  }
  std::error_code ignored;
  std::filesystem::remove(temporary, ignored);
  return false;
}

// The gateway this worker serves (--gateway, g1 by default). Several gateways share one data folder, so
// every file of the gateway carries its id, and the worker takes only the people placed on its gateway.
static std::string g_gateway = "g1";
// File with this gateway's radio settings.
static std::string radioFileName() { return "gateway-" + g_gateway + "-radio.txt"; }
// File with a command for this gateway.
static std::string commandFileName() { return "gateway-" + g_gateway + "-command.txt"; }
// File with this gateway's radio-time statistics.
static std::string statsFileName() { return "radio-stats-" + g_gateway + ".json"; }

// A person is on the gateway named in gateway.txt in their folder; without the file, on g1.
static bool onThisGateway(const std::filesystem::path& personFolder) {
  std::ifstream input(personFolder / "gateway.txt", std::ios::binary);
  std::string id((std::istreambuf_iterator<char>(input)), std::istreambuf_iterator<char>());
  while (!id.empty() && (id.back() == '\n' || id.back() == '\r' || id.back() == ' ')) id.pop_back();
  if (id.empty()) id = "g1";
  return id == g_gateway;
}

// The radio-time statistics for the backbone: radio-stats-<gateway>.json in the data folder, replaced
// atomically every couple of seconds. The server reads it for the dashboard.
static void writeRadioStats(const std::filesystem::path& folder, KissHub& hub) {
  const uint64_t now = (uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
                           std::chrono::steady_clock::now().time_since_epoch()).count();
  const std::string json = hub.use.toJson(now, (uint64_t)std::time(nullptr), hub.rx_count, 10.0, hub.modemJson(now));
  const auto target = folder / statsFileName();
  const auto temporary = folder / ("radio-stats.new." + std::to_string(portable::processId()));
  std::ofstream output(temporary, std::ios::binary);
  output << json;
  output.close();
  std::error_code error;
  if (output) std::filesystem::rename(temporary, target, error);
  if (!output || error) std::filesystem::remove(temporary, error);
}

// Reads a whole file as bytes; an empty text when it cannot be opened.
static std::string readWhole(const std::filesystem::path& path) {
  std::ifstream input(path, std::ios::binary);
  return std::string((std::istreambuf_iterator<char>(input)), std::istreambuf_iterator<char>());
}

// Loads the saved radio settings into params; false when there is no file or it is not accepted.
static bool loadRadioFile(const std::filesystem::path& folder, LoRaParams& params) {
  std::error_code error;
  const auto file = folder / radioFileName();
  if (!std::filesystem::is_regular_file(file, error)) return false;
  return radiosettings::parse(readWhole(file), params);
}

// Settings and commands the backbone's dashboard leaves in the data folder:
//   gateway-<id>-radio.txt    radio settings, see RadioSettings.h; applied when the file changes them
//   gateway-<id>-command.txt  "reboot" restarts the radio modem; the file is removed whatever it says
static void checkGatewayFiles(const std::filesystem::path& folder, KissHub& hub, std::string& lastRadioFile) {
  std::error_code error;
  const auto radio = folder / radioFileName();
  if (std::filesystem::is_regular_file(radio, error)) {
    const std::string text = readWhole(radio);
    if (text != lastRadioFile) {
      lastRadioFile = text;
      LoRaParams wanted = hub.params();
      if (!radiosettings::parse(text, wanted)) {
        fprintf(stderr, "%s has settings the radio cannot use; they are ignored.\n", radioFileName().c_str());
      } else if (!radiosettings::same(wanted, hub.params())) {
        hub.applyRadio(wanted);
        printf("[gateway] radio settings applied: %.3f MHz, BW %.2f kHz, SF%d, CR4/%d, %d dBm\n", wanted.freq_hz / 1e6,
               wanted.bw_hz / 1e3, wanted.sf, wanted.cr, wanted.tx_power);
      }
    }
  }
  const auto command = folder / commandFileName();
  if (std::filesystem::is_regular_file(command, error)) {
    std::string text = readWhole(command);
    std::filesystem::remove(command, error);
    while (!text.empty() && (text.back() == '\n' || text.back() == '\r' || text.back() == ' ')) text.pop_back();
    if (text == "reboot") {
      puts("[gateway] restarting the radio modem");
      hub.rebootModem();
    } else {
      fprintf(stderr, "%s: unknown command \"%s\"\n", commandFileName().c_str(), text.c_str());
    }
  }
}

// Answers an "ensure" command with "Provisioned <person> <public key in hex>", for a new and for an existing node.
static void printProvisioned(const std::string& person, const VirtualNode& node) {
  printf("Provisioned %s ", person.c_str());
  for (size_t index = 0; index < PUB_KEY_SIZE; ++index) printf("%02x", node.publicKey()[index]);
  puts("");
}

// meshcore-host --selftest: the crypto a repeater login relies on, checked on this very build.
static int selfTest() {
  SystemRNG rng;
  mesh::LocalIdentity us(&rng), repeater(&rng);
  uint8_t ours[PUB_KEY_SIZE], theirs[PUB_KEY_SIZE];
  us.calcSharedSecret(ours, repeater.pub_key);
  repeater.calcSharedSecret(theirs, us.pub_key);
  const bool secret = memcmp(ours, theirs, PUB_KEY_SIZE) == 0;
  uint8_t plain[24] = {1, 2, 3, 4};
  memcpy(&plain[4], "sample-password", 15);   // a login: 4-byte time and up to 15 characters
  uint8_t sealed[128], opened[128] = {};
  const int sealedLength = mesh::Utils::encryptThenMAC(ours, sealed, plain, 19);
  const int openedLength = mesh::Utils::MACThenDecrypt(theirs, opened, sealed, sealedLength);
  const bool seal = openedLength >= 19 && memcmp(opened, plain, 19) == 0;
  uint8_t signature[SIGNATURE_SIZE];
  us.sign(signature, plain, 19);
  const bool signature_ok = mesh::Identity(us.pub_key).verify(signature, plain, 19);
  printf("shared secret agrees: %s\nsealed %d bytes, opened %d: %s\nsignature verifies: %s\n", secret ? "yes" : "NO", sealedLength,
         openedLength, seal ? "yes" : "NO", signature_ok ? "yes" : "NO");
  return secret && seal && signature_ok ? 0 : 1;
}

// Parses the arguments, opens the radio link and runs the worker loop: per person files (service mode) or console nodes, gateway management, statistics and commands.
int main(int argc, char** argv) {
#ifdef _WIN32
  SetConsoleOutputCP(CP_UTF8);
#endif
  setvbuf(stdout, nullptr, _IONBF, 0);

  std::string port = "COM9", tcp, data = "data";
  std::vector<std::string> names;
  bool verbose = false, service = false;
  LoRaParams lp;
  for (int i = 1; i < argc; i++) {
    std::string a = argv[i];
    auto next = [&]() { return i + 1 < argc ? std::string(argv[++i]) : std::string(); };
    if (a == "--port") port = next();
    else if (a == "--tcp") tcp = next();
    else if (a == "--node") names.push_back(next());
    else if (a == "--data") data = next();
    else if (a == "--freq") lp.freq_hz = (uint32_t)(std::stod(next()) * 1e6 + 0.5);
    else if (a == "--bw") lp.bw_hz = (uint32_t)(std::stod(next()) * 1e3 + 0.5);
    else if (a == "--sf") lp.sf = (uint8_t)std::stoi(next());
    else if (a == "--cr") lp.cr = (uint8_t)std::stoi(next());
    else if (a == "--power") lp.tx_power = (int8_t)std::stoi(next());
    else if (a == "--verbose") verbose = true;
    else if (a == "--selftest") return selfTest();
    else if (a == "--service") service = true;
    else if (a == "--gateway") g_gateway = next();
    else { printf("unknown arg %s\n", a.c_str()); return 1; }
  }
  if (service && (tcp.empty() || !names.empty())) {
    fputs("Service mode requires --tcp and uses person addresses instead of --node.\n", stderr);
    return 1;
  }
  if (!service && names.empty()) names.push_back("PC-Node");

  if (service && loadRadioFile(data, lp)) printf("Radio settings loaded from %s.\n", radioFileName().c_str());
  KissHub hub;
  // MAARSE_WORKER_VERBOSE=1 in the service environment logs every frame to and from the modem.
  hub.verbose = verbose || std::getenv("MAARSE_WORKER_VERBOSE") != nullptr;
  if (!(tcp.empty() ? hub.open(port, lp) : hub.openTcp(tcp, lp))) return 1;

  // Managing a hybrid gateway from the dashboard (settings, status, command line): ConfigRpc.h.
  const auto nowMs = [] {
    return (uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
  };
  const auto unixNow = [] { return (uint64_t)std::time(nullptr); };
  std::unique_ptr<cfg::Client> configClient;
  std::unique_ptr<cfg::Manager> configManager;
  std::unique_ptr<otax::Sender> otaSender;  // firmware update of the gateway over the tunnel (OtaSender.h)
  if (service) {
    configClient = std::make_unique<cfg::Client>([&hub](const std::vector<uint8_t>& payload) { hub.sendControl(payload); });
    configManager = std::make_unique<cfg::Manager>(*configClient, data, g_gateway);
    otaSender = std::make_unique<otax::Sender>([&hub](const std::vector<uint8_t>& payload) { hub.sendControl(payload); },
                                               std::filesystem::path(data) / ("gateway-" + g_gateway + "-ota.json"));
    configManager->setOtaHandler([&](const std::string& op, const std::string& body, bool link, uint64_t now, uint64_t unixNow) {
      return otax::handleRpc(*otaSender, op, body, link, now, unixNow);
    });
    hub.onControl = [&](const uint8_t* bytes, size_t length) {
      if (length > 0 && bytes[0] >= 0x10 && bytes[0] <= 0x1F) otaSender->feed(bytes, length, nowMs(), unixNow());
      else configClient->feed(bytes, length, nowMs());
    };
    hub.onLink = [&](bool up) {
      otaSender->onLink(up, nowMs(), unixNow());
      if (up) configManager->onConnected(nowMs(), unixNow());
      else configManager->onLost(nowMs(), unixNow());
    };
    configManager->onConnected(nowMs(), unixNow());
  }

  SystemRNG rng;
  SystemRTC rtc;
  std::vector<std::unique_ptr<VirtualRadio>> radios;
  std::vector<std::unique_ptr<VirtualNode>> nodes;
  std::map<std::string, size_t> people;
  std::filesystem::create_directories(data);
  const auto addNode = [&](const std::string& folder, const std::string& name) {
    auto radio = std::make_unique<VirtualRadio>(hub);
    auto node = std::make_unique<VirtualNode>(*radio, rng, rtc);
    if (!node->begin((std::filesystem::path(data) / folder).string(), name.c_str(), service)) return false;
    hub.attach(radio.get());
    hub.label(radio.get(), folder);
    radios.push_back(std::move(radio));
    nodes.push_back(std::move(node));
    return true;
  };
  if (service) {
    for (const auto& entry : std::filesystem::directory_iterator(data)) {
      const auto person = entry.path().filename().string();
      if (personAddress(person) && entry.is_directory() && std::filesystem::exists(entry.path() / "identity") &&
          onThisGateway(entry.path())) {
        if (!addNode(person, "MeshCore-" + person.substr(0, 8))) {
          fprintf(stderr, "Cannot load MeshCore identity for %s\n", person.c_str());
          return 1;
        }
        people.emplace(person, nodes.size() - 1);
      }
    }
    puts("MeshCore worker ready.");
  } else {
    for (const auto& name : names) {
      if (!addNode(name, name)) {
        fprintf(stderr, "Cannot load or save node %s\n", name.c_str());
        return 1;
      }
      nodes.back()->showWelcome();
    }
  }
  size_t active = 0;
  if (!service) printf("Active node: %s   (type 'help')\n", nodes[active]->name());

  std::thread([service] {
    std::string line;
    while (std::getline(std::cin, line)) {
      if (!line.empty() && line.back() == '\r') line.pop_back();
      if (line.rfind("\xEF\xBB\xBF", 0) == 0) line.erase(0, 3);  // strip UTF-8 BOM (PowerShell pipes)
      std::lock_guard<std::mutex> l(g_mx);
      g_lines.push(line);
    }
    // Under a service manager (systemd) stdin is closed from the start: a service
    // keeps running. Interactively, the end of the input ends the program.
    if (service) return;
    std::lock_guard<std::mutex> l(g_mx);
    g_lines.push("quit");
  }).detach();

  auto nextProvisionCheck = std::chrono::steady_clock::now();
  auto nextStatsWrite = std::chrono::steady_clock::now();
  auto nextFileCheck = std::chrono::steady_clock::now();
  std::string lastRadioFile = service ? readWhole(std::filesystem::path(data) / radioFileName()) : std::string();
  for (;;) {
    if (service && std::chrono::steady_clock::now() >= nextProvisionCheck) {
      nextProvisionCheck += std::chrono::milliseconds(250);
      std::error_code error;
      for (std::filesystem::directory_iterator entry(data, error), end; !error && entry != end; entry.increment(error)) {
        const auto folder = entry->path();
        const auto person = folder.filename().string();
        const auto request = folder / "provision";
        std::error_code itemError;
        if (!personAddress(person) || !entry->is_directory(itemError)) continue;
        auto existing = people.find(person);
        if (existing == people.end()) {
          if (!std::filesystem::is_regular_file(request, itemError)) continue;
          if (!onThisGateway(folder)) continue;
          if (!addNode(person, "MeshCore-" + person.substr(0, 8))) continue;
          existing = people.emplace(person, nodes.size() - 1).first;
        }
        auto& node = *nodes[existing->second];
        node.reloadChannels();
        node.reloadRadio();
        node.reloadScopes();
        const auto incoming = folder / "import.txt";
        if (std::filesystem::is_regular_file(incoming, itemError)) {
          std::ifstream input(incoming, std::ios::binary);
          const std::string wanted((std::istreambuf_iterator<char>(input)), std::istreambuf_iterator<char>());
          input.close();
          std::filesystem::remove(incoming, itemError);   // it holds a private key
          unsigned added = 0;
          const auto error = node.importIdentity(wanted, [&](const uint8_t* key) {
            for (const auto& other : nodes) {
              if (other.get() != &node && memcmp(other->publicKey(), key, PUB_KEY_SIZE) == 0) return true;
            }
            return false;
          }, added);
          std::string answer = "error " + error;
          if (error.empty() && publishPublicKey(folder, node)) {
            char hex[PUB_KEY_SIZE * 2 + 1];
            for (size_t i = 0; i < PUB_KEY_SIZE; ++i) snprintf(hex + i * 2, 3, "%02x", node.publicKey()[i]);
            answer = std::string("ok ") + hex + " " + std::to_string(added);
          } else if (error.empty()) {
            answer = "error The new public key could not be saved.";
          }
          std::ofstream(folder / "import-result.txt", std::ios::binary) << answer << "\n";
        }
        const auto admin = folder / "repeater-job.txt";
        if (std::filesystem::is_regular_file(admin, itemError)) {
          std::ifstream input(admin, std::ios::binary);
          std::string operation, key, value;
          std::getline(input, operation);
          std::getline(input, key);
          std::getline(input, value);
          input.close();
          if (std::filesystem::remove(admin, itemError) && operation == "repeater-request") {
            node.repeaterData(key, value);
          } else if (operation == "repeater-login" || operation == "repeater-command") {
            if (value.size() <= 60) node.repeaterRequest(operation == "repeater-login", key, value.c_str());
          }
        }
        const auto channel = folder / "channel-send.txt";
        if (std::filesystem::is_regular_file(channel, itemError)) {
          std::ifstream input(channel, std::ios::binary);
          std::string name, text;
          std::getline(input, name);
          std::getline(input, text);
          input.close();
          if (!name.empty() && !text.empty()) node.sendNamedChannel(name, text.c_str());
          std::filesystem::remove(channel, itemError);
        }
        if (std::filesystem::is_regular_file(request, itemError) && publishPublicKey(folder, node)) {
          std::filesystem::remove(request, itemError);
        }
        // The person's Maarse name becomes the node's name: name.txt holds it as plain text.
        const auto wanted = takeNameFile(folder / "name.txt");
        if (!wanted.empty()) node.renameTo(wanted.c_str());
        if (std::filesystem::remove(folder / "announce", itemError)) node.sendSelfAdvert(false);        // zero hop: only direct neighbours hear it
        if (std::filesystem::remove(folder / "announce-flood", itemError)) node.sendSelfAdvert(true);   // flood: repeaters pass it on
        if (std::filesystem::is_regular_file(folder / "scan", itemError)) node.startServiceScan();
        const auto send = folder / "public-send.txt";
        if (std::filesystem::is_regular_file(send, itemError)) {
          std::ifstream input(send, std::ios::binary);
          char text[91]{};
          input.read(text, sizeof(text));
          const auto length = input.gcount();
          input.close();
          if (length > 0 && length <= 90 && node.sendPublic(text)) std::filesystem::remove(send, itemError);
        }
        const auto direct = folder / "direct-send.txt";
        if (std::filesystem::is_regular_file(direct, itemError)) {
          std::ifstream input(direct, std::ios::binary);
          char record[125]{};
          input.read(record, sizeof(record));
          const auto length = input.gcount();
          input.close();
          if (length > 64 && length < sizeof(record)) node.sendDirect(std::string(record, 64), record + 64);
          std::filesystem::remove(direct, itemError);
        }
      }
    }
    hub.loop();
    for (auto& n : nodes) n->loop();
    if (configManager) configManager->tick(nowMs(), unixNow(), hub.modem.have_version);
    if (otaSender) otaSender->tick(nowMs(), unixNow());
    if (service && std::chrono::steady_clock::now() >= nextFileCheck) {
      nextFileCheck += std::chrono::seconds(2);
      checkGatewayFiles(data, hub, lastRadioFile);
    }
    if (service && std::chrono::steady_clock::now() >= nextStatsWrite) {
      nextStatsWrite += std::chrono::seconds(2);
      writeRadioStats(data, hub);
    }

    std::string cmd; bool have = false;
    {
      std::lock_guard<std::mutex> l(g_mx);
      if (!g_lines.empty()) { cmd = g_lines.front(); g_lines.pop(); have = true; }
    }
    if (have && !cmd.empty()) {
      if (cmd == "quit" || cmd == "exit") break;
      else if (service) {
        const auto space = cmd.find(' ');
        const auto operation = cmd.substr(0, space);
        const auto personEnd = space == std::string::npos ? space : cmd.find(' ', space + 1);
        const auto person = space == std::string::npos ? "" : cmd.substr(space + 1, personEnd - space - 1);
        if (!personAddress(person)) {
          fputs("Invalid MeshCore person address.\n", stderr);
          continue;
        }
        auto existing = people.find(person);
        if (operation == "ensure" && personEnd == std::string::npos) {
          if (existing == people.end()) {
            if (!addNode(person, "MeshCore-" + person.substr(0, 8))) {
              fprintf(stderr, "Cannot provision MeshCore identity for %s\n", person.c_str());
              continue;
            }
            existing = people.emplace(person, nodes.size() - 1).first;
          }
          printProvisioned(person, *nodes[existing->second]);
        } else if (operation == "node" && personEnd != std::string::npos && existing != people.end()) {
          nodes[existing->second]->handleCommand(cmd.c_str() + personEnd + 1);
        } else {
          fputs("Unsupported MeshCore worker command.\n", stderr);
        }
      } else if (cmd == "help") help();
      else if (cmd == "nodes") {
        for (size_t i = 0; i < nodes.size(); i++) printf(" %c %zu: %s\n", i == active ? '*' : ' ', i, nodes[i]->name());
      } else if (cmd.rfind("use ", 0) == 0) {
        std::string w = cmd.substr(4);
        for (size_t i = 0; i < nodes.size(); i++)
          if (w == nodes[i]->name() || w == std::to_string(i)) active = i;
        printf("Active node: %s\n", nodes[active]->name());
      } else if (cmd == "stats") {
        printf("modem: rx=%u tx=%u tx_fail=%u\n", hub.rx_count, hub.tx_count, hub.tx_fail);
        fputs(hub.use.toJson((uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
                  std::chrono::steady_clock::now().time_since_epoch()).count(), (uint64_t)std::time(nullptr), hub.rx_count).c_str(), stdout);
      } else {
        nodes[active]->handleCommand(cmd.c_str());
      }
    }
    portable::sleepMs(2);
  }
  hub.close();
  return 0;
}
