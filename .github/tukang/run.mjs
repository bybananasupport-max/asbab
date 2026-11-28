// Tukang Asbab: reads the issue Asbab opened, then loops: plan, change code, build and test, up to 3 rounds.
// Success: commit to the request's own branch (never main), open a pull request and start the test APK build.
// Failure: stop and report in the issue in plain Malay. Started only by the repo owner (see tukang.yml).
import { execSync } from "node:child_process";
import { readFileSync, writeFileSync, mkdirSync, existsSync, statSync } from "node:fs";
import { dirname } from "node:path";
import * as core from "./core.mjs";
import { pick } from "./agents/index.mjs";

const env = process.env;
const repo = env.GITHUB_REPOSITORY;
const issueNo = Number(env.ISSUE_NUMBER);
const sh = (cmd, cwd = ".") => execSync(cmd, { cwd, stdio: ["ignore", "pipe", "pipe"], encoding: "utf8", maxBuffer: 64 * 1024 * 1024 });
const gh = async (method, path, body) => {
  const r = await fetch(`https://api.github.com${path}`, {
    method, headers: { authorization: `Bearer ${env.GITHUB_TOKEN}`, accept: "application/vnd.github+json", "content-type": "application/json", "user-agent": "asbab-tukang" },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await r.text();
  if (!r.ok) throw new Error(`GitHub ${method} ${path}: ${r.status} ${text.slice(0, 300)}`);
  return text ? JSON.parse(text) : null;
};
let agentRef = null;
const comment = (body) => gh("POST", `/repos/${repo}/issues/${issueNo}/comments`, { body });

async function main() {
  const issue = await gh("GET", `/repos/${repo}/issues/${issueNo}`);
  const req = core.parseIssue(issue.body);
  if (!req.id || !core.Upgrade.safeBranch(req.branch)) { await comment("🤖 Tukang Asbab: issue ini bukan permintaan Asbab yang sah (tiada nombor permintaan atau branch)."); return; }
  const fix = core.parseFix(env.FIX_TEXT || "");
  const agent = pick(env.TUKANG_EJEN || "gemini", env);
  agentRef = agent;
  const model = await agent.model();
  const info = () => agent.report || { main: model, used: [model], switches: [] };

  // Work on the request's own branch; continue it when fixing.
  sh("git config user.name 'Tukang Asbab'"); sh("git config user.email 'tukang-asbab@users.noreply.github.com'");
  let exists = false;
  try { sh(`git fetch origin ${req.branch}`); exists = true; } catch { /* new branch */ }
  sh(exists ? `git checkout -B ${req.branch} origin/${req.branch}` : `git checkout -B ${req.branch} origin/main`);

  const task = `${req.text}${fix ? `\n\nPembetulan yang Amin minta:\n${fix}` : ""}`;
  const usage = { i: 0, o: 0 };
  const ask = async (prompt, maxTokens) => { const r = await agent.ask({ system: core.SYSTEM, prompt, maxTokens }); usage.i += r.i; usage.o += r.o; return r.text; };
  const all = core.candidateFiles(sh("git ls-files").split("\n").filter(Boolean));
  const paths = core.parsePick(await ask(core.pickPrompt(task, all), 2000), all);
  const read = (p) => (existsSync(p) && statSync(p).size < core.MAX_FILE_BYTES ? readFileSync(p, "utf8") : "");

  const rounds = [];
  let previous = "";
  let summary = "";
  for (let round = 1; round <= core.MAX_ROUNDS; round++) {
    const current = [...new Set([...paths, ...rounds.flatMap((r) => r.changed || [])])].map((p) => ({ path: p, content: read(p) }));
    const reply = await ask(core.editPrompt(task, current, previous), 60000);
    const parsed = core.parseFiles(reply);
    const chk = core.checkEdits(parsed.files);
    const r = { round, blocked: chk.blocked, changed: chk.allowed.map((f) => f.path), noFiles: !parsed.files.length };
    rounds.push(r);
    if (!chk.ok || r.noFiles) {
      r.error = !chk.ok ? `Fail dilarang: ${chk.blocked.join(", ")}. Jangan ubah fail itu.` : "Tiada blok === FILE === dalam jawapan.";
      previous = r.error;
      continue;
    }
    for (const f of chk.allowed) { mkdirSync(dirname(f.path), { recursive: true }); writeFileSync(f.path, f.content); }
    summary = parsed.summary || summary;
    // Build and test; the first failing step's output goes back to the model.
    const changedAll = [...new Set(rounds.flatMap((x) => x.changed))];
    let failed = null;
    for (const step of core.testPlan(changedAll)) {
      try { sh(step.cmd, step.cwd); } catch (e) { failed = { step, out: `${e.stdout || ""}\n${e.stderr || ""}` }; break; }
    }
    if (!failed) { r.ok = true; break; }
    r.failedStep = failed.step.name;
    r.error = failed.out.slice(-8000);
    previous = `${failed.step.name} gagal:\n${r.error}`;
  }

  if (!rounds.some((r) => r.ok)) {
    sh("git reset --hard && git clean -fd -e node_modules");
    await comment(core.failureReport(rounds, info()));
    await gh("POST", `/repos/${repo}/issues/${issueNo}/labels`, { labels: ["tukang-gagal"] }).catch(() => {});
    return;
  }

  const changed = [...new Set(rounds.flatMap((r) => r.changed))];
  sh(`git add -- ${changed.map((p) => JSON.stringify(p)).join(" ")}`);
  sh(`git commit -m ${JSON.stringify(`Asbab: ${summary || issue.title}\n\nPermintaan Asbab #${req.id} (issue #${issueNo}), tukang ${agent.name} (${core.modelsText(info(), model)}).`)}`);
  sh(`git push origin HEAD:refs/heads/${req.branch}`);
  const owner = repo.split("/")[0];
  let pr = (await gh("GET", `/repos/${repo}/pulls?state=open&head=${encodeURIComponent(`${owner}:${req.branch}`)}`))[0];
  const body = `${summary}\n\nRisiko: **${req.risk}**. Tukang: ${agent.name} (${core.modelsText(info(), model)}), ${rounds.length} pusingan.${info().switches?.length ? ` Pertukaran: ${info().switches.join("; ")}.` : ""}\n\nCloses #${issueNo}\n\n(Permintaan Asbab #${req.id})\n${core.costMarker(usage, core.modelsText(info(), model))}`;
  if (!pr) pr = await gh("POST", `/repos/${repo}/pulls`, { head: req.branch, base: "main", title: `Asbab: ${issue.title.replace(/^Asbab:\s*/, "")}`, body });
  else await gh("PATCH", `/repos/${repo}/pulls/${pr.number}`, { body });
  // Pull requests opened by this workflow do not start other workflows, so start the test APK build directly.
  await gh("POST", `/repos/${repo}/actions/workflows/android.yml/dispatches`, { ref: req.branch, inputs: { pr: String(pr.number) } });
  await comment(core.successComment(pr.html_url, summary, rounds.length, usage, info()));
}

main().catch(async (e) => {
  console.error(e);
  const models = core.modelLine(agentRef?.report);
  try { await comment(`🤖 Tukang Asbab terhenti kerana ralat: ${String(e.message || e).slice(0, 800)}\n\n${models ? `${models}\n\n` : ""}Tiada apa yang ditulis ke main.`); } catch { /* nothing more to do */ }
  process.exit(1);
});
