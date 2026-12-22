"""slow-link.py <listen port> <target port> <bytes per second> [bytes until it dies]: passes TCP on; only what the client sends is slow."""
import socket, sys, threading, time
listen, target, rate, *dies = map(int, sys.argv[1:])
def pump(a, b, slow):
    try:
        sent = 0
        while data := a.recv(rate // 10 if slow else 65536):
            b.sendall(data); sent += len(data)
            if slow and dies and sent > dies[0]: time.sleep(1000)
            if slow: time.sleep(len(data) / rate)
        b.shutdown(socket.SHUT_WR)
    except OSError: pass
s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 8192)  # like a radio link, holds little itself
s.bind(("127.0.0.1", listen)); s.listen()
while True:
    c, _ = s.accept(); t = socket.create_connection(("127.0.0.1", target))
    threading.Thread(target=pump, args=(c, t, True), daemon=True).start(); threading.Thread(target=pump, args=(t, c, False), daemon=True).start()
