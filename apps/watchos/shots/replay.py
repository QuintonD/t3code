# replay.py <recorded.json>: answers the watch app in the simulator with what record.mjs kept.
import http.server, json, sys
kept = json.load(open(sys.argv[1]))
class Handler(http.server.BaseHTTPRequestHandler):
    def answer(self, key):
        body = json.dumps(kept[key]).encode() if key in kept else b"{}"
        self.send_response(200 if key in kept else 404); self.send_header("content-type", "application/json"); self.send_header("content-length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_GET(self): self.answer("GET " + self.path.split("?")[0])
    def do_POST(self): self.answer("rpc " + json.loads(self.rfile.read(int(self.headers["content-length"]))).get("tag", ""))
    def log_message(self, *_): pass
http.server.ThreadingHTTPServer(("127.0.0.1", 8099), Handler).serve_forever()
