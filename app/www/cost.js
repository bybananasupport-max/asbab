// Second brain usage and cost, Phase 7.5 (same rules as core/Cost.kt). Browser global: window.Cost.
// Days: {"2026-11-28": {"gemini": {"i": input tokens, "o": output tokens, "n": requests}}}. Prices: RM per 1M tokens.
(function (root, factory) {
  const api = factory();
  if (typeof module === "object" && module.exports) module.exports = api;
  else root.Cost = api;
})(typeof self !== "undefined" ? self : this, function () {
  const rm = (i, o, pIn, pOut) => (i * (pIn || 0) + o * (pOut || 0)) / 1e6;
  const addDays = (d, n) => { const x = new Date(d + "T00:00:00Z"); x.setUTCDate(x.getUTCDate() + n); return x.toISOString().slice(0, 10); };
  // Totals per provider for one period: "hari", "minggu" (last 7 days) or "bulan" (this calendar month).
  function totals(days, today, period, prices = {}) {
    const from = period === "hari" ? today : period === "minggu" ? addDays(today, -6) : today.slice(0, 7) + "-01";
    const out = {};
    for (const [d, byP] of Object.entries(days || {})) {
      if (d < from || d > today) continue;
      for (const [id, v] of Object.entries(byP || {})) {
        const t = out[id] || (out[id] = { i: 0, o: 0, n: 0, rm: 0 });
        t.i += v.i || 0; t.o += v.o || 0; t.n += v.n || 0;
      }
    }
    for (const [id, t] of Object.entries(out)) t.rm = rm(t.i, t.o, prices[id]?.hargaMasuk, prices[id]?.hargaKeluar);
    return out;
  }
  // Warning level for a monthly limit: 0, 50, 80 or 100.
  const level = (spent, limit) => (!(limit > 0) ? 0 : spent >= limit ? 100 : spent >= limit * 0.8 ? 80 : spent >= limit * 0.5 ? 50 : 0);
  const fmtRM = (v) => (v > 0 && v < 0.01 ? "< RM0.01" : `RM${(v || 0).toFixed(2)}`);
  const fmtTok = (n) => (n >= 1e6 ? `${(n / 1e6).toFixed(1)}j` : n >= 1e3 ? `${(n / 1e3).toFixed(1)}k` : String(n || 0));
  return { rm, totals, level, fmtRM, fmtTok };
});
