import http.client
import json
import threading
import unittest
from unittest import mock
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from tools import pair

FINGERPRINT = bytes(range(32))
TOKEN = pair.encode(bytes(range(32, 64)))


class Upstream(BaseHTTPRequestHandler):
    seen = []

    def do_GET(self):
        self.reply({"data": [{"id": "demo-model"}]})

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        self.reply({"echo": json.loads(body)["model"]})

    def reply(self, value):
        Upstream.seen.append((self.command, self.path, self.headers.get("Authorization")))
        body = json.dumps(value).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):
        pass


class PairingCodeTest(unittest.TestCase):
    def test_round_trip(self):
        code = pair.pairing_code("192.168.1.20", 8443, FINGERPRINT, TOKEN)
        self.assertTrue(code.startswith("freedive-pair:1:192.168.1.20:8443:"))
        self.assertEqual(("192.168.1.20", 8443, FINGERPRINT, TOKEN), pair.parse_code(code))

    def test_private_addresses_only(self):
        for host in ("10.0.0.2", "172.31.255.1", "192.168.0.10", "169.254.3.4", "100.64.0.5", "100.127.1.1"):
            self.assertTrue(pair.private_host(host), host)
        for host in ("8.8.8.8", "100.128.0.1", "172.32.0.1", "127.0.0.1", "192.168.01.2", "localhost",
                     "fd00::1", "192.168.1", ""):
            self.assertFalse(pair.private_host(host), host)

    def test_malformed_codes(self):
        good = pair.pairing_code("10.0.0.2", 8443, FINGERPRINT, TOKEN)
        for code in (
            "", good.replace("freedive-pair:1:", "freedive-pair:2:"), good + ":extra", good[:-1],
            good.replace("10.0.0.2", "203.0.113.9"), good.replace(":8443:", ":08443:"),
            good.replace(":8443:", ":70000:"), good.replace(TOKEN, TOKEN[:-1] + "="),
        ):
            with self.assertRaises(ValueError, msg=code):
                pair.parse_code(code)

    def test_qr_sizes(self):
        code = pair.pairing_code("192.168.100.200", 65535, FINGERPRINT, TOKEN)
        self.assertEqual(41, len(pair.qr_matrix(code.encode())))
        self.assertEqual(21, len(pair.qr_matrix(b"freedive")))

    def test_upstream_must_be_local_http(self):
        self.assertEqual("http://127.0.0.1:11434", pair.check_upstream("http://127.0.0.1:11434"))
        for url in ("https://127.0.0.1:11434", "http://192.168.1.5:11434", "http://127.0.0.1"):
            with self.assertRaises(SystemExit):
                pair.check_upstream(url)


class ProxyTest(unittest.TestCase):
    def setUp(self):
        Upstream.seen.clear()
        quiet = mock.patch.object(pair.Proxy, "log_message")
        quiet.start()
        self.addCleanup(quiet.stop)
        self.upstream = ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        self.proxy = pair.PairServer(("127.0.0.1", 0), TOKEN, f"http://127.0.0.1:{self.upstream.server_port}")
        for server in (self.upstream, self.proxy):
            threading.Thread(target=server.serve_forever, daemon=True).start()

    def tearDown(self):
        for server in (self.upstream, self.proxy):
            server.shutdown()
            server.server_close()

    def send(self, method, path, token=TOKEN, body=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.proxy.server_port, timeout=5)
        headers = {"Content-Type": "application/json"}
        if token is not None:
            headers["Authorization"] = "Bearer " + token
        connection.request(method, path, body, headers)
        response = connection.getresponse()
        result = response.status, response.read()
        connection.close()
        return result

    def test_token_unlocks_models_and_chat(self):
        status, body = self.send("GET", "/v1/models")
        self.assertEqual(200, status)
        self.assertEqual("demo-model", json.loads(body)["data"][0]["id"])
        status, body = self.send("POST", "/v1/chat/completions", body=b'{"model":"demo-model"}')
        self.assertEqual((200, {"echo": "demo-model"}), (status, json.loads(body)))
        self.assertEqual([("GET", "/v1/models", None), ("POST", "/v1/chat/completions", None)], Upstream.seen)

    def test_missing_or_wrong_token_never_reaches_the_model(self):
        wrong = pair.encode(bytes(32))
        for token in (None, "", wrong, TOKEN + "x", TOKEN.lower()):
            self.assertEqual(401, self.send("POST", "/v1/chat/completions", token, b'{"model":"x"}')[0])
            self.assertEqual(401, self.send("GET", "/v1/models", token)[0])
        self.assertEqual([], Upstream.seen)

    def test_other_routes_are_refused(self):
        for method, path in (("GET", "/api/tags"), ("POST", "/api/pull"), ("GET", "/v1/models/../api"),
                             ("POST", "/v1/models"), ("DELETE", "/v1/models")):
            self.assertEqual(404, self.send(method, path, body=b"{}")[0], path)
        self.assertEqual([], Upstream.seen)


if __name__ == "__main__":
    unittest.main()
