// Phase 7.6: Tukang that never started, Cuba semula, the same request twice, Padam and Batal.
import { describe, it, expect, beforeEach, afterEach, vi } from "vitest";
import U from "../www/upgrade.js";
import Store from "../www/store.js";
import LocalApi from "../www/localapi.js";
import { fakeGitHub } from "./fakegithub.js";

const T0 = Date.parse("2026-11-28T14:00:00Z");
const MIN = 60_000;
const spec = '<<SPEK>>{"tajuk":"Tukar ucapan","ringkas":"Ucapan baharu","senarai":["Lihat Hari Ini"],"risiko":"sederhana","baharu":"Ucapan baharu"}';
const run = (n, over = {}) => ({ id: 500 + n, display_title: `Tukang issue #${n}`, status: "completed", conclusion: "success", created_at: new Date(T0 + MIN).toISOString(), html_url: `https://github.com/x/actions/runs/${500 + n}`, run_number: 7, ...over });

describe("stuck Tukang (pure rules)", () => {
  const r = { stage: "bekerja", agent: "gemini", startedAt: T0, issue: { number: 18 } };
  it("no run within 10 minutes is stuck, with a plain reason", () => {
    expect(U.stuckOf(r, [], T0 + 9 * MIN)).toBeNull();
    expect(U.stuckOf(r, [], T0 + 11 * MIN).sebab).toContain("tak bermula dalam 10 minit");
    // Runs of other issues and skipped runs (ordinary comments) do not count.
    expect(U.stuckOf(r, [run(17), run(18, { conclusion: "skipped" })], T0 + 11 * MIN).sebab).toContain("tak bermula");
  });
  it("a run still going is fine; a finished run without a pull request is stuck", () => {
    expect(U.stuckOf(r, [run(18, { status: "in_progress", conclusion: null })], T0 + 60 * MIN)).toBeNull();
    expect(U.stuckOf(r, [run(18)], T0 + 2 * MIN)).toMatchObject({ sebab: expect.stringContaining("tiada pull request"), run: { id: 518 } });
    expect(U.stuckOf(r, [run(18, { conclusion: "failure" })], T0 + 2 * MIN).sebab).toContain("ralat");
    expect(U.stuckOf(r, [run(18)], T0 + 2 * MIN, { failed: true }).sebab).toContain("3 pusingan");
    expect(U.stuckOf({ ...r, pr: { number: 3 } }, [], T0 + 60 * MIN)).toBeNull();
  });
  it("after Cuba semula only newer runs count", () => {
    const again = { ...r, retriedAt: T0 + 30 * MIN };
    expect(U.stuckOf(again, [run(18)], T0 + 31 * MIN)).toBeNull();
    expect(U.stuckOf(again, [run(18)], T0 + 41 * MIN).sebab).toContain("tak bermula");
  });
});

describe("duplicates and forbidden .github (pure rules)", () => {
  it("finds the same unfinished request and marks the newer copies", () => {
    const reqs = [
      { id: "c", text: "Tukar ucapan Hari Ini", stage: "spesifikasi", createdAt: 3 },
      { id: "b", text: "tukar  ucapan hari ini.", stage: "spesifikasi", createdAt: 2 },
      { id: "a", text: "Tukar ucapan Hari Ini", stage: "bekerja", createdAt: 1 },
      { id: "z", text: "Lain", stage: "ditolak", createdAt: 0 },
    ];
    expect(U.findDuplicate(reqs, "TUKAR ucapan hari ini").id).toBe("c");
    expect(U.findDuplicate(reqs, "Lain")).toBeNull();
    expect([...U.duplicateIds(reqs)].sort()).toEqual(["b", "c"]);
  });
  it("nothing under .github can be changed by Asbab", () => {
    for (const f of [".github/workflows/android.yml", ".github/dependabot.yml", ".github/tukang/run.mjs"]) expect(U.checkFiles([f]).ok, f).toBe(false);
    expect(U.canCancel({ stage: "ujian" })).toBe(true);
    expect(U.canCancel({ stage: "dipasang" })).toBe(false);
  });
});

