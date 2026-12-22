// Two web clients in a real browser (headless Edge/Chrome, phone-sized), each on
// its own maarse-host, play both games by pressing the buttons a person would.
//
//   cargo build -p maarse-host
//   node tools/games_browser_test.mjs target/debug/maarse-host[.exe] [folder for screenshots]
//
// Requires Node 22+ (WebSocket). Uses ports 857x/4570/9397 on 127.0.0.1.
import { spawn } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const host = process.argv[2], shots = process.argv[3];
if (!host) { console.error("Usage: node tools/games_browser_test.mjs <path to maarse-host> [screenshot folder]"); process.exit(2); }
const browser = [process.env.BROWSER, "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe", "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
  "/usr/bin/chromium", "/usr/bin/chromium-browser", "/usr/bin/google-chrome", "/usr/bin/microsoft-edge"].filter(Boolean).find((b) => existsSync(b));
if (!browser) { console.log("SKIPPED: no Edge/Chrome/Chromium found (set BROWSER=<path>)"); process.exit(0); }
if (shots) mkdirSync(shots, { recursive: true });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const tmp = mkdtempSync(join(tmpdir(), "maarse-games-ui-"));
const procs = [];
let failed = false;
const ok = (m) => console.log("  OK  " + m);
const start = (name, args) => { const p = spawn(host, ["--no-browser", "--no-observe", "--data", join(tmp, name), ...args], { stdio: "ignore" }); procs.push(p); return p; };

