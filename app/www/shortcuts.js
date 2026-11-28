// Moon button shortcuts, Phase 7.4: catalogue, order, add, remove (max 10). Same rules as core/Bubble.kt.
// A shortcut: {jenis, id, label, ...} where jenis is halaman | project | subjek | telefon | arahan | app.
(function (root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.Shortcuts = api;
})(typeof self !== "undefined" ? self : this, function () {
  const MAX = 10;
  const PAGES = [["chat", "Chat"], ["hari", "Hari Ini"], ["project", "Project"], ["catatan", "Catatan"], ["tetapan", "Tetapan"], ["belanja", "Belanja"], ["cari", "Carian"]];
  const PHONE = [["suara", "Arahan suara"], ["tangkap", "Tangkap skrin"], ["kamera", "Kamera"], ["lampu", "Lampu suluh"], ["kunci", "Kunci skrin"], ["rakam", "Rakam suara"]];
  const DEFAULT = [["telefon", "suara"], ["halaman", "chat"], ["halaman", "hari"], ["halaman", "project"], ["halaman", "catatan"], ["telefon", "tangkap"], ["telefon", "kamera"], ["telefon", "lampu"], ["telefon", "kunci"], ["halaman", "tetapan"]];
  const name = (list, id) => (list.find(([k]) => k === id) || [])[1];
  const page = (id) => ({ jenis: "halaman", id, label: name(PAGES, id) });
  const phone = (id) => ({ jenis: "telefon", id, label: name(PHONE, id) });
  const key = (s) => `${s.jenis}:${s.id}`;
  const defaults = () => DEFAULT.map(([j, id]) => (j === "halaman" ? page(id) : phone(id)));

  // Everything that can be added, grouped like the settings page.
  function catalogue({ projects = [], subjects = [], phrases = [], apps = [] } = {}) {
    return [
      { grup: "Halaman", items: PAGES.map(([id]) => page(id)) },
      { grup: "Project dan subjek", items: [
        ...projects.filter((p) => !p.archived).map((p) => ({ jenis: "project", id: p.id, label: p.name })),
        ...subjects.map((s) => ({ jenis: "subjek", id: `${s.projectId}/${s.id}`, projectId: s.projectId, subjectId: s.id, label: s.name })),
      ] },
      { grup: "Tindakan telefon", items: PHONE.map(([id]) => phone(id)) },
      { grup: "Arahan pantas", items: phrases.filter(Boolean).map((t) => ({ jenis: "arahan", id: String(t).slice(0, 60), teks: String(t).slice(0, 200), label: String(t).slice(0, 30) })) },
      { grup: "App lain", items: apps.map((a) => ({ jenis: "app", id: a.pkg, pkg: a.pkg, label: a.label, icon: a.icon })) },
    ];
  }

  // Valid, unique, at most 10. Reads the old Phase 4 format ([{id, on}]) too.
  function normalize(raw) {
    const list = Array.isArray(raw) ? raw : [];
    const old = list.length && list.every((x) => x && typeof x.id === "string" && !x.jenis);
    const out = [];
    const push = (s) => { if (s && s.label && !out.some((x) => key(x) === key(s)) && out.length < MAX) out.push(s); };
    if (old) {
      for (const x of list) {
        if (x.on === false) continue;
        if (name(PAGES, x.id)) push(page(x.id));
        else if (name(PHONE, x.id)) push(phone(x.id));
      }
      return out.length ? out : defaults();
    }
    const JENIS = ["halaman", "project", "subjek", "telefon", "arahan", "app"];
    for (const x of list) {
      if (!x || !JENIS.includes(x.jenis) || !x.id) continue;
      if (x.jenis === "halaman" && !name(PAGES, x.id)) continue;
      if (x.jenis === "telefon" && !name(PHONE, x.id)) continue;
      const s = { jenis: x.jenis, id: String(x.id).slice(0, 120), label: String(x.label || name(PAGES, x.id) || name(PHONE, x.id) || x.id).slice(0, 40) };
      if (x.teks) s.teks = String(x.teks).slice(0, 200);
      if (x.pkg) s.pkg = String(x.pkg).slice(0, 120);
      if (x.jenis === "app" && x.icon) s.icon = String(x.icon).slice(0, 12000); // small PNG for the settings list
      if (x.projectId) s.projectId = String(x.projectId);
      if (x.subjectId) s.subjectId = String(x.subjectId);
      push(s);
    }
    return list.length ? out : defaults();
  }
  function move(list, from, to) {
    const out = list.slice();
    if (from < 0 || from >= out.length) return out;
    const [x] = out.splice(from, 1);
    out.splice(Math.max(0, Math.min(out.length, to)), 0, x);
    return out;
  }
  // Adds at a position (end by default). Refuses duplicates and an 11th item.
  function add(list, item, at = list.length) {
    if (list.some((x) => key(x) === key(item))) return { list, ok: false, why: "Pintasan ini dah ada." };
    if (list.length >= MAX) return { list, ok: false, why: `Maksimum ${MAX} pintasan. Buang satu dulu.` };
    const out = list.slice();
    out.splice(Math.max(0, Math.min(out.length, at)), 0, item);
    return { list: out, ok: true };
  }
  const remove = (list, i) => list.filter((_, j) => j !== i);
  // Where a shortcut leads inside Asbab (pages, projects, subjects). Phone actions and apps are native.
  function route(s) {
    if (s.jenis === "halaman") return { chat: "#/chat/utama", hari: "#/hari-ini", project: "#/project", catatan: "#/catatan", tetapan: "#/tetapan", belanja: "#/belanja", cari: "#/cari" }[s.id] || null;
    if (s.jenis === "project") return `#/project/${s.id}`;
    if (s.jenis === "subjek") return `#/project/${s.projectId}/subjek/${s.subjectId}`;
    return null;
  }

  return { MAX, PAGES, PHONE, defaults, catalogue, normalize, move, add, remove, key, route };
});