describe("Tukang requests through the local API", () => {
  let store;
  beforeEach(() => { vi.useFakeTimers(); vi.setSystemTime(T0); store = Store.createStore(Store.memoryBackend()); });
  afterEach(() => vi.useRealTimers());
  const setup = () => {
    const gh = fakeGitHub({ "app/www/app.js": "lama" });
    const a = LocalApi.createLocalApi({ store, clock: () => new Date(T0), version: "0.1.42", secrets: async () => ({ gemini: true, github: true }), githubRequest: gh.request });
    return { gh, a: async (...x) => { if (!booted) { booted = true; await a("bootstrap"); } return a(...x); } };
  };
  let booted = false;
  beforeEach(() => { booted = false; });
  const create = async (a, text = "Tukar ucapan Hari Ini") => (await a("minta/asbab", { method: "POST", body: { text, specRaw: spec } }));

  it("a label GitHub dropped is added again, so Tukang starts", async () => {
    const { gh, a } = setup();
    gh.repo.dropLabels = true;
    const { request } = await create(a);
    const r = (await a(`minta/asbab/${request.id}/teruskan`, { method: "POST" })).request;
    expect(r).toMatchObject({ stage: "bekerja", mula: "label" });
    expect(gh.repo.issues[0].labels).toEqual(["asbab-tukang"]);
    expect(gh.repo.dispatches).toEqual([]);
  });

  it("when the label cannot be added, Asbab starts the workflow directly (Actions permission only)", async () => {
    const { gh, a } = setup();
    gh.repo.dropLabels = true; gh.repo.labelsBlocked = true;
    const { request } = await create(a);
    const r = (await a(`minta/asbab/${request.id}/teruskan`, { method: "POST" })).request;
    expect(r.mula).toBe("terus");
    expect(gh.repo.dispatches).toEqual([{ ref: "main", inputs: { issue: "100" } }]);
    // A fix request then also goes through the workflow directly, with the text.
    await a(`minta/asbab/${request.id}/pembetulan`, { method: "POST", body: { text: "Huruf besar" } });
    expect(gh.repo.dispatches[1]).toEqual({ ref: "main", inputs: { issue: "100", pembetulan: "/tukang pembetulan\n\nHuruf besar" } });
  });

  it("no run after 10 minutes: Tersekat with a reason, then Cuba semula on the same issue", async () => {
    const { gh, a } = setup();
    const { request } = await create(a);
    await a(`minta/asbab/${request.id}/teruskan`, { method: "POST" });
    vi.setSystemTime(T0 + 5 * MIN);
    expect((await a(`minta/asbab/${request.id}/semak`, { method: "POST" })).request.stage).toBe("bekerja");
    vi.setSystemTime(T0 + 11 * MIN);
    const s = (await a(`minta/asbab/${request.id}/semak`, { method: "POST" })).request;
    expect(s.stage).toBe("tersekat");
    expect(s.tersekat.sebab).toContain("tak bermula");
    const again = (await a(`minta/asbab/${request.id}/cubasemula`, { method: "POST" })).request;
    expect(again).toMatchObject({ stage: "bekerja", tersekat: null, retriedAt: T0 + 11 * MIN });
    expect(gh.repo.issues).toHaveLength(1); // no second issue
    expect(gh.repo.dispatches).toEqual([{ ref: "main", inputs: { issue: "100" } }]);
    // The run ends without a pull request.
    gh.repo.tukangRuns.push(run(100, { created_at: new Date(T0 + 12 * MIN).toISOString() }));
    vi.setSystemTime(T0 + 14 * MIN);
    const done = (await a(`minta/asbab/${request.id}/semak`, { method: "POST" })).request;
    expect(done).toMatchObject({ stage: "tersekat", tersekat: { sebab: expect.stringContaining("tiada pull request"), run: { id: 600 } } });
  });

  it("the same request is not created twice; copies can be deleted", async () => {
    const { a } = setup();
    const first = await create(a);
    const second = await create(a, "tukar ucapan hari ini");
    expect(second).toMatchObject({ duplicate: true, request: { id: first.request.id } });
    expect((await a("minta/asbab")).requests).toHaveLength(1);
    await a(`minta/asbab/${first.request.id}`, { method: "DELETE" });
    expect((await a("minta/asbab")).requests).toHaveLength(0);
  });

  it("a card still working on GitHub is only deleted after confirmation", async () => {
    const { a } = setup();
    const { request } = await create(a);
    await a(`minta/asbab/${request.id}/teruskan`, { method: "POST" });
    await expect(a(`minta/asbab/${request.id}`, { method: "DELETE" })).rejects.toThrow("Batal");
    await a(`minta/asbab/${request.id}`, { method: "DELETE", body: { force: true } });
    expect((await a("minta/asbab")).requests).toHaveLength(0);
  });

  it("Teruskan pressed twice at once opens one issue", async () => {
    const { gh, a } = setup();
    const { request } = await create(a);
    const both = await Promise.allSettled([a(`minta/asbab/${request.id}/teruskan`, { method: "POST" }), a(`minta/asbab/${request.id}/teruskan`, { method: "POST" })]);
    expect(both.filter((x) => x.status === "fulfilled")).toHaveLength(1);
    expect(gh.repo.issues).toHaveLength(1);
  });

  it("Batal stops the runs, closes the issue and pull request, deletes the branch and stops checking", async () => {
    const { gh, a } = setup();
    const { request } = await create(a);
    const r = (await a(`minta/asbab/${request.id}/teruskan`, { method: "POST" })).request;
    gh.repo.tukangRuns.push(run(100, { status: "in_progress", conclusion: null }));
    gh.repo.refs[r.branch] = "c0";
    gh.repo.pulls.push({ number: 1, html_url: "https://github.com/x/pull/1", head: r.branch, base: "main", state: "open" });
    gh.repo.runs.push({ id: 900, status: "in_progress", head_branch: r.branch });
    await a(`minta/asbab/${request.id}/semak`, { method: "POST" }); // finds the pull request
    const x = await a(`minta/asbab/${request.id}/batal`, { method: "POST" });
    expect(x.request).toMatchObject({ stage: "ditolak", batal: { dari: "dibina", amaran: [] } });
    expect(gh.repo.cancelled.sort()).toEqual([600, 900]);
    expect(gh.repo.pulls[0].state).toBe("closed");
    expect(gh.repo.issues[0].state).toBe("closed");
    expect(gh.repo.comments.filter((c) => c.body === "Dibatalkan oleh Amin")).toHaveLength(2);
    expect(gh.repo.deletedBranches).toEqual([r.branch]);
    // Checking stops at once: nothing more is asked from GitHub and the stage stays cancelled.
    const calls = gh.repo.cancelled.length;
    expect((await a(`minta/asbab/${request.id}/semak`, { method: "POST" })).request.stage).toBe("ditolak");
    expect(gh.repo.cancelled.length).toBe(calls);
    await expect(a(`minta/asbab/${request.id}/batal`, { method: "POST" })).rejects.toThrow("selesai");
  });

  it("Batal on a spec that never reached GitHub touches nothing there", async () => {
    const { gh, a } = setup();
    const { request } = await create(a);
    expect((await a(`minta/asbab/${request.id}/batal`, { method: "POST" })).request.stage).toBe("ditolak");
    expect(gh.repo.comments).toEqual([]);
    expect(gh.repo.deletedBranches).toEqual([]);
  });
});

