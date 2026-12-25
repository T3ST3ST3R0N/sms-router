from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
import sys


class Hook(BaseHTTPRequestHandler):
    def do_POST(self):
        data = self.rfile.read(int(self.headers['Content-Length']))
        with Path(sys.argv[1]).open('ab') as out:
            out.write(data + b'\n')
        self.send_response(204)
        self.end_headers()


HTTPServer(('127.0.0.1', 8787), Hook).serve_forever()
