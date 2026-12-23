// Stand-in for one computer that answers at two addresses. node server.mjs <folder>
// <folder>/fault: none, or reader (the code can only read). Writes "<port> <grant>" to <folder>/tokens for each token request.
// It proves the screen, not the wire format: wear-pair-probe/ui.sh does that against a real server.
import http from "node:http"; import fs from "node:fs"; import path from "node:path";
const dir = process.argv[2]; const fault = () => { try { return fs.readFileSync(path.join(dir, "fault"), "utf8").trim(); } catch { return "none"; } };
for (const port of [13901, 13902]) http.createServer((ask, reply) => {
  let body = ""; ask.on("data", (d) => { body += d; }).on("end", () => {
    const json = (value, code = 200) => { reply.writeHead(code, { "content-type": "application/json" }); reply.end(JSON.stringify(value)); };
    if (ask.url === "/.well-known/t3/environment") return json({ environmentId: "env-a", label: "Home server", orchestrationProtocolVersion: 2, capabilities: { accessTokenRenewal: true, voicePcm16: true } });
    if (ask.url === "/oauth/token") { fs.appendFileSync(path.join(dir, "tokens"), `${port} ${new URLSearchParams(body).get("subject_token")}\n`);
      return json({ access_token: "token-a", scope: fault() === "reader" ? "orchestration:read" : "orchestration:read orchestration:operate" }); }
    json({}, 404);
  });
}).listen(port, "127.0.0.1");