describe("Sembang Asbab sendiri: the AI arranges requests and reports status", () => {
  let store;
  beforeEach(() => { store = Store.createStore(Store.memoryBackend()); });
  const clock = () => new Date("2026-11-28T06:00:00Z");

  it("always goes to the second brain, with the request tools and the running requests", async () => {
    const a = LocalApi.createLocalApi({ store, version: "0.1.42", clock, secrets: async () => ({ gemini: true }) });
    await a("bootstrap");
    await a("minta/asbab", { method: "POST", body: { text: "Tukar ucapan Hari Ini", specRaw: spec } });
    // This text would be saved by the own brain in other chats; here the AI answers it.
    const d = await a("chat", { method: "POST", body: { roomId: "p-asbab", text: "belanja RM5 nasi lemak" } });
    expect(d.needAI).toBe(true);
    expect(d.tools).toBe(true);
    expect(d.context.system).toContain("<<MINTA>>");
    expect(d.context.system).toContain('"Tukar ucapan" (Spesifikasi)');
    expect(d.context.system).not.toContain("<<HANTAR>>");
    expect((await a("notes")).notes).toHaveLength(0);
  });

  it("<<MINTA>> in an answer becomes a request card linked to the message", async () => {
    const a = LocalApi.createLocalApi({ store, version: "0.1.42", clock, secrets: async () => ({ gemini: true }) });
    await a("bootstrap");
    const fin = await a("chat/finish", { method: "POST", body: { roomId: "p-asbab", text: 'Baik, aku susun.\n<<MINTA>>{"permintaan":"Tambah butang kongsi dalam Catatan"}', provider: "gemini" } });
    expect(fin.message.text).toBe("Baik, aku susun.");
    expect(fin.message.minta).toEqual({ projectId: "asbab", permintaan: "Tambah butang kongsi dalam Catatan" });
    const { request } = await a("minta/asbab", { method: "POST", body: { text: fin.message.minta.permintaan, specRaw: spec } });
    expect(request.stage).toBe("spesifikasi"); // nothing runs before Teruskan
    const linked = await a("chat/minta", { method: "POST", body: { roomId: "p-asbab", msgId: fin.message.id, id: request.id } });
    expect(linked.message.minta.id).toBe(request.id);
    // Only Asbab sendiri reads <<MINTA>>; the main chat leaves it alone.
    const other = await a("chat/finish", { method: "POST", body: { roomId: "utama", text: 'x\n<<MINTA>>{"permintaan":"y"}' } });
    expect(other.message.minta).toBeUndefined();
  });

  it("status_permintaan explains each request, including why it is stuck", async () => {
    const a = LocalApi.createLocalApi({ store, version: "0.1.42", clock, secrets: async () => ({ gemini: true }) });
    await a("bootstrap");
    const { request } = await a("minta/asbab", { method: "POST", body: { text: "Tukar ucapan Hari Ini", specRaw: spec } });
    const list = await store.get("minta:asbab");
    Object.assign(list[0], { stage: "tersekat", tersekat: { sebab: "Tukang tak bermula dalam 10 minit." }, issue: { number: 18 } });
    await store.put("minta:asbab", list);
    const r = await a("alat", { method: "POST", body: { alat: "status_permintaan", args: {} } });
    expect(r.hasil[0]).toMatchObject({ project: "Asbab sendiri", tajuk: "Tukar ucapan", tahap: "Tersekat", sebabTersekat: expect.stringContaining("10 minit"), issue: 18 });
    expect(request.id).toBeTruthy();
  });
});

