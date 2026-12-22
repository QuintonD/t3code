// A second client, sharing nothing with the watch code: makes the project, then counts what really exists.
// oracle.mjs skew <base>: what the real server says to a proof that is 1000 s old
// oracle.mjs setup <base> <code> <folder> <state file> | oracle.mjs count <state file> <threadId>... | oracle.mjs revoke <state file>
import fs from "node:fs"; import crypto from "node:crypto";
const [,, mode, ...a] = process.argv;
const call = async (s, method, path, body) => { const r = await fetch(s.base + path, { method, headers: { authorization: "Bearer " + s.token, "x-t3-orchestration-protocol": "2", ...(body ? { "content-type": "application/json" } : {}) }, body: body && JSON.stringify(body) }); const t = await r.text(); if (!r.ok) throw new Error(path + " " + r.status + " " + t.slice(0, 300)); return t ? JSON.parse(t) : null; };
if (mode === "setup") {
  const [base, code, folder, file] = a;
  const r = await fetch(base + "/oauth/token", { method: "POST", body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:token-exchange", subject_token: code, subject_token_type: "urn:t3:params:oauth:token-type:environment-bootstrap", requested_token_type: "urn:ietf:params:oauth:token-type:access_token" }) });
  const j = await r.json(); if (!j.access_token) throw new Error(JSON.stringify(j));
  const s = { base, token: j.access_token, projectId: "watch-" + crypto.randomUUID() };
  await call(s, "POST", "/api/projects/mutate", { type: "project.create", commandId: crypto.randomUUID(), projectId: s.projectId, title: "Watch check", workspaceRoot: folder, defaultModelSelection: { instanceId: "devReplay", model: "showcase" } });
  fs.writeFileSync(file, JSON.stringify(s), { mode: 0o600 }); console.log(s.projectId);
} else if (mode === "skew") {
  const { publicKey, privateKey } = crypto.generateKeyPairSync("ec", { namedCurve: "P-256" }); const { kty, crv, x, y } = publicKey.export({ format: "jwk" });
  const b = (v) => Buffer.from(JSON.stringify(v)).toString("base64url"), url = a[0] + "/oauth/token";
  const c = b({ typ: "dpop+jwt", alg: "ES256", jwk: { kty, crv, x, y } }) + "." + b({ jti: crypto.randomUUID(), htm: "POST", htu: url, iat: Math.floor(Date.now() / 1000) - 1000 });
  const r = await fetch(url, { method: "POST", headers: { dpop: c + "." + crypto.sign("sha256", Buffer.from(c), { key: privateKey, dsaEncoding: "ieee-p1363" }).toString("base64url") }, body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:token-exchange", subject_token: "x", subject_token_type: "urn:ietf:params:oauth:token-type:access_token", requested_token_type: "urn:ietf:params:oauth:token-type:access_token" }) });
  const t = await r.text(); console.log("clock skew:", r.status, t); if (r.status !== 401 || !t.includes('"time_window"')) process.exit(1);
  const http = await import("node:http"); const old = await new Promise((ok, no) => http.get(a[0] + "/ws?orchestrationProtocol=1", { headers: { connection: "Upgrade", upgrade: "websocket", "sec-websocket-version": "13", "sec-websocket-key": crypto.randomBytes(16).toString("base64") } }, r => { r.resume(); ok(r.statusCode); }).on("error", no));
  console.log("old protocol:", old); process.exit(old === 426 ? 0 : 1);
} else {
  const s = JSON.parse(fs.readFileSync(a[0]));
  if (mode === "code") { console.log((await call(s, "POST", "/api/auth/pairing-token", { scopes: a.slice(1) })).credential); process.exit(0); }
  if (mode === "model") { await call(s, "POST", "/api/voice/models/select", { modelId: a[1] }); console.log(JSON.stringify(await call(s, "GET", "/api/voice/status"))); process.exit(0); }
  if (mode === "revoke") console.log("revoked", JSON.stringify(await call(s, "POST", "/api/auth/clients/revoke-others")));
  else {
    const shell = await call(s, "GET", "/api/orchestration/shell"); const n = shell.threads.filter(t => t.projectId === s.projectId).length; let bad = n === a.length - 1 ? 0 : 1; console.log("threads in project", n, "expected", a.length - 1);
    const sent = JSON.parse(fs.readFileSync(process.env.SENT));
    for (const id of a.slice(1)) { const t = await call(s, "GET", `/api/orchestration/threads/${id}/bounded`).catch(e => ({ error: e.message })); const p = t.projection ?? t; const u = (p.messages ?? []).filter(m => m.role === "user"); const want = sent[id], title = want.trim().replace(/\s+/g, " ").slice(0, 50).replace(/[\ud800-\udbff]$/, "").trim();
      if (u.length !== 1 || p.runs?.length !== 1 || u[0].text !== want.trim() || p.thread?.title !== title) { bad++; console.log("WRONG", id); }
      console.log(id.slice(0, 8), JSON.stringify(t.error ?? { userMessages: u.length, text: u[0]?.text, title: p.thread?.title, mode: p.thread?.runtimeMode, runs: (p.runs ?? []).map(r => r.status) })); }
    console.log(bad ? "COUNT FAILED" : "COUNT OK"); process.exitCode = bad ? 1 : 0;
  }
}
