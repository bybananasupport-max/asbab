import { describe, it, expect } from "vitest";
import S from "../www/shortcuts.js";

describe("moon shortcuts (Phase 7.4)", () => {
  it("default list has 10 shortcuts, including Tangkap", () => {
    const d = S.defaults();
    expect(d).toHaveLength(10);
    expect(d.map(S.key)).toContain("telefon:tangkap");
  });
  it("reads the old Phase 4 format", () => {
    const n = S.normalize([{ id: "tutup", on: true }, { id: "chat", on: true }, { id: "kamera", on: false }, { id: "lampu", on: true }, { id: "projek", on: true }]);
    expect(n.map(S.key)).toEqual(["halaman:chat", "telefon:lampu"]);
    expect(S.normalize([])).toHaveLength(10);
  });
  it("keeps valid unique items, max 10", () => {
    const many = Array.from({ length: 14 }, (_, i) => ({ jenis: "arahan", id: `a${i}`, teks: `a${i}`, label: `a${i}` }));
    expect(S.normalize(many)).toHaveLength(10);
    expect(S.normalize([{ jenis: "halaman", id: "chat" }, { jenis: "halaman", id: "chat" }, { jenis: "halaman", id: "palsu" }, { jenis: "jahat", id: "x" }]).map(S.key)).toEqual(["halaman:chat"]);
  });
  it("move, add (no duplicates, max 10) and remove", () => {
    const d = S.defaults();
    expect(S.move(d, 0, 2).map(S.key).slice(0, 3)).toEqual(["halaman:chat", "halaman:hari", "telefon:suara"]);
    expect(S.add(d, { jenis: "halaman", id: "belanja", label: "Belanja" }).ok).toBe(false);
    const nine = S.remove(d, 0);
    const r = S.add(nine, { jenis: "halaman", id: "belanja", label: "Belanja" }, 1);
    expect(r.ok).toBe(true);
    expect(S.key(r.list[1])).toBe("halaman:belanja");
    expect(S.add(r.list, { jenis: "halaman", id: "chat", label: "Chat" }).ok).toBe(false);
  });
  it("routes inside Asbab", () => {
    expect(S.route({ jenis: "subjek", projectId: "p1", subjectId: "s1" })).toBe("#/project/p1/subjek/s1");
    expect(S.route({ jenis: "telefon", id: "kamera" })).toBeNull();
  });
});