describe("parseRequest", async () => {
  const Tools = (await import("../www/tools.js")).default;
  it("reads the request line and removes it from the answer", () => {
    expect(Tools.parseRequest('Ok\n<<MINTA>>{"permintaan":"Tukar warna"}')).toEqual({ minta: { permintaan: "Tukar warna" }, text: "Ok" });
    expect(Tools.parseRequest("<<MINTA>>{rosak}").minta).toBeNull();
    expect(Tools.parseRequest("tiada").minta).toBeNull();
  });
  it("tools are only for data not in the context", () => {
    expect(Tools.TOOL_PROMPT).toContain("HANYA bila");
    expect(Tools.ASBAB_PROMPT).toContain("tak boleh lulus");
  });
});

describe("answer timing (Phase 7.6)", () => {
  it("keeps seconds to the first words and to the end on the answer", async () => {
    const store = Store.createStore(Store.memoryBackend());
    const a = LocalApi.createLocalApi({ store, version: "0.1.42", clock: () => new Date("2026-11-28T06:00:00Z") });
    await a("bootstrap");
    const fin = await a("chat/finish", { method: "POST", body: { roomId: "utama", text: "Hai", provider: "gemini", masa: { mula: 1234.4, siap: 4021 } } });
    expect(fin.message.masa).toEqual({ mula: 1234, siap: 4021 });
    const parts = await a("chat/finish", { method: "POST", body: { roomId: "utama", text: "Hai", masa: { mula: 1200, siap: 5600, bahagian: ["Gemini gagal 14.2s", "alat 0.8s", "OpenAI mula 1.2s · siap 3.5s"] } } });
    expect(parts.message.masa.bahagian).toEqual(["Gemini gagal 14.2s", "alat 0.8s", "OpenAI mula 1.2s · siap 3.5s"]);
    const none = await a("chat/finish", { method: "POST", body: { roomId: "utama", text: "Hai", masa: { siap: "x" } } });
    expect(none.message.masa).toBeUndefined();
  });
});
