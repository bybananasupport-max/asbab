// Thin wrapper around Capacitor native plugins.
// Everything here also works (with safe fallbacks) when the UI is opened in a normal browser.
(function () {
  const cap = window.Capacitor;
  const isNative = !!(cap && cap.isNativePlatform && cap.isNativePlatform());
  const plugin = (name) => (isNative && cap.registerPlugin ? cap.registerPlugin(name) : null);
  const App = plugin("App");
  const Browser = plugin("Browser");
  // Asbab's own Kotlin plugin (app/android/.../AsbabPlugin.kt): database, prayer times, reminders, voice.
  const Asbab = plugin("AsbabNative");

  const REPO = "bybananasupport-max/asbab";

  async function appInfo() {
    if (App) {
      try { return await App.getInfo(); } catch { /* fall through */ }
    }
    return { name: "Asbab", id: "com.bybanana.asbab", version: "0.1.0-dev", build: "0" };
  }

  // Open a web page outside Asbab (Chrome Custom Tab on Android).
  async function openUrl(url) {
    if (Browser) {
      try { await Browser.open({ url }); return; } catch { /* fall through */ }
    }
    window.open(url, "_blank", "noopener");
  }

  // GitHub API through the native plugin (the token stays in Kotlin). Returns {status, data, message}.
  async function github(method, path, body) {
    if (Asbab) {
      const r = await Asbab.github({ method, path, body: body == null ? undefined : JSON.stringify(body) });
      let data = null;
      try { data = r.body ? JSON.parse(r.body) : null; } catch { data = r.body; }
      return { status: r.status, data, message: r.message || "" };
    }
    try {
      const r = await fetch(`https://api.github.com${path}`, { method, headers: { accept: "application/vnd.github+json" }, body: body == null ? undefined : JSON.stringify(body) });
      return { status: r.status, data: await r.json().catch(() => null), message: r.ok ? "" : `GitHub membalas ralat ${r.status}.` };
    } catch {
      return { status: 0, data: null, message: "Tak dapat hubungi GitHub. Semak internet dan cuba lagi." };
    }
  }

  // Ask GitHub for the newest release and compare with the installed version.
  async function checkUpdate() {
    const info = await appInfo();
    const keys = await secretStatus();
    const r = await github("GET", `/repos/${REPO}/releases/latest`);
    if (r.status === 0) return { ok: false, current: info.version, message: r.message };
    if (r.status === 404 || r.status === 401 || r.status === 403) {
      return {
        ok: false, current: info.version, needToken: !keys.github,
        message: keys.github
          ? "Token GitHub tiada akses ke repo Asbab, atau belum ada Release lagi. Pastikan token boleh baca repo bybananasupport-max/asbab."
          : "Repo Asbab private, jadi semakan automatik perlukan token GitHub. Tampal token dalam Tetapan > Sambungan dan API, atau buka halaman Release untuk semak sendiri.",
      };
    }
    if (r.status < 200 || r.status > 299) return { ok: false, current: info.version, message: r.message || `GitHub membalas ralat ${r.status}.` };
    return { ok: true, ...Core.updateInfo(info.version, r.data) };
  }

  // Back button: go back in Asbab's own pages, and leave the app only from the main chat.
  if (App) {
    App.addListener("backButton", () => {
      const sheet = document.querySelector(".sheet");
      if (sheet) { sheet.remove(); return; }
      if (location.hash && location.hash !== "#/chat/utama") history.back();
      else App.minimizeApp();
    });
  }

  /* ---------- Phase 2: database, prayer times, reminders, voice ---------- */

  // The data store: SQLite on the phone, or localStorage when the UI is opened in a browser.
  async function openStore() {
    if (!Asbab) return Store.createStore(localStorage);
    const store = Store.createNativeStore(Asbab);
    try {
      const n = await Store.migrateLocalToNative(localStorage, store);
      if (n) console.log(`Asbab: ${n} rekod dipindah ke SQLite.`);
    } catch (e) {
      console.error("Migration failed", e);
    }
    return store;
  }

  async function prayerTimes(zone, date) {
    if (!Asbab) return null;
    return (await Asbab.prayerTimes({ zone, date })).times || null;
  }

  // Re-plan reminders after a change. Many quick changes are merged into one call.
  let timer = null;
  function reschedule() {
    if (!Asbab) return;
    clearTimeout(timer);
    timer = setTimeout(() => Asbab.reschedule().catch(() => {}), 400);
  }

  async function status() {
    if (!Asbab) return { notifications: false, exactAlarms: false, browser: true };
    return Asbab.status();
  }
  const requestNotifications = async () => (Asbab ? (await Asbab.requestNotifications()).granted : false);
  const openSettings = (page) => Asbab?.openSettings({ page });
  const testBilal = (seconds = 10) => Asbab?.testBilal({ seconds });
  // What a tapped notification or the moon button asked for: { route, text } (text = voice command).
  const takeRoute = async () => (Asbab ? Asbab.takeRoute() : { route: null, text: null });
  // Lets the moon button show the current page as a white circle.
  const rememberRoute = (hash) => Asbab?.dbPut({ key: "_ui:route", value: hash }).catch(() => {});
  const bubbleSync = (opts = {}) => (Asbab ? Asbab.bubbleSync(opts) : Promise.resolve({ hidden: false }));

  // Voice input in Bahasa Melayu. Native speech recogniser on the phone, Web Speech in a browser.
  const WebSR = window.SpeechRecognition || window.webkitSpeechRecognition;
  const canListen = !!(Asbab || WebSR);
  async function listen() {
    if (Asbab) return (await Asbab.listen({ lang: "ms-MY" })).text || "";
    return new Promise((resolve, reject) => {
      const rec = new WebSR();
      rec.lang = "ms-MY";
      rec.interimResults = false;
      rec.onresult = (e) => resolve(e.results[0][0].transcript);
      rec.onerror = (e) => reject(new Error(e.error || "Suara tak dapat dikenal pasti."));
      rec.onend = () => resolve("");
      rec.start();
    });
  }

  /* ---------- Phase 3: keys, second brain, phone access ---------- */

  async function secretStatus() {
    if (!Asbab) return { gemini: false, claude: false, openai: false, github: false, backup: false };
    return Asbab.secretStatus();
  }
  // Saving an empty value deletes the key. The key itself is never read back into the UI.
  const secretSet = (name, value) => Asbab ? Asbab.secretSet({ name, value }) : Promise.reject(new Error("Hanya dalam app Android."));
  const testClaude = (model) => Asbab ? Asbab.testClaude({ model }) : Promise.resolve({ ok: false, detail: "Hanya dalam app Android." });
  const testGithub = () => Asbab ? Asbab.testGithub() : Promise.resolve({ ok: false, detail: "Hanya dalam app Android." });

  // Streams Claude's answer; onText receives the text so far.
  async function claude({ system, prompt, model, maxTokens = 1200 }, onText) {
    if (!Asbab) throw new Error("Otak kedua hanya berfungsi dalam app Android.");
    const id = Math.random().toString(36).slice(2);
    const sub = await Asbab.addListener("claudeDelta", (e) => { if (e.id === id) onText?.(e.text); });
    try {
      return (await Asbab.claudeStream({ id, system, prompt, model, maxTokens })).text;
    } finally {
      sub.remove();
    }
  }

  // Phase 5.1: several providers. The router in Kotlin picks the provider for the role and falls back.
  // Phase 6.2: parts = attachments [{mime, data (base64), name}]; id lets the "Berhenti" button stop it.
  // cepat (Phase 7.6): normal chat, Gemini thinks as little as the model allows so the first words come sooner.
  async function ai({ role = "chat", system, prompt, maxTokens, prefer = "auto", parts, id, cepat = false }, onText) { // role: chat | coding | fikir
    if (!Asbab) throw new Error("Otak kedua hanya berfungsi dalam app Android.");
    id = id || Math.random().toString(36).slice(2);
    const sub = await Asbab.addListener("aiDelta", (e) => { if (e.id === id) onText?.(e.text); });
    try {
      return await Asbab.aiStream({ id, role, system, prompt, maxTokens, prefer, cepat, parts: parts && parts.length ? parts : undefined });
    } finally {
      sub.remove();
    }
  }
  // Never let the screen wait forever: if the phone side does not answer in time, say so.
  const withLimit = (promise, ms) => Promise.race([
    promise,
    new Promise((resolve) => setTimeout(() => resolve({ ok: false, detail: `Tiada jawapan dalam ${ms / 1000} saat.`, raw: "Had masa di skrin (bahagian Android tak membalas)." }), ms)),
  ]);
  // Both resolve {ok, ...} or {ok:false, detail (Malay), raw (the provider's own message)}.
  const aiListModels = (provider) => (Asbab ? withLimit(Asbab.aiListModels({ provider }), 40000) : Promise.resolve({ ok: false, detail: "Hanya dalam app Android.", raw: "" }));
  const aiTest = (provider, model) => (Asbab ? withLimit(Asbab.aiTest({ provider, model }), 90000) : Promise.resolve({ ok: false, detail: "Hanya dalam app Android.", raw: "" }));
  const aiUsage = async () => (Asbab ? Asbab.aiUsage() : { count: 0, by: {} });
  // Phase 7.6: providers that failed in the last minutes (red light; skipped first in Auto).
  const aiHealth = async () => (Asbab ? Asbab.aiHealth().catch(() => ({})) : {});

  const accessStatus = async () => (Asbab ? Asbab.accessStatus() : { browser: true });
  const setPaused = (paused) => Asbab?.setPaused({ paused });
  const serviceSync = () => Asbab?.serviceSync().catch(() => {});
  const ingestClear = () => Asbab?.ingestClear();

  /* ---------- Phase 5: website monitoring, backup, sharing ---------- */
  let workTimer = null;
  function workSync() {
    if (!Asbab) return;
    clearTimeout(workTimer);
    workTimer = setTimeout(() => Asbab.workSync().catch(() => {}), 800);
  }
  const checkSites = () => (Asbab ? Asbab.checkSites() : Promise.resolve());
  const backupNow = () => (Asbab ? Asbab.backupNow() : Promise.resolve({ ok: false, message: "Hanya dalam app Android." }));
  const backupStatus = async () => (Asbab ? (await Asbab.backupStatus()).last : null);
  async function shareFile(name, text) {
    if (Asbab) return Asbab.shareFile({ name, text });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([text], { type: "application/json" }));
    a.download = name;
    a.click();
  }

  // Theme colours for the floating moon over other apps (Phase 6).
  let lastTheme = "";
  function rememberTheme(c) {
    const v = JSON.stringify(c);
    if (!Asbab || v === lastTheme) return;
    lastTheme = v;
    Asbab.dbPut({ key: "_ui:theme", value: v }).catch(() => {});
  }

  // Phase 6.1: Amin's own audio for Mod Bilal / azan, widget refresh.
  const pickAudio = async () => (Asbab ? Asbab.pickAudio() : { uri: null });
  const soundTest = (kind) => (Asbab ? Asbab.soundTest({ kind }) : Promise.reject(new Error("Hanya dalam app Android.")));
  const soundStop = () => Asbab?.soundStop();
  const widgetUpdate = () => Asbab?.widgetUpdate().catch(() => {});

  /* ---------- Phase 6.2: chat tools ---------- */
  const aiStop = (id) => Asbab?.aiStop({ id }).catch(() => {});
  // Attachments are kept on this phone only (files folder, never in the GitHub backup).
  const memFiles = new Map();
  const attachPut = (id, data) => (Asbab ? Asbab.attachPut({ id, data }) : Promise.resolve(memFiles.set(id, data)));
  const attachGet = async (id) => (Asbab ? (await Asbab.attachGet({ id })).data || null : memFiles.get(id) || null);
  // Text in a photo, read on the phone (no AI). {ok, text}
  const ocr = (data) => (Asbab ? Asbab.ocr({ data }) : Promise.resolve({ ok: false, text: "" }));
  async function copyText(text) {
    if (Asbab) return Asbab.copyText({ text });
    try { await navigator.clipboard.writeText(text); } catch {
      const t = document.createElement("textarea"); t.value = text; document.body.append(t); t.select(); document.execCommand("copy"); t.remove();
    }
  }
  async function shareText(text) {
    if (Asbab) return Asbab.shareText({ text });
    if (navigator.share) return navigator.share({ text });
    return copyText(text);
  }
  // Lets a swipe from the left edge reach the page instead of Android's back gesture (chat screen only).
  const edgeSwipe = (on) => Asbab?.edgeSwipe({ on }).catch(() => {});

  /* ---------- Phase 7.2: upgrades, crash reports ---------- */
  const notify = (key, title, body, route) => Asbab?.notify({ key, title, body, route }).catch(() => {});
  const downloadInstall = (url) => (Asbab ? Asbab.downloadInstall({ url }) : Promise.reject(new Error("Hanya dalam app Android.")));
  const crashLog = async () => (Asbab ? Asbab.crashLog() : { log: "", gagalBuka: 0 });
  const crashClear = () => Asbab?.crashClear();
  const bootOk = () => Asbab?.bootOk().catch(() => {});

  // Phase 7.3: a website as a visitor sees it (status, time, SSL, broken links). Browser: status only.
  async function siteAudit(url) {
    if (Asbab) return Asbab.siteAudit({ url });
    const t0 = Date.now();
    try { const r = await fetch(url, { mode: "no-cors" }); return { url, ok: true, status: r.status || 200, ms: Date.now() - t0, pautanRosak: [] }; }
    catch { return { url, ok: false, ralat: "Tak dapat dihubungi", ms: Date.now() - t0 }; }
  }

  /* ---------- Phase 7.4: one moon, shortcuts, Tangkap ---------- */
  const bubbleNative = async () => (Asbab ? Asbab.bubbleNative() : { aktif: false });
  const listApps = async () => (Asbab ? (await Asbab.listApps()).apps || [] : []);
  const tangkap = (lama = false) => (Asbab ? Asbab.tangkap({ lama }) : Promise.reject(new Error("Tangkap hanya dalam app Android.")));

  /* ---------- Phase 7.5: web search, token usage ---------- */
  const aiSearch = ({ system, prompt, prefer = "auto", maxTokens }) => (Asbab ? Asbab.aiSearch({ system, prompt, prefer, maxTokens }) : Promise.reject(new Error("Carian web hanya dalam app Android.")));
  const tokenUsage = async () => (Asbab ? (await Asbab.tokenUsage()).hari || {} : {});

  window.Native = {
    aiSearch, tokenUsage,
    bubbleNative, listApps, tangkap,
    siteAudit,
    notify, downloadInstall, crashLog, crashClear, bootOk,
    aiStop, attachPut, attachGet, ocr, copyText, shareText, edgeSwipe,
    pickAudio, soundTest, soundStop, widgetUpdate,
    rememberTheme,
    workSync, checkSites, backupNow, backupStatus, shareFile,
    ai, aiListModels, aiTest, aiUsage, aiHealth,
    github, secretStatus, secretSet, testClaude, testGithub, claude, accessStatus, setPaused, serviceSync, ingestClear,
    isNative, appInfo, openUrl, checkUpdate, releasesUrl: `https://github.com/${REPO}/releases`,
    openStore, prayerTimes, reschedule, status, requestNotifications, openSettings, testBilal, takeRoute, rememberRoute, bubbleSync,
    canListen, listen,
    onResume: (fn) => App?.addListener("resume", fn),
  };
})();
