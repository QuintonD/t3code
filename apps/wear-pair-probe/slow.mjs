// slow.mjs <key.pem> <cert.pem> <first port>: a stand-in environment that answers "<http version> <sha256 of the audio>".
// HTTP/1.1 on port+0 and TLS with HTTP/2 or 1.1 on port+1, both behind slow-link.py.
import http from "node:http"; import http2 from "node:http2"; import fs from "node:fs"; import crypto from "node:crypto";
const [,, key, cert, port] = process.argv;
const handle = (q, s) => { const parts = []; q.on("data", d => parts.push(d)); q.on("end", () => {
  const body = Buffer.concat(parts); s.setHeader("content-type", "application/json");
  if (q.url === "/.well-known/t3/environment") return s.end(JSON.stringify({ environmentId: "slow", capabilities: { voicePcm16: true } }));
  if (q.url === "/api/voice/status") return s.end(JSON.stringify({ supported: true, state: "ready" }));
  const skip = 4 + (body.readUInt32LE(0) & 0x7fffffff);
  s.end(JSON.stringify({ text: q.httpVersion + " " + crypto.createHash("sha256").update(body.subarray(skip)).digest("hex") })); }); };
http.createServer(handle).listen(+port, "127.0.0.1");
http2.createSecureServer({ key: fs.readFileSync(key), cert: fs.readFileSync(cert), allowHTTP1: true }, handle).listen(+port + 1, "127.0.0.1");
