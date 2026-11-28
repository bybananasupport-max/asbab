// Builder agents. Each one only has to answer a prompt: { ask({ system, prompt, maxTokens }) -> { text, i, o } }.
// The loop (read files, plan, change, build, test, up to 3 rounds, open a PR) is the same for every agent.
// To add another agent later (run-gemini-cli, Antigravity, @claude, Asbab Bridge), add a file here that exports
// create(env) and register it below; the workflow chooses with the TUKANG_EJEN variable.
import * as gemini from "./gemini.mjs";

export const AGENTS = { gemini };

export function pick(name, env) {
  const a = AGENTS[name || "gemini"];
  if (!a) throw new Error(`Ejen "${name}" belum disokong. Ada: ${Object.keys(AGENTS).join(", ")}`);
  return a.create(env);
}
