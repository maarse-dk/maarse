// Wardriving: the dashboard's page (Network > Wardriving) for the contributors and the four wardriving settings.
// maarse-server puts this script at the end of the dashboard page (server.html), so it adds to what that page
// defines: PAGES, FIELDS, DS (the shared parts), show, render and table.
(() => {
  "use strict";
  PAGES.wardriving = "Wardriving";
  // The menu entry comes from DS_MENU (Network > Wardriving) in the page's shell script; rebuild it now that the page exists.
  const view = document.createElement("div");
  view.className = "page";
  view.dataset.page = "wardriving";
  view.innerHTML = `<section class="ds-nw" id="wd-hero" aria-live="polite"></section>
    <div id="wd-seg"></div>
    <div id="wd-p-people">
      <section>
        <h2>Contributors</h2>
        <p class="help">Everyone who shares wardriving measurements with this server. Deleting removes a contributor and all its points. A blocked contributor can send nothing new, but can still delete its own data.</p>
        <div id="wd-table"></div>
        <div class="ds-msg" id="wd-msg" role="status"></div>
        <div class="ds-acts"><button class="ds-btn" id="wd-reload" type="button">Reload</button></div>
      </section>
    </div>
    <div id="wd-p-settings" hidden>
      <section>
        <h2>Settings</h2>
        <p class="help">Saved in settings.txt. Saving restarts the server for a few seconds; you stay logged in.</p>
        <div id="wd-form"></div>
        <div class="ds-msg" id="wd-set-msg" role="status"></div>
        <div class="ds-acts"><button class="ds-btn primary" id="wd-save" type="button">Save and restart</button></div>
      </section>
    </div>`;
  document.querySelector("main").appendChild(view);
  if (typeof shellRefresh === "function") shellRefresh();

  const WD_FLAGS = ["--wardriving-uploads", "--wardriving-limit-mb", "--wardriving-delay-min", "--wardriving-proxy"];
  FIELDS.splice(FIELDS.findIndex(x => x.f === "--public-history-hours") + 1, 0,
    { f: "--wardriving-uploads", label: "Accept wardriving uploads", help: "Receive wardriving measurements and publish them to everyone as open data (CC0). When off, contributors can still delete their data", kind: "flag" },
    { f: "--wardriving-limit-mb", label: "Wardriving storage limit (MB)", help: "most room for wardriving data (default 500); when it is full, uploads are refused and nothing is thrown away", kind: "number" },
    { f: "--wardriving-delay-min", label: "Wardriving publication delay (minutes)", help: "How long after an upload others see a point (default 60). The one who sent it sees it at once. 0 publishes at once", kind: "number" },
    { f: "--wardriving-proxy", label: "Wardriving trusted proxy", help: "IP address of the reverse proxy in front of this server. Only from this address is the forwarded client address believed, for the wardriving limits. Without it, everyone behind a proxy shares one limit", kind: "text" });

  let contributors = null, unreachable = false, uploads = null, settings = null;
  // The element with this ID.
  // The element with this ID.
  const ws = id => document.getElementById(id);
  // Shows a message under the contributor table, as good or bad.
  // Shows a message under the contributor table, as good or bad.
  const say = (text, good) => { const m = ws("wd-msg"); m.className = "ds-msg" + (text ? good ? " good" : " bad" : ""); m.textContent = text; };
  // The chosen tab of this page.
  // The chosen tab of this page.
  const sel = () => DS.segSel.wardriving;

  // Draws the page: a waiting or error box without data, otherwise the totals, the tabs and the contributor table.
  // Draws the page: a waiting or error box without data, otherwise the totals, the tabs and the contributor table.
  function draw() {
    if (!contributors) {
      ws("wd-seg").hidden = true; ws("wd-p-people").hidden = true; ws("wd-p-settings").hidden = true;
      DS.put(ws("wd-hero"), unreachable
        ? DS.unreachable({ title: "The server did not answer", text: "The contributors could not be read. Try again in a moment.", action: `<button class="ds-btn primary" type="button" id="wd-retry">Try again</button>` })
        : DS.empty({ icon: "history", title: "Waiting for the server" }));
      return;
    }
    const points = contributors.reduce((a, c) => a + (c.points || 0), 0), blocked = contributors.filter(c => c.blocked).length;
    DS.put(ws("wd-hero"), DS.hero({
      title: "Shared measurements", state: uploads == null ? "" : uploads ? "Accepting uploads" : "Uploads are off", stateKind: uploads ? "ok" : "warn",
      big: points.toLocaleString(), bigLabel: "points shared",
      facts: [[contributors.length.toLocaleString(), "contributors"], [blocked.toLocaleString(), "blocked"]],
    }));
    ws("wd-seg").hidden = false;
    DS.tabs(ws("wd-seg"), "wardriving", [["people", "Contributors"], ["settings", "Settings"]], () => { draw(); if (sel() === "settings") loadSettingsForm(); });
    ws("wd-p-people").hidden = sel() !== "people"; ws("wd-p-settings").hidden = sel() !== "settings";
    // The HTML of one action button of a contributor row.
    // The HTML of one action button of a contributor row.
    const button = (c, action, text, danger) => `<button class="ds-btn${danger ? " danger" : ""}" type="button" data-wd="${action}" data-id="${esc(c.id)}">${text}</button>`;
    DS.put(ws("wd-table"), contributors.length ? DS.rows(contributors.map(c => DS.row({
      icon: "people",
      title: c.nickname ? `<span translate="no">${esc(c.nickname)}</span>` : "Anonymous",
      sub: `<span>${DS.tx("{0} points", (c.points || 0).toLocaleString())}</span>${c.blocked ? DS.chip("Blocked", "bad") : ""}`,
      adv: `<span class="mono">${esc(short(c.id))}</span>`,
      actions: `${button(c, "rename", "Rename")}${button(c, c.blocked ? "unblock" : "block", c.blocked ? "Unblock" : "Block")}${button(c, "delete", "Delete", true)}`,
    }))) : DS.empty({ icon: "people", title: "No contributors yet", text: uploads === false ? "Uploads are off, so nobody can share measurements. Turn them on under Settings." : "Contributors show up here when someone shares wardriving measurements with this server.", action: uploads === false ? `<button class="ds-btn primary" type="button" data-wd-seg="settings">Open settings</button>` : "" }));
  }

  // Calls the server; a 401 goes to the login and throws 0.
  // Calls the server; a 401 goes to the login and throws 0.
  async function api(method, path, body, text) {
    const r = await fetch(path, { method, cache: "no-store", credentials: "same-origin", headers: body === undefined ? {} : { "Content-Type": text ? "text/plain" : "application/json" }, body: body === undefined ? undefined : text ? body : JSON.stringify(body) });
    if (r.status === 401) { if (window.shellUnauthorized) shellUnauthorized(); else location.href = "/login"; throw 0; }
    return r;
  }
  // Reads the contributors and whether uploads are on, then draws.
  // Reads the contributors and whether uploads are on, then draws.
  async function load() {
    try {
      const reply = await (await api("GET", "/api/wardriving/contributors")).json();
      if (reply.error) { unreachable = true; say(reply.error, false); contributors = null; draw(); return; }
      contributors = reply.contributors; unreachable = false;
    } catch (e) { if (e === 0) return; unreachable = true; contributors = null; }
    try {
      const st = await (await api("GET", "/api/settings")).json();
      const all = (st.settings || "") + "\n" + (st.cli || []).join(" ");
      uploads = /(^|\s)--wardriving-uploads(\s|$)/m.test(all);
    } catch {}
    draw();
  }

  // Sends one contributor action and reloads the list.
  // Sends one contributor action and reloads the list.
  async function act(request) {
    say("", true);
    try {
      const r = await api("POST", "/api/wardriving/contributor", request);
      if (!r.ok) say((await r.json()).error, false);
      await load();
    } catch (e) { if (e !== 0) say("Could not reach the server.", false); }
  }

  // The four settings: read from /api/settings, saved by putting the new lines into the same text and restarting.
  async function loadSettingsForm() {
    const msg = ws("wd-set-msg"); msg.className = "ds-msg"; msg.textContent = "";
    try {
      settings = await (await api("GET", "/api/settings")).json();
    } catch (e) { if (e !== 0) { msg.className = "ds-msg bad"; msg.textContent = "Could not load the settings."; } return; }
    const vals = parseSettings(settings.settings || "").vals;
    const cli = parseSettings((settings.cli || []).reduce((acc, a) => acc + (a.startsWith("--") ? "\n" + a : " " + a), "")).vals;
    ws("wd-form").innerHTML = WD_FLAGS.map(flag => {
      const fd = FIELDS.find(x => x.f === flag), id = "wdset" + flag.replace(/-/g, "_"), v = vals[flag];
      const note = cli[flag] !== undefined ? `<small>${txUser("Set on the command line: {0} (wins over this field)", cli[flag] === true ? "on" : cli[flag])}</small>` : "";
      if (fd.kind === "flag") return `<div class="ds-field"><label class="ds-check" for="${id}"><input type="checkbox" id="${id}"${v ? " checked" : ""}> ${esc(fd.label)}</label><small>${esc(fd.help)}</small>${note}</div>`;
      return `<div class="ds-field"><label for="${id}">${esc(fd.label)}</label><input id="${id}" type="${fd.kind === "number" ? "number" : "text"}" value="${esc(v ?? "")}" inputmode="${fd.kind === "number" ? "numeric" : "text"}"><small>${esc(fd.help)}</small>${note}</div>`;
    }).join("");
  }
  // Asks first, then saves the four wardriving lines into the server's settings (the server restarts) and waits
  // for it to answer again.
  // Asks first, then saves the four wardriving lines into the server's settings (the server restarts) and waits
  // for it to answer again.
  async function saveSettings() {
    const msg = ws("wd-set-msg");
    if (!settings) return;
    if (!await DS.confirm({ title: "Save and restart the server?", text: "Saving the wardriving settings restarts the server for a few seconds. You stay logged in.", ok: "Save and restart", danger: false })) return;
    const keep = (settings.settings || "").split(/\r?\n/).filter(l => !WD_FLAGS.includes(l.trim().split(/\s+/)[0]));
    for (const flag of WD_FLAGS) {
      const el = ws("wdset" + flag.replace(/-/g, "_")), fd = FIELDS.find(x => x.f === flag);
      if (fd.kind === "flag") { if (el.checked) keep.push(flag); } else if (el.value.trim() !== "") keep.push(`${flag} ${el.value.trim()}`);
    }
    msg.className = "ds-msg"; msg.textContent = "Saving …";
    try {
      const r = await api("POST", "/api/settings", keep.filter(l => l.trim() !== "").join("\n") + "\n", true);
      const text = await r.text();
      if (!r.ok) { msg.className = "ds-msg bad"; msg.textContent = text; return; }
      msg.className = "ds-msg good"; msg.textContent = "Saved. The server restarts …";
      const t0 = Date.now();
      // Polls the server until it answers after the restart, at most 60 seconds.
      // Polls the server until it answers after the restart, at most 60 seconds.
      const wait = async () => {
        try { const x = await fetch("/api/telemetry", { credentials: "same-origin", cache: "no-store" }); if (x.ok && Date.now() - t0 > 2500) { msg.textContent = "Restarted with the new settings."; load(); loadSettingsForm(); return; } } catch {}
        if (Date.now() - t0 < 60000) setTimeout(wait, 1500); else { msg.className = "ds-msg bad"; msg.textContent = "The server did not come back within a minute: check its log."; }
      };
      setTimeout(wait, 1500);
    } catch (e) { if (e !== 0) { msg.className = "ds-msg bad"; msg.textContent = "Could not reach the server."; } }
  }

  ws("wd-reload").onclick = () => { say("", true); load(); };
  ws("wd-save").onclick = saveSettings;
  view.addEventListener("click", async e => {
    if (e.target.closest("#wd-retry")) { load(); return; }
    const go = e.target.closest("[data-wd-seg]");
    if (go) { DS.segSel.wardriving = go.dataset.wdSeg; draw(); loadSettingsForm(); return; }
    const b = e.target.closest("button[data-wd]");
    const c = b && contributors.find(x => x.id === b.dataset.id);
    if (!c) return;
    const action = b.dataset.wd, name = c.nickname || short(c.id);
    if (action === "rename") {
      const v = await DS.confirm({ title: txUser("Rename {0}", name), ok: "Save", danger: false, fields: [{ id: "nick", label: "Nickname", note: "Leave empty to remove it.", optional: true, value: c.nickname || "" }] });
      if (v) act({ id: c.id, action, nickname: v.nick.trim() === "" ? null : v.nick.trim() });
    } else if (action === "delete") {
      if (await DS.confirm({ title: txUser("Delete {0}?", name), text: "The contributor and all its points are removed.", consequence: "This cannot be undone.", ok: "Delete contributor" })) act({ id: c.id, action });
    } else act({ id: c.id, action });
  });

  const showOthers = show;
  // Shows a dashboard page, loading this one when it is chosen.
  // Shows a dashboard page, loading this one when it is chosen.
  show = p => { showOthers(p); if (page === "wardriving") { load(); if (sel() === "settings") loadSettingsForm(); } };
  const renderOthers = render;
  // Redraws the dashboard, and this page when it is shown.
  // Redraws the dashboard, and this page when it is shown.
  render = () => { renderOthers(); if (page === "wardriving") draw(); };
  // A page opened straight at #wardriving was drawn before this page existed.
  if (ASKED_PAGE === "wardriving") show("wardriving");
})();
