# Trial only: serves the test films with byte ranges, which players ask for and http.server does not know.
import functools, http.server, os, re, sys


class Films(http.server.SimpleHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    extensions_map = {".mp4": "video/mp4", ".mkv": "video/x-matroska", "": "application/octet-stream"}

    def do_GET(self): self.give(True)

    def do_HEAD(self): self.give(False)

    def give(self, body):
        path = self.translate_path(self.path)
        if not os.path.isfile(path): return self.send_error(404)
        size = os.path.getsize(path)
        first, last, code = 0, size - 1, 200
        asked = re.match(r"bytes=(\d*)-(\d*)$", self.headers.get("Range", ""))
        if asked and (asked[1] or asked[2]):
            code = 206
            if asked[1]:
                first = int(asked[1])
                if asked[2]: last = min(int(asked[2]), last)
            else: first = max(0, size - int(asked[2]))
            if first > last:
                self.send_response(416); self.send_header("Content-Range", f"bytes */{size}"); self.send_header("Content-Length", "0")
                return self.end_headers()
        self.send_response(code)
        self.send_header("Content-Type", self.guess_type(path))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(last - first + 1))
        if code == 206: self.send_header("Content-Range", f"bytes {first}-{last}/{size}")
        self.end_headers()
        if not body: return
        with open(path, "rb") as film:
            film.seek(first); left = last - first + 1
            while left > 0:
                piece = film.read(min(left, 262144))
                if not piece: break
                try: self.wfile.write(piece)
                except (BrokenPipeError, ConnectionResetError): self.close_connection = True; return
                left -= len(piece)


http.server.ThreadingHTTPServer(("127.0.0.1", int(sys.argv[2])), functools.partial(Films, directory=sys.argv[1])).serve_forever()