async function open(port) {
  const made = await (await fetch(`http://127.0.0.1:9397/json/new?about:blank`, { method: "PUT" })).json();
  const ws = new WebSocket(made.webSocketDebuggerUrl);
  await new Promise((r, j) => { ws.onopen = r; ws.onerror = j; });
  let id = 0;
  const waiting = new Map(), errors = [];
  ws.onmessage = (e) => {
    const m = JSON.parse(e.data);
    if (m.id && waiting.has(m.id)) { waiting.get(m.id)(m); waiting.delete(m.id); }
    if (m.method === "Runtime.exceptionThrown") errors.push(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text);
  };
  const cdp = (method, params = {}) => new Promise((r) => { const i = ++id; waiting.set(i, r); ws.send(JSON.stringify({ id: i, method, params })); });
  const ev = async (expr) => (await cdp("Runtime.evaluate", { expression: expr, awaitPromise: true, returnByValue: true })).result?.result?.value;
  const until = async (expr, what, secs = 20) => {
    for (let i = 0; i < secs * 5; i++) { const v = await ev(expr); if (v) return v; await sleep(200); }
    throw new Error(`port ${port}: waited in vain for ${what}: ` + await ev("document.querySelector('.dlg')?.innerText || document.body.innerText.slice(0, 600)"));
  };
  await cdp("Runtime.enable");
  await cdp("Page.enable");
  const wide = !!process.env.GAMES_WIDE;
  await cdp("Emulation.setDeviceMetricsOverride", wide ? { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false } : { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
  if (process.env.GAMES_LIGHT) await cdp("Emulation.setEmulatedMedia", { features: [{ name: "prefers-color-scheme", value: "light" }] });
  const load = async () => {
    await cdp("Page.navigate", { url: `http://127.0.0.1:${port}/` });
    await sleep(1200);
    await until("transport && state.me && gm.ready", "the connection");
  };
  const shot = async (name) => {
    if (!shots) return;
    await sleep(300);
    await cdp("Page.bringToFront");
    const r = await cdp("Page.captureScreenshot", { format: "png" });
    writeFileSync(join(shots, name + ".png"), Buffer.from(r.result.data, "base64"));
  };
  // Presses the newest visible button with exactly this text, once it is there.
  const click = async (text) => until(`(() => { const b = [...document.querySelectorAll("button")].filter(b => b.textContent.trim() === ${JSON.stringify(text)} && b.getClientRects().length && !b.disabled).pop(); b?.click(); return !!b; })()`, `the button "${text}"`);
  const closeDialogs = () => ev(`document.querySelectorAll(".scrim:not([hidden])").forEach(s => { if (s.querySelector(".dlg")) s.remove(); })`);
  // "Play a game" is in the More menu of the conversation (the three dots), next to Contact and Safety number.
  const playMenu = async () => { await ev(`[...document.querySelectorAll('button[aria-label="More"]')].find(b => !b.closest(".gm-bar") && b.getClientRects().length).click()`); await until(`[...document.querySelectorAll("#ctx .ci")].some(c => c.textContent.trim() === "Play a game")`, "the Play a game entry"); await ev(`[...document.querySelectorAll("#ctx .ci")].find(c => c.textContent.trim() === "Play a game").click()`); };
  return { ev, until, load, shot, click, closeDialogs, playMenu, errors, cdp };
}

try {
  start("a", ["--http", "127.0.0.1:8571", "--listen", "127.0.0.1:4570"]);
  await sleep(800);
  start("b", ["--http", "127.0.0.1:8572", "--listen", "off", "--peer", "127.0.0.1:4570"]);
  await sleep(1500);
  procs.push(spawn(browser, ["--headless=new", "--remote-debugging-port=9397", `--user-data-dir=${join(tmp, "browser")}`, "--no-first-run", "--disable-renderer-backgrounding", "--disable-background-timer-throttling", "--disable-backgrounding-occluded-windows", "about:blank"], { stdio: "ignore" }));
  for (let i = 0; i < 40; i++) { await sleep(300); try { await fetch("http://127.0.0.1:9397/json"); break; } catch {} }

  const a = await open(8571), b = await open(8572);
  await a.load(); await b.load();
  const A = await a.ev("state.me"), B = await b.ev("state.me");
  for (const [p, other, name] of [[a, B, "Bo"], [b, A, "Anna"]]) {
    await p.ev(`I18N.setLanguage("en"); transport.send(Cmd.setName(${JSON.stringify(name === "Bo" ? "Anna" : "Bo")})); transport.send(Cmd.announce())`);
  }
  await sleep(1500);
  const chat = async (p, peer) => {
    await p.ev(`fsClose()`);
    await p.closeDialogs();
    await p.ev(`(() => { if (!state.contacts.has("${peer}")) state.contacts.set("${peer}", { heard: true }); state.active = "dm:${peer}"; state.unread.delete(state.active); markTab("chats"); setView("chat"); mobileSide(false); renderSide(); renderChat(); })()`);
  };
  await chat(a, B); await chat(b, A);
  // The game shortcut in the message field (as on the phone): shown in a chat with a person while nothing is typed.
  await a.until(`!document.getElementById("btn-game").hidden`, "the game button in the message field");
  await a.ev(`(() => { const t = document.getElementById("text"); t.value = "hi"; t.dispatchEvent(new Event("input")); })()`);
  if (await a.ev(`!document.getElementById("btn-game").hidden`)) throw new Error("the game button stays while a message is typed");
  await a.ev(`(() => { const t = document.getElementById("text"); t.value = ""; t.dispatchEvent(new Event("input")); })()`);
  await a.ev(`document.getElementById("btn-game").click()`);
  await a.until(`document.querySelector(".gm-pick .gm-list > button")`, "the list of games from the shortcut");
  await a.closeDialogs();
  ok("the game button in the message field opens the list of games and hides while typing");
  const status = (p, game) => p.ev(`gm.games.find(g => g.game === "${game}")?.status`);
  const wait = (p, game, want) => p.until(`gm.games.find(g => g.game === "${game}")?.status === "${want}"`, `${game} ${want}`);
  // Give up is in the More menu of the game's top bar; the second click confirms.
  const giveUp = async (p) => { await p.ev(`document.querySelector('.gm-bar button[aria-label="More"]').click()`); await p.click("Give up"); await p.click("Give up"); };
  // Drags an element to a point with pointer events (what a mouse or a finger sends); returns what the ghost looked like mid-drag.
  const dragTo = (p, srcExpr, tx, ty, kind = "mouse") => p.ev(`(async () => {
    const src = ${srcExpr}; const r = src.getBoundingClientRect(), sx = r.left + r.width / 2, sy = r.top + r.height / 2, ty = ${ty} + (${JSON.stringify(kind)} === "mouse" ? 0 : gmLift(document.querySelector(".gm-words"), 13, 0));
    const fire = (t, x, y, tg) => tg.dispatchEvent(new PointerEvent(t, { bubbles: true, cancelable: true, pointerId: 7, isPrimary: true, pointerType: ${JSON.stringify(kind)}, button: 0, clientX: x, clientY: y }));
    fire("pointerdown", sx, sy, src);
    let mid = null;
    for (let i = 1; i <= 6; i++) { fire("pointermove", sx + (${tx} - sx) * i / 6, sy + (ty - sy) * i / 6, window); if (i === 5) mid = { ghost: !!document.querySelector(".gm-ghost"), drop: document.querySelectorAll(".gm-game .drop").length }; }
    fire("pointerup", ${tx}, ty, window);
    await new Promise(r => setTimeout(r, 500));
    return mid;
  })()`);
  // Chess and backgammon: pick up a piece or checker (pointer events, a finger so the lift counts), move it to the
  // first lit target, take a picture while it is held, then let go. Returns what the board looked like mid-drag.
  const dragPiece = async (p, srcExpr, targetSel, shotName) => {
    const mid = await p.ev(`(async () => { try {
      const src = ${srcExpr}; const r = src.getBoundingClientRect(), sx = r.left + r.width / 2, sy = r.top + r.height / 2;
      const fire = (t, x, y, tg) => tg.dispatchEvent(new PointerEvent(t, { bubbles: true, cancelable: true, pointerId: 9, isPrimary: true, pointerType: "touch", button: 0, clientX: x, clientY: y }));
      fire("pointerdown", sx, sy, src);
      fire("pointermove", sx + 12, sy - 12, window);
      const tg = document.querySelector(${JSON.stringify(targetSel)}); if (!tg) return { error: "no lit target" };
      const t = tg.getBoundingClientRect(), tx = t.left + t.width / 2, ty = t.top + t.height / 2 + gmLift(document.querySelector(".gm-chess"), 8, 0);
      for (let i = 1; i <= 6; i++) fire("pointermove", sx + (tx - sx) * i / 6, sy + (ty - sy) * i / 6, window);
      window.__drag = { tx, ty };
      return { ghost: !!document.querySelector(".gm-ghost"), drop: document.querySelectorAll(".gm-game .drop").length, lit: document.querySelectorAll(".gm-game .lit").length };
    } catch (e) { return { error: String(e) }; } })()`);
    if (shotName) await p.shot(shotName);
    await p.ev(`(async () => { window.dispatchEvent(new PointerEvent("pointerup", { bubbles: true, pointerId: 9, isPrimary: true, pointerType: "touch", button: 0, clientX: window.__drag.tx, clientY: window.__drag.ty })); await new Promise(r => setTimeout(r, 600)); })()`);
    return mid;
  };
  const cellXY = (pos) => `(() => { const r = document.querySelector('.gm-words button[data-pos="${pos}"]').getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; })()`;
  // The order of the list is not fixed, so a game is opened by kind once there is more than one.
  const open1 = async (p, game) => { await p.until(`document.querySelector("#gm-strip .gm-line")`, "the game above the messages"); await p.until(`gm.games.some(g => ${game ? `g.game === "${game}"` : "true"})`, "the " + (game || "") + " game"); await p.ev(`gmOpen(gm.games.find(g => ${game ? `g.game === "${game}"` : "true"}))`); };

  const challenge = async (p, name, listOpen) => {
    if (!listOpen) await p.playMenu();
    await p.until(`document.querySelector(".gm-pick .gm-list > button")`, "the list of games");
    await p.ev(`[...document.querySelectorAll(".gm-pick .gm-list > button")].find(o => o.querySelector(".tx b").textContent === ${JSON.stringify(name)}).click()`);
    // Tilewords asks for the language in a second step. The first language is Danish, but the words below are English:
    // choose English, or a rack with no Danish word from the list fails the game at random.
    if (name === "Tilewords") { await p.click("English"); await p.click("Challenge"); }
  };

  // Four in a row.
  await a.playMenu();
  await a.until(`document.querySelector(".gm-pick .gm-list > button")`, "the list of games");
  await a.shot("1-pick");
  await challenge(a, "Four in a row", true);
  await wait(a, "four", "offered");
  await a.shot("2-offered");
  await wait(b, "four", "invited");
  await b.shot("3-invitation-in-chat");
  await open1(b);
  await b.shot("4-invited");
  const column = async (p, c) => {
    await p.until(`(() => { const x = document.querySelectorAll(".gm-four button")[${c}]; return x && !x.disabled; })()`, "my turn");
    await p.ev(`document.querySelectorAll(".gm-four button")[${c}].click()`);
  };
  await column(b, 3);
  await wait(a, "four", "your_turn");
  await a.closeDialogs(); await open1(a);
  await column(a, 4);
  for (const [x, y] of [[3, 4], [3, 4]]) { await column(b, x); await column(a, y); }
  await wait(b, "four", "your_turn");
  await b.shot("5-your-turn");
  await column(b, 3);
  await wait(b, "four", "won");
  await wait(a, "four", "lost");
  await b.shot("6-won");
  await a.shot("7-lost");
  ok("Four in a row played with the buttons: won and lost");

  // The games survive a reload of the page.
  await a.load();
  if (await status(a, "four") !== "lost") throw new Error("the game was gone after a reload");
  ok("the games are still there after a reload");

  // Rock, paper, scissors.
  await chat(a, B); await chat(b, A);
  await a.playMenu();
  await a.until(`document.querySelector(".gm-pick .gm-list > button")`, "the list of games");
  await a.ev(`[...document.querySelectorAll(".gm-pick .gm-list > button")].find(o => o.querySelector(".tx b").textContent === "Rock, paper, scissors").click()`);
  await a.click("Rock");
  await wait(b, "rps", "invited");
  await open1(b);
  await b.shot("8-rps-invited");
  for (let round = 0; round < 3; round++) {
    await wait(b, "rps", round === 0 ? "invited" : "your_turn");
    await b.click("Paper");
    if (round < 2) {
      await wait(a, "rps", "your_turn");
      await a.closeDialogs(); await open1(a);
      if (round === 1) await a.shot("9-rps-challenger-turn");
      await a.click("Rock");
    }
    if (round === 0) { await wait(b, "rps", "your_turn"); await b.shot("10-rps-round-2"); }
  }
  await wait(b, "rps", "won");
  await wait(a, "rps", "lost");
  await b.shot("11-rps-won");
  ok("Rock, paper, scissors played with the buttons, best of five");

  // The chat shows the readable lines only, and Danish works.
  await a.closeDialogs(); await b.closeDialogs();
  await b.ev(`I18N.setLanguage("da")`);
  await chat(b, A);
  await sleep(800);
  if (await b.ev(`document.getElementById("messages").innerText.includes("[mg1:")`)) throw new Error("the game's bytes are shown in the chat");
  if (!await b.ev(`document.getElementById("messages").innerText.includes("spillede i")`)) throw new Error("the game lines are not in Danish");
  await b.shot("12-chat-danish");
  await open1(b);
  await b.shot("13-game-danish");
  ok("the chat shows readable lines, in Danish too");
  // Chess: fool's mate by tapping squares. Bo (challenged) has white.
  await b.ev(`I18N.setLanguage("en")`);
  await a.closeDialogs(); await b.closeDialogs();
  await chat(a, B); await chat(b, A);
  const tap = (p, sq) => p.until(`(() => { const x = document.querySelector('.gm-chess [data-sq="${sq}"]'); if (!x || x.disabled) return false; x.click(); return true; })()`, `square ${sq}`);
  const send = async (p) => { await p.click("Send move"); };
  const chessMove = async (p, from, to) => { await tap(p, from); await tap(p, to); await send(p); };
  const turnOf = (p, game) => wait(p, game, "your_turn");
  await challenge(a, "Chess");
  await wait(b, "chess", "invited");
  await a.closeDialogs(); await a.ev(`fsClose()`);
  await b.closeDialogs(); await open1(b, "chess");
  await b.shot("14-chess-invited");
  // White drags the f-pawn to f3 (a finger: the lifted piece sits above it); the target squares light up while it is held.
  const midChess = await dragPiece(b, `document.querySelector('.gm-chess [data-sq="f2"]')`, '.gm-chess [data-sq="f3"].lit', "14a-chess-dragged");
  if (!midChess.ghost || midChess.drop !== 1 || midChess.lits < 2) throw new Error("chess drag: no lifted piece, no lit square or no lit targets: " + JSON.stringify(midChess));
  await b.until(`[...document.querySelectorAll("button")].some(x => x.textContent.trim() === "Send move")`, "Send move after the dragged piece");
  await send(b);
  ok("Chess drag: the piece is lifted, the target squares light up, dropping on f3 makes the move");
  await b.shot("15-chess-moved");
  await turnOf(a, "chess");
  await a.closeDialogs(); await open1(a, "chess");
  await a.shot("16-chess-black");
  // Black may not move a piece that cannot move: only its own pieces light up.
  if (await a.ev(`document.querySelectorAll('.gm-chess button:not(:disabled)').length`) !== 10) throw new Error("black should have 10 pieces to tap (8 pawns, 2 knights)");
  await chessMove(a, "e7", "e5");
  await turnOf(b, "chess");
  await b.closeDialogs(); await open1(b, "chess");
  await chessMove(b, "g2", "g4");
  await turnOf(a, "chess");
  await a.closeDialogs(); await open1(a, "chess");
  await chessMove(a, "d8", "h4");
  await wait(a, "chess", "won");
  await wait(b, "chess", "lost");
  if (!await b.ev(`gm.box.innerText.includes("Checkmate")`)) throw new Error("no checkmate text for the loser");
  await b.shot("17-chess-mate");
  ok("Chess played by tapping squares: checkmate, won and lost");

  // Backgammon: a few turns, always taking the first move the board offers.
  await a.closeDialogs(); await b.closeDialogs();
  await chat(a, B); await chat(b, A);
  await challenge(a, "Backgammon");
  await wait(b, "backgammon", "invited");
  await b.closeDialogs(); await open1(b, "backgammon");
  await b.shot("18-backgammon-invited");
  await b.click("Accept");
  await a.closeDialogs(); await a.ev(`fsClose()`);
  const bgTurn = async (p, last) => {
    await turnOf(p, "backgammon");
    await p.closeDialogs(); await open1(p, "backgammon");
    await p.until(`document.querySelector(".gm-bg")`, "the board");
    let dragged = false;
    for (let guard = 0; guard < 8; guard++) {
      const state = await p.until(`(() => { const c = document.querySelector('.gm-bg .gm-pt.can'); if (c) return "step"; return [...document.querySelectorAll("button")].some(x => x.textContent.trim() === "Send move") ? "send" : false; })()`, "a step or Send move");
      if (state === "send") break;
      if (last === "19-backgammon-turn" && guard === 0) {
        // The first step of the first turn is dragged: the checker is lifted, the points it can reach light up.
        const mid = await dragPiece(p, `document.querySelector('.gm-bg .gm-pt.can')`, ".gm-bg .gm-pt.lit, .gm-off.lit", "19a-backgammon-dragged");
        if (!mid.ghost || mid.drop !== 1 || mid.lits < 1) throw new Error("backgammon drag: " + JSON.stringify(mid));
        await p.until(`gm.ui.parts.length >= 1`, "the dragged checker moved");
        dragged = true;
        await sleep(400); continue;
      }
      await p.ev(`document.querySelector('.gm-bg .gm-pt.can').click()`);
      await p.until(`document.querySelector('.gm-bg .gm-pt.to') || document.querySelector('.gm-off button.to')`, "a place to go to");
      await p.ev(`(document.querySelector('.gm-bg .gm-pt.to') || document.querySelector('.gm-off button.to')).click()`);
      await sleep(400);
    }
    if (last) await p.shot(last);
    if (last === "19-backgammon-turn" && !dragged) throw new Error("the backgammon drag step did not run");
    await send(p);
  };
  await bgTurn(a, "19-backgammon-turn");
  await bgTurn(b, "20-backgammon-reply");
  await bgTurn(a);
  await bgTurn(b);
  ok("Backgammon played by tapping checkers and points: four turns with both sides' dice");
  await a.closeDialogs(); await a.ev(`fsClose()`);
  await open1(a, "backgammon"); await giveUp(a);
  await wait(a, "backgammon", "lost");
  await wait(b, "backgammon", "won");
  ok("Backgammon given up");
  const openWords = async (p) => { await p.until(`gm.games.some(g => g.game === "words")`, "the word game"); await p.ev(`gmOpen(gm.games.find(g => g.game === "words"))`); };
  // Tilewords: a word with tiles from our own rack, a pass, a swap, and giving up.
  await a.closeDialogs(); await b.closeDialogs();
  await chat(a, B); await chat(b, A);
  await challenge(a, "Tilewords");
  await wait(b, "words", "invited");
  await b.closeDialogs(); await openWords(b);
  await b.shot("21-words-invited");
  await b.click("Accept");
  await turnOf(a, "words");
  await a.closeDialogs(); await a.ev(`fsClose()`); await openWords(a);
  await a.until(`document.querySelector(".gm-words")`, "the word board");
  // The board must be really there, in a PC window as well as in the phone-sized one (it collapsed to 0x0 on a wide window).
  await a.cdp("Page.bringToFront"); // a background page gets no resize callbacks
  for (const [w, h, mobile] of [[1280, 800, false], process.env.GAMES_WIDE ? [1280, 800, false] : [390, 844, true]]) {
    await a.cdp("Emulation.setDeviceMetricsOverride", { width: w, height: h, deviceScaleFactor: mobile ? 2 : 1, mobile });
    await sleep(800);
    const size = await a.ev(`(() => { const g = document.querySelector(".gm-zoom .gm-words"), z = g.parentElement; const a = g.getBoundingClientRect(), b = z.getBoundingClientRect(), l = a.left - b.left, r = b.right - a.right; return { board: Math.min(g.offsetWidth, g.offsetHeight), view: z.clientHeight, left: Math.round(l), right: Math.round(r), placed: a.width <= b.width ? Math.abs(l - r) <= 2 : l <= 1 && r <= 1 }; })()`);
    if (!(size.board >= 300 && size.view >= 300 && size.placed)) { await a.shot("fail-words-layout"); throw new Error(`Tilewords board not shown, or off centre, at ${w}x${h}: ` + JSON.stringify(size)); }
  }
  ok("Tilewords board is shown at PC size (1280x800) and at the test's own size");
  const known = "AT AN AS IN IS IT NO ON OF OR OX SO TO HE EN ER ES RE WE HI TA EAT EAR SEA SET SIT ART ARE NOT ONE TOE TOO YES YET WET CAT DOG RAT HEN HIT FOX TAR ZOO THE STAR SEAT NOTE TONE ONES TARS HENS DOGS CATS".split(" ");
  const fitting = (rack) => known.filter((w) => { const r = [...rack]; return [...w].every((c) => { const i = r.indexOf(c); if (i < 0) return false; r.splice(i, 1); return true; }); }).sort((x, y) => y.length - x.length)[0];
  // The rack is random. With no word that fits, A swaps all seven tiles and B passes, then A looks again.
  // Scoreless turns in a row end the game after six, so only two such rounds are allowed (four scoreless turns).
  let rack, word;
  for (let attempt = 0; ; attempt++) {
    rack = await a.ev(`gm.games.find(g => g.game === "words").board.rack`);
    if (rack.length !== 7) throw new Error("expected seven tiles, got " + rack);
    word = fitting(rack);
    if (word) break;
    if (attempt >= 2) throw new Error("no word from the rack " + rack + " after two swaps");
    await a.click("Swap");
    await a.ev(`[...document.querySelectorAll(".gm-rack button")].forEach(b => b.click())`);
    await a.click("Swap 7 tiles");
    await turnOf(b, "words");
    await b.closeDialogs(); await openWords(b);
    await b.click("Pass"); await b.click("Pass");
    await turnOf(a, "words");
    await a.closeDialogs(); await openWords(a);
  }
  // Drag and drop (pointer events): rack to square, square to square, square back to the rack, reorder the rack.
  {
    const at = async (pos) => (await a.ev(cellXY(pos)));
    const tileSel = (c) => `[...document.querySelectorAll('.gm-rack button')].find(b => b.dataset.tile === ${JSON.stringify(c)})`;
    const [x0, y0] = await at(6 * 13 + 6);
    const mid = await dragTo(a, tileSel(word[0]), x0, y0, "touch");
    if (!mid?.ghost || mid.drop !== 1) throw new Error("no lifted tile or no lit square while dragging: " + JSON.stringify(mid));
    await a.until(`document.querySelectorAll(".gm-wc.new").length === 1 && document.querySelector('.gm-words button[data-pos="84"]').classList.contains("new")`, "the dragged tile on the board");
    const [x1, y1] = await at(6 * 13 + 7);
    await dragTo(a, `document.querySelector('.gm-words button[data-pos="84"]')`, x1, y1);
    await a.until(`document.querySelector('.gm-words button[data-pos="85"]').classList.contains("new") && document.querySelectorAll(".gm-wc.new").length === 1`, "the placed tile moved to the next square");
    const rr = await a.ev(`(() => { const r = document.querySelector('.gm-rack').getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; })()`);
    await dragTo(a, `document.querySelector('.gm-words button[data-pos="85"]')`, rr[0], rr[1]);
    await a.until(`document.querySelectorAll(".gm-wc.new").length === 0 && document.querySelectorAll(".gm-rack button").length === 7`, "the placed tile back in the rack");
    const before = await a.ev(`[...document.querySelectorAll('.gm-rack button')].map(b => b.dataset.tile).join("")`);
    const lastSlot = await a.ev(`(() => { const r = document.querySelector('.gm-rack').children[6].getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; })()`);
    await dragTo(a, `document.querySelector('.gm-rack button')`, lastSlot[0], lastSlot[1]);
    const after = await a.ev(`[...document.querySelectorAll('.gm-rack button')].map(b => b.dataset.tile).join("")`);
    if (after !== before.slice(1) + before[0]) throw new Error("the rack was not reordered: " + before + " -> " + after);
    ok("Tilewords drag and drop: rack to square, square to square, back to the rack, reorder");
    await a.shot("22a-words-dragged");
  }
  // The board is a zoomable viewport (zoom, pan, double tap, drag and drop inside it, the small window, the first tile of a move).
  {
    const zs = () => a.ev(`({ z: gm.zoom.z, x: gm.zoom.x, y: gm.zoom.y, init: gm.zoom.init, saved: !!gm.zoom.saved, start: gm.zoom.start })`);
    const settled = () => a.until(`!document.querySelector('.gm-zoom[data-moving="1"]')`, "the zoom to settle");
    const view = () => a.ev(`(() => { const r = document.querySelector(".gm-zoom").getBoundingClientRect(); return { l: r.left, t: r.top, w: r.width, h: r.height }; })()`);
    const touch = (kind, id, x, y, tg = `document.querySelector(".gm-zoom")`) => `(${tg}).dispatchEvent(new PointerEvent(${JSON.stringify(kind)}, { bubbles: true, cancelable: true, pointerId: ${id}, isPrimary: ${id === 21}, pointerType: "touch", button: 0, clientX: ${x}, clientY: ${y} }))`;
    // Two pages are open; a page in the background gets no animation frames, which the zoom (and the edge pan) needs.
    await a.cdp("Page.bringToFront");
    await a.until(`gm.zoom.init`, "the board viewport to initialise " + JSON.stringify(await a.ev(`({zoom: !!document.querySelector(".gm-zoom"), w: document.querySelector(".gm-zoom")?.clientWidth, dlg: !!document.querySelector(".gm-dlg, .dlg"), title: document.querySelector(".dlg h2, .gm-title")?.textContent, body: document.body.innerText.slice(0, 200)})`)));
    let st = await zs();
    if (!st.init || Math.abs(st.z - 1) > 0.01) throw new Error("the board did not open at fit on a 390 px wide screen: " + JSON.stringify(st));
    await a.shot("zoom-1-fit");
    const v = await view(), cx = v.l + v.w / 2, cy = v.t + v.h / 2;
    // Ctrl + wheel zooms around the pointer.
    await a.ev(`document.querySelector(".gm-zoom").dispatchEvent(new WheelEvent("wheel", { bubbles: true, cancelable: true, ctrlKey: true, deltaY: -70, clientX: ${cx}, clientY: ${cy} }))`);
    st = await zs();
    if (st.z < 1.6 || st.z > 3.01) throw new Error("the wheel did not zoom in: " + JSON.stringify(st));
    // A drag moves the board and keeps it inside the viewport.
    const before = st;
    for (const e of [touch("pointerdown", 21, cx, cy), touch("pointermove", 21, cx + 20, cy + 10), touch("pointermove", 21, cx + 60, cy + 30), touch("pointerup", 21, cx + 60, cy + 30)]) await a.ev(e);
    st = await zs();
    const [vw, vh] = [v.w, v.h], side = Math.min(vw, vh) * st.z;
    if (st.x === before.x && st.y === before.y) throw new Error("dragging did not move the board");
    if (st.x > 0.5 || st.y > 0.5 || st.x < vw - side - 0.5 || st.y < vh - side - 0.5) throw new Error("the board left the viewport: " + JSON.stringify(st));
    // Two fingers moving apart zoom in, up to three times.
    for (const e of [touch("pointerdown", 21, cx - 30, cy), touch("pointerdown", 22, cx + 30, cy), touch("pointermove", 21, cx - 60, cy), touch("pointermove", 22, cx + 60, cy), touch("pointermove", 21, cx - 120, cy), touch("pointermove", 22, cx + 120, cy), touch("pointerup", 21, cx - 120, cy), touch("pointerup", 22, cx + 120, cy)]) await a.ev(e);
    st = await zs();
    if (st.z < 2.99 || st.z > 3.01) throw new Error("pinching did not reach the most zoom: " + JSON.stringify(st));
    // A double tap goes back to fit (each tap is a touch down and up first, as on a phone, which also ends the drag before it).
    for (const e of [touch("pointerdown", 21, cx, cy), touch("pointerup", 21, cx, cy)]) await a.ev(e);
    await a.ev(`(() => { const t = document.querySelector('.gm-words button[data-pos="84"]'); for (const k of [0, 1]) t.dispatchEvent(new MouseEvent("click", { bubbles: true, cancelable: true, detail: 1, clientX: ${cx}, clientY: ${cy} })); })()`);
    await settled();
    st = await zs();
    if (Math.abs(st.z - 1) > 0.01) throw new Error("a double tap did not go back to fit: " + JSON.stringify(st));
    ok("Tilewords zoom: wheel, drag, pinch and double tap, the board stays inside its viewport");
    // The Wordfeud layout: the bar and the players on top, the viewport takes ALL the height that is left, the tiles and the buttons at the bottom.
    {
      const geo = () => a.ev(`(() => { const r = s => { const e = document.querySelector(s); if (!e) return null; const b = e.getBoundingClientRect(); return { t: b.top, b: b.bottom, h: b.height, w: b.width }; };
        const d = document.querySelector(".dlg.gm-dlg"); return { dlg: r(".dlg.gm-dlg"), game: r(".gm-game"), body: r(".gm-body"), foot: r(".dlg.gm-dlg > .foot"), bodyCss: [getComputedStyle(document.querySelector(".gm-body")).display, getComputedStyle(document.querySelector(".gm-body")).flex, d.className], zoomFlex: getComputedStyle(document.querySelector(".gm-zoom")).flex, bar: r(".gm-bar"), vs: r(".gm-vs"), zoom: r(".gm-zoom"), dock: r(".gm-dock"), rack: r(".gm-rack"), btns: r(".gm-bottom.tight"), win: innerHeight, dlgScroll: d.scrollHeight - d.clientHeight, top: d.scrollTop }; })()`);
      let g = await geo();
      if (!(g.zoom.t >= g.vs.b - 0.5)) throw new Error("the board viewport starts above the players: " + JSON.stringify(g));
      if (!(g.btns.b <= g.win + 0.5)) throw new Error("the buttons end below the window: " + JSON.stringify(g));
      if (!(g.dock.b >= g.win - 24)) throw new Error("the dock is not pinned at the bottom of the window: " + JSON.stringify(g));
      if (!(g.dock.t - g.zoom.b < 70)) throw new Error("the viewport leaves a gap above the dock instead of taking the rest: " + JSON.stringify(g));
      if (!(g.zoom.h > 300)) throw new Error("the viewport did not take the height that is left: " + JSON.stringify(g));
      if (g.dlgScroll > 1) throw new Error("the dialog scrolls although everything fits: " + JSON.stringify(g));
      ok(`Tilewords layout (390x844): header fixed, the board viewport takes the rest (${Math.round(g.zoom.h)} px), the dock is pinned at the bottom`);
      // Real touch input through the browser: a drag that starts on the board never scrolls the dialog, a pinch zooms. A window too small for
      // everything makes the dialog scroll (the last resort), so a drag outside the board does scroll there and one on the board must not.
      await a.cdp("Emulation.setDeviceMetricsOverride", { width: 390, height: 420, deviceScaleFactor: 2, mobile: true });
      await sleep(500);
      g = await geo();
      if (!(g.dlgScroll > 20)) throw new Error("the 420 px window must make the dialog scroll (the last resort): " + JSON.stringify(g));
      const touchDrag = async (x0, y0, x1, y1) => {
        const pt = (x, y, id = 1) => ({ x, y, id, radiusX: 4, radiusY: 4, force: 1 });
        await a.cdp("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [pt(x0, y0)] });
        for (let i = 1; i <= 8; i++) { await a.cdp("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [pt(x0 + (x1 - x0) * i / 8, y0 + (y1 - y0) * i / 8)] }); await sleep(16); }
        await a.cdp("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
        await sleep(400);
      };
      await a.ev(`document.querySelector(".gm-zoom").gmZoom.goTo(2, 0, 0, false)`);
      const zr = await a.ev(`(() => { const b = document.querySelector(".gm-zoom").getBoundingClientRect(); return [b.left + b.width / 2, b.top + b.height / 2]; })()`);
      await a.ev(`document.querySelector(".dlg.gm-dlg").scrollTop = 0`);
      await touchDrag(zr[0], zr[1] + 40, zr[0] - 20, zr[1] - 40);
      let after = await a.ev(`document.querySelector(".dlg.gm-dlg").scrollTop`);
      if (after > 0.5) throw new Error("a drag on the board scrolled the dialog by " + after + " px");
      // Control: the same drag on the players does scroll the dialog, so the check above can fail.
      const vr = await a.ev(`(() => { const b = document.querySelector(".gm-vs").getBoundingClientRect(); return [b.left + b.width / 2, b.top + b.height / 2]; })()`);
      await touchDrag(vr[0], vr[1] + 20, vr[0], vr[1] - 20);
      if (!((await a.ev(`document.querySelector(".dlg.gm-dlg").scrollTop`)) > 3)) throw new Error("control: dragging outside the board must scroll the small window's dialog, or the check above proves nothing");
      await a.ev(`document.querySelector(".dlg.gm-dlg").scrollTop = 0`);
      await a.ev(`document.querySelector(".gm-zoom").gmZoom.goTo(1, 0, 0, false)`);
      // A two-finger pinch on the board, with real touch points.
      const pinch = async (c, from, to) => {
        const pts = (d) => [{ x: c[0] - d, y: c[1], id: 1, radiusX: 4, radiusY: 4, force: 1 }, { x: c[0] + d, y: c[1], id: 2, radiusX: 4, radiusY: 4, force: 1 }];
        await a.cdp("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: pts(from) });
        for (let i = 1; i <= 8; i++) { await a.cdp("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: pts(from + (to - from) * i / 8) }); await sleep(16); }
        await a.cdp("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
        await sleep(300);
      };
      const z0 = (await zs()).z;
      await pinch(zr, 25, 110);
      st = await zs();
      if (!(st.z > z0 + 0.4)) throw new Error("a two-finger pinch on the board did not zoom in: " + z0 + " -> " + st.z);
      after = await a.ev(`document.querySelector(".dlg.gm-dlg").scrollTop`);
      if (after > 0.5) throw new Error("a pinch on the board scrolled the dialog by " + after + " px");
      await pinch(zr, 110, 25);
      st = await zs();
      if (!(st.z < 1.5)) throw new Error("a two-finger pinch in did not zoom out: " + st.z);
      ok("Tilewords gestures (real touch input): a drag or pinch on the board never scrolls the dialog, and the pinch zooms in and out");
      await a.cdp("Emulation.setDeviceMetricsOverride", { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
      await sleep(500);
      await a.ev(`document.querySelector(".gm-zoom").gmZoom.goTo(1, 0, 0, false)`);
    }
    // Zoomed in, a tile is dropped on a square, and a tile held at the edge moves the board.
    await a.ev(`document.querySelector(".gm-zoom").gmZoom.zoomAt(2.2, ${v.w / 2}, ${v.h / 2}, false)`);
    await a.shot("zoom-2-in");
    const [x0, y0] = await a.ev(cellXY(6 * 13 + 6));
    await dragTo(a, `[...document.querySelectorAll('.gm-rack button')].find(b => b.dataset.tile === ${JSON.stringify(word[0])})`, x0, y0, "touch");
    await a.until(`document.querySelectorAll(".gm-wc.new").length === 1 && document.querySelector('.gm-words button[data-pos="84"]').classList.contains("new")`, "the tile dropped on the zoomed board");
    ok("Tilewords zoom: a tile dropped on the zoomed board lands on the square under it");
    const xBefore = (await zs()).x;
    const tileAt = await a.ev(cellXY(84));
    const drag = (kind, x, y, tg) => a.ev(`(${tg}).dispatchEvent(new PointerEvent(${JSON.stringify(kind)}, { bubbles: true, cancelable: true, pointerId: 31, isPrimary: true, pointerType: "mouse", button: 0, clientX: ${x}, clientY: ${y} }))`);
    const placed = `document.querySelector('.gm-words button[data-pos="84"]')`;
    await drag("pointerdown", tileAt[0], tileAt[1], placed);
    await drag("pointermove", tileAt[0] + 20, tileAt[1], "window");
    // The lifted tile floats above the finger, so hold the finger low enough that the tile stays inside the viewport.
    const edgeY = Math.min(v.t + v.h - 10, v.t + v.h / 2 + 70);
    await drag("pointermove", v.l + v.w - 10, edgeY, "window");
    await sleep(700);
    let xAfter = (await zs()).x;
    // The view may already sit against its right limit: then the left edge must move it.
    if (Math.abs(xAfter - xBefore) <= 5) { await drag("pointermove", v.l + 10, edgeY, "window"); await sleep(700); xAfter = (await zs()).x; }
    if (!(Math.abs(xAfter - xBefore) > 5)) throw new Error("holding a tile at the edge did not move the board: " + xBefore + " -> " + xAfter + " " + JSON.stringify(await a.ev(`(() => { const g = document.querySelector(".gm-ghost"), r = g && g.getBoundingClientRect(), z = document.querySelector(".gm-zoom").getBoundingClientRect(); return { ghost: r && [r.left, r.top], view: [z.left, z.top, z.right, z.bottom], want: [${v.l + v.w - 10}, ${edgeY}] }; })()`)));
    await a.shot("zoom-3-drag");
    // Out of the viewport (above it): the tile goes back to the rack.
    await drag("pointermove", cx, v.t - 12, "window");
    await drag("pointerup", cx, v.t - 12, "window");
    await a.until(`document.querySelectorAll(".gm-wc.new").length === 0 && document.querySelectorAll(".gm-rack button").length === 7`, "the tile dragged out of the viewport back in the rack");
    ok("Tilewords zoom: a held tile moves the board at the edge; dragged out of the viewport it returns to the rack");
    await a.ev(`document.querySelector(".gm-zoom").gmZoom.goTo(1, 0, 0, false)`);
    // A small window: squares under 28 px, so the board opens zoomed in; the first tile of a move zooms in, clearing it goes back.
    await a.cdp("Emulation.setDeviceMetricsOverride", { width: 360, height: 640, deviceScaleFactor: 2, mobile: true });
    await sleep(400);
    await a.closeDialogs(); await openWords(a);
    await a.until(`gm.zoom.init`, "the small board to open");
    st = await zs();
    const cell = await a.ev(`document.querySelector(".gm-zoom").gmZoom.side() / 13 * gm.zoom.z`);
    if (!(st.start > 1.1) || cell < 27.5) throw new Error("the small board did not open zoomed in on comfortable squares: " + JSON.stringify(st) + " cell " + cell);
    if (!await a.ev(`!!document.querySelector(".gm-zhint")`)) throw new Error("the first-use zoom hint is not shown");
    await a.shot("zoom-4-small");
    await a.ev(`document.querySelector(".gm-zhint button").click()`);
    if (await a.ev(`!!document.querySelector(".gm-zhint") || !gm.zoomHintSeen`)) throw new Error("the zoom hint did not go away");
    await a.ev(`document.querySelector(".gm-zoom").gmZoom.goTo(1, 0, 0, false)`);
    await a.ev(`[...document.querySelectorAll('.gm-rack button')].find(b => b.dataset.tile === ${JSON.stringify(word[0])}).click()`);
    await a.ev(`document.querySelector('.gm-words button[data-pos="84"]').click()`);
    await a.until(`document.querySelectorAll(".gm-wc.new").length === 1`, "the first tile on the small board");
    await settled();
    st = await zs();
    if (!(st.z > 1.1) || !st.saved) throw new Error("the first tile did not zoom in to its area: " + JSON.stringify(st));
    await a.click("Clear");
    await a.until(`document.querySelectorAll(".gm-wc.new").length === 0`, "the board cleared");
    await a.until(`Math.abs(gm.zoom.z - 1) < 0.01 && !gm.zoom.saved`, "the view to go back after clearing");
    ok("Tilewords zoom: the small window opens zoomed in, the first tile zooms to its area and Clear goes back");
    await a.cdp("Emulation.setDeviceMetricsOverride", { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
    await sleep(400);
    await a.closeDialogs(); await openWords(a);
    await a.until(`document.querySelector(".gm-words")`, "the board again");
  }
  for (let i = 0; i < word.length; i++) {
    await a.ev(`[...document.querySelectorAll('.gm-rack button')].find(b => b.dataset.tile === ${JSON.stringify(word[i])} && !b.classList.contains("sel")).click()`);
    await a.ev(`document.querySelector('.gm-words button:nth-child(${6 * 13 + 6 + i + 1})').click()`);
    await a.until(`document.querySelectorAll(".gm-wc.new").length === ${i + 1}`, "the tile on the board");
  }
  try { await a.until(`document.querySelector(".gm-game").innerText.includes("points")`, "the score of the word"); }
  catch (e) { throw new Error(e.message + " | word " + word + ", rack " + rack + ", board text: " + await a.ev(`(document.querySelector(".gm-game")?.innerText || "no .gm-game").replace(/\\s+/g, " ").slice(-300)`)); }
  await a.shot("22-words-preview");
  await a.until(`[...document.querySelectorAll("button")].some(x => x.textContent.trim() === "Send move" && !x.disabled)`, "Send move");
  await a.click("Send move");
  await turnOf(b, "words");
  await b.closeDialogs(); await openWords(b);
  await b.until(`document.querySelector(".gm-words .tile")`, "their word on my board");
  if (!await b.ev(`document.querySelector(".gm-game").innerText.includes(${JSON.stringify(word)})`)) throw new Error("the other side does not say which word was played");
  await b.shot("23-words-board");
  await b.click("Pass"); await b.click("Pass");
  await turnOf(a, "words");
  await a.closeDialogs(); await openWords(a);
  await a.click("Swap");
  await a.ev(`document.querySelector(".gm-rack button").click()`);
  await a.click("Swap 1 tile");
  await turnOf(b, "words");
  ok("Tilewords: a word made of our own tiles, seen by the other side, a pass and a swap");
  await a.closeDialogs(); await a.ev(`fsClose()`);
  await openWords(a); await giveUp(a);
  await wait(a, "words", "lost");
  await wait(b, "words", "won");
  ok("Tilewords given up");
  for (const p of [a, b]) if (p.errors.length) throw new Error("script errors: " + p.errors.join(" | "));
} catch (e) {
  console.log("  FAIL " + e.message);
  failed = true;
} finally {
  for (const p of procs) p.kill();
  await sleep(800);
  try { rmSync(tmp, { recursive: true, force: true }); } catch {}
}
console.log(failed ? "FAILED" : "all passed");
process.exit(failed ? 1 : 0);
