"""Share a model server on this computer with Freedive over a paired HTTPS connection."""
import argparse
import base64
import hashlib
import hmac
import http.client
import ipaddress
import os
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

PREFIX = "freedive-pair:1:"
ROUTES = {("GET", "/v1/models"), ("POST", "/v1/chat/completions")}
MAX_BODY = 8 * 1024 * 1024
NETWORKS = [ipaddress.ip_network(net) for net in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10"
)]
LOOPBACK = {"127.0.0.1", "localhost", "::1"}


def private_host(text):
    try:
        address = ipaddress.IPv4Address(text)
    except ValueError:
        return False
    return str(address) == text and any(address in net for net in NETWORKS)


def encode(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def decode(text, size):
    if len(text) != (size * 4 + 2) // 3 or not all(c.isalnum() or c in "-_" for c in text):
        raise ValueError("bad field")
    data = base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))
    if len(data) != size or encode(data) != text:
        raise ValueError("bad field")
    return data


def pairing_code(host, port, fingerprint, token):
    return f"{PREFIX}{host}:{port}:{encode(fingerprint)}:{token}"


def parse_code(code):
    """Return (host, port, fingerprint, token) or raise ValueError, using the app's rules."""
    if not code.startswith(PREFIX):
        raise ValueError("not a pairing code")
    parts = code[len(PREFIX):].split(":")
    if len(parts) != 4:
        raise ValueError("wrong number of fields")
    host, port, fingerprint, token = parts
    if not private_host(host):
        raise ValueError("address is not on a private network")
    if not port.isdigit() or port != str(int(port)) or not 0 < int(port) < 65536:
        raise ValueError("bad port")
    decode(token, 32)
    return host, int(port), decode(fingerprint, 32), token


def lan_address():
    # Connecting a UDP socket picks the outgoing interface without sending anything.
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
        try:
            probe.connect(("192.0.2.1", 9))
            return probe.getsockname()[0]
        except OSError:
            return None


def openssl():
    found = shutil.which("openssl")
    if found:
        return found
    for folder in (os.environ.get("ProgramFiles"), os.environ.get("ProgramFiles(x86)")):
        candidate = Path(folder or "/nonexistent", "Git", "usr", "bin", "openssl.exe")
        if candidate.exists():
            return str(candidate)
    return None


def certificate(folder):
    """Create a self-signed certificate once and return its paths and SHA-256 fingerprint."""
    cert, key = folder / "cert.pem", folder / "key.pem"
    if not (cert.exists() and key.exists()):
        tool = openssl()
        if tool is None:
            raise SystemExit(
                "Creating a certificate needs the openssl command. It comes with macOS, most Linux "
                "systems and Git for Windows. Install one of them and try again."
            )
        folder.mkdir(mode=0o700, parents=True, exist_ok=True)
        subprocess.run(
            [tool, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "3650",
             "-subj", "/CN=Freedive pairing", "-keyout", str(key), "-out", str(cert)],
            check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        key.chmod(0o600)
    der = ssl.PEM_cert_to_DER_cert(cert.read_text())
    return cert, key, hashlib.sha256(der).digest()


class Proxy(BaseHTTPRequestHandler):
    server_version = "freedive-pair"
    sys_version = ""
    timeout = 60

    def do_GET(self):
        self.forward()

    do_POST = do_PUT = do_PATCH = do_DELETE = do_OPTIONS = do_GET

    def refuse(self, status, message):
        body = ('{"error":{"message":"%s"}}' % message).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(body)
        self.close_connection = True

    def forward(self):
        # Read the bounded body first so a refusal reaches the phone instead of a reset connection.
        length = self.headers.get("Content-Length", "0" if self.command == "GET" else "")
        if "Transfer-Encoding" in self.headers or not length.isdigit():
            return self.refuse(411, "Length required")
        if int(length) > MAX_BODY:
            return self.refuse(413, "Too large")
        body = self.rfile.read(int(length)) if self.command == "POST" else None
        if self.command != "POST" and length != "0":
            self.rfile.read(int(length))
        expected = b"Bearer " + self.server.token.encode()
        if not hmac.compare_digest(self.headers.get("Authorization", "").encode(), expected):
            return self.refuse(401, "Pair again")
        if (self.command, self.path) not in ROUTES:
            return self.refuse(404, "Not available")
        headers = {"Accept-Encoding": "identity"}
        for name in ("Content-Type", "Accept"):
            if name in self.headers:
                headers[name] = self.headers[name]
        upstream = http.client.HTTPConnection(self.server.upstream.hostname, self.server.upstream.port, timeout=300)
        try:
            upstream.request(self.command, self.server.prefix + self.path, body, headers)
            response = upstream.getresponse()
        except OSError:
            upstream.close()
            return self.refuse(502, "Model server is not reachable")
        try:
            self.send_response(response.status)
            for name in ("Content-Type", "Content-Length"):
                if response.getheader(name):
                    self.send_header(name, response.getheader(name))
            self.send_header("Connection", "close")
            self.end_headers()
            self.close_connection = True
            while chunk := response.read1(65536):
                self.wfile.write(chunk)
                self.wfile.flush()
        finally:
            upstream.close()

    def log_message(self, format, *args):
        sys.stderr.write("%s %s\n" % (self.address_string(), format % args))


class PairServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, token, upstream, context=None):
        super().__init__(address, Proxy)
        self.token = token
        self.upstream = urlsplit(upstream)
        self.prefix = self.upstream.path.rstrip("/").removesuffix("/v1")
        if context is not None:
            self.socket = context.wrap_socket(self.socket, server_side=True, do_handshake_on_connect=False)

    def finish_request(self, request, client_address):
        if isinstance(request, ssl.SSLSocket):
            request.settimeout(Proxy.timeout)
            request.do_handshake()
        super().finish_request(request, client_address)

    def handle_error(self, request, client_address):
        error = sys.exc_info()[1]
        if isinstance(error, (ssl.SSLError, ConnectionError, TimeoutError)):
            sys.stderr.write("%s connection refused: %s\n" % (client_address[0], type(error).__name__))
        else:
            super().handle_error(request, client_address)


def check_upstream(url):
    parts = urlsplit(url)
    if parts.scheme != "http" or parts.hostname not in LOOPBACK or parts.query or parts.fragment:
        raise SystemExit("--upstream must be a plain http:// address on this computer, like http://127.0.0.1:11434")
    if parts.port is None:
        raise SystemExit("--upstream needs a port, like http://127.0.0.1:11434")
    return url


# QR code, byte mode, error correction level L, versions 1 to 10.
ECC_PER_BLOCK = [0, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18]
ECC_BLOCKS = [0, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4]


def gf_multiply(x, y):
    result = 0
    for i in reversed(range(8)):
        result = (result << 1) ^ ((result >> 7) * 0x11D)
        result ^= ((y >> i) & 1) * x
    return result


def reed_solomon(data, degree):
    divisor = [0] * (degree - 1) + [1]
    root = 1
    for _ in range(degree):
        for j in range(degree):
            divisor[j] = gf_multiply(divisor[j], root)
            if j + 1 < degree:
                divisor[j] ^= divisor[j + 1]
        root = gf_multiply(root, 0x02)
    result = [0] * degree
    for byte in data:
        factor = byte ^ result.pop(0)
        result.append(0)
        for i, coefficient in enumerate(divisor):
            result[i] ^= gf_multiply(coefficient, factor)
    return result


def raw_modules(version):
    result = (16 * version + 128) * version + 64
    if version >= 2:
        count = version // 7 + 2
        result -= (25 * count - 10) * count - 55
        if version >= 7:
            result -= 36
    return result


def alignment_positions(version, size):
    if version == 1:
        return []
    count = version // 7 + 2
    step = (version * 8 + count * 3 + 5) // (count * 4 - 4) * 2
    return [6] + [size - 7 - i * step for i in reversed(range(count - 1))]


def qr_matrix(data):
    for version in range(1, 11):
        capacity = raw_modules(version) // 8 - ECC_PER_BLOCK[version] * ECC_BLOCKS[version]
        count_bits = 8 if version < 10 else 16
        if 4 + count_bits + 8 * len(data) <= capacity * 8:
            break
    else:
        raise ValueError("too long for a QR code")
    bits = [0, 1, 0, 0] + [(len(data) >> i) & 1 for i in reversed(range(count_bits))]
    bits += [(byte >> i) & 1 for byte in data for i in reversed(range(8))]
    bits += [0] * min(4, capacity * 8 - len(bits))
    bits += [0] * (-len(bits) % 8)
    codewords = [int("".join(map(str, bits[i:i + 8])), 2) for i in range(0, len(bits), 8)]
    pad = 0xEC
    while len(codewords) < capacity:
        codewords.append(pad)
        pad ^= 0xEC ^ 0x11

    blocks_count, ecc = ECC_BLOCKS[version], ECC_PER_BLOCK[version]
    total = raw_modules(version) // 8
    short_count = blocks_count - total % blocks_count
    short_length = total // blocks_count
    blocks, start = [], 0
    for i in range(blocks_count):
        length = short_length - ecc + (0 if i < short_count else 1)
        block = codewords[start:start + length]
        start += length
        check = reed_solomon(block, ecc)
        if i < short_count:
            block = block + [None]
        blocks.append(block + check)
    stream = [block[i] for i in range(len(blocks[0])) for block in blocks if block[i] is not None]

    size = version * 4 + 17
    modules = [[False] * size for _ in range(size)]
    fixed = [[False] * size for _ in range(size)]

    def put(x, y, dark):
        modules[y][x] = dark
        fixed[y][x] = True

    for i in range(size):
        put(6, i, i % 2 == 0)
        put(i, 6, i % 2 == 0)
    for cx, cy in ((3, 3), (size - 4, 3), (3, size - 4)):
        for dy in range(-4, 5):
            for dx in range(-4, 5):
                if 0 <= cx + dx < size and 0 <= cy + dy < size:
                    put(cx + dx, cy + dy, max(abs(dx), abs(dy)) not in (2, 4))
    positions = alignment_positions(version, size)
    last = len(positions) - 1
    for i, cx in enumerate(positions):
        for j, cy in enumerate(positions):
            if (i, j) not in ((0, 0), (0, last), (last, 0)):
                for dy in range(-2, 3):
                    for dx in range(-2, 3):
                        put(cx + dx, cy + dy, max(abs(dx), abs(dy)) != 1)

    def format_bits(mask):
        value = (1 << 3) | mask
        remainder = value
        for _ in range(10):
            remainder = (remainder << 1) ^ ((remainder >> 9) * 0x537)
        bits = ((value << 10) | remainder) ^ 0x5412
        for i in range(6):
            put(8, i, (bits >> i) & 1)
        put(8, 7, (bits >> 6) & 1)
        put(8, 8, (bits >> 7) & 1)
        put(7, 8, (bits >> 8) & 1)
        for i in range(9, 15):
            put(14 - i, 8, (bits >> i) & 1)
        for i in range(8):
            put(size - 1 - i, 8, (bits >> i) & 1)
        for i in range(8, 15):
            put(8, size - 15 + i, (bits >> i) & 1)
        put(8, size - 8, True)

    format_bits(0)
    if version >= 7:
        remainder = version
        for _ in range(12):
            remainder = (remainder << 1) ^ ((remainder >> 11) * 0x1F25)
        bits = (version << 12) | remainder
        for i in range(18):
            a, b = size - 11 + i % 3, i // 3
            put(a, b, (bits >> i) & 1)
            put(b, a, (bits >> i) & 1)

    index = 0
    right = size - 1
    while right >= 1:
        if right == 6:
            right = 5
        for vertical in range(size):
            for j in range(2):
                x = right - j
                y = size - 1 - vertical if (right + 1) & 2 == 0 else vertical
                if not fixed[y][x] and index < len(stream) * 8:
                    modules[y][x] = bool((stream[index >> 3] >> (7 - (index & 7))) & 1)
                    index += 1
        right -= 2

    masks = [
        lambda x, y: (x + y) % 2 == 0, lambda x, y: y % 2 == 0, lambda x, y: x % 3 == 0,
        lambda x, y: (x + y) % 3 == 0, lambda x, y: (x // 3 + y // 2) % 2 == 0,
        lambda x, y: x * y % 2 + x * y % 3 == 0, lambda x, y: (x * y % 2 + x * y % 3) % 2 == 0,
        lambda x, y: ((x + y) % 2 + x * y % 3) % 2 == 0,
    ]

    def apply(mask):
        for y in range(size):
            for x in range(size):
                if not fixed[y][x] and masks[mask](x, y):
                    modules[y][x] = not modules[y][x]

    def penalty():
        score = 0
        lines = [row[:] for row in modules] + [list(column) for column in zip(*modules)]
        finder = [True, False, True, True, True, False, True]
        for line in lines:
            run = 1
            for i in range(1, size + 1):
                if i < size and line[i] == line[i - 1]:
                    run += 1
                else:
                    if run >= 5:
                        score += run - 2
                    run = 1
            padded = [False] * 4 + line + [False] * 4
            for i in range(len(padded) - 6):
                if padded[i:i + 7] == finder and (
                        not any(padded[max(0, i - 4):i]) or not any(padded[i + 7:i + 11])):
                    score += 40
        for y in range(size - 1):
            for x in range(size - 1):
                if modules[y][x] == modules[y][x + 1] == modules[y + 1][x] == modules[y + 1][x + 1]:
                    score += 3
        dark = sum(map(sum, modules))
        score += (abs(dark * 20 - size * size * 10) + size * size - 1) // (size * size) * 10 - 10
        return score

    best = None
    for mask in range(8):
        apply(mask)
        format_bits(mask)
        score = penalty()
        if best is None or score < best[0]:
            best = (score, mask)
        apply(mask)
    apply(best[1])
    format_bits(best[1])
    return modules


def qr_text(text):
    matrix = qr_matrix(text.encode())
    margin = [False] * 4
    light = [False] * (len(matrix) + 8)
    rows = [light] * 4 + [margin + row + margin for row in matrix] + [light] * 5
    glyphs = {(False, False): " ", (True, False): "\u2580", (False, True): "\u2584", (True, True): "\u2588"}
    lines = []
    for top, bottom in zip(rows[0::2], rows[1::2]):
        line = "".join(glyphs[pair] for pair in zip(top, bottom))
        lines.append("\x1b[30;47m" + line + "\x1b[0m")
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--upstream", default="http://127.0.0.1:11434",
                        help="model server on this computer (default: Ollama at http://127.0.0.1:11434)")
    parser.add_argument("--host", help="address the phone uses to reach this computer (default: detected)")
    parser.add_argument("--port", type=int, default=8443)
    parser.add_argument("--bind", help="local address to listen on (default: same as --host)")
    parser.add_argument("--folder", type=Path, default=Path.home() / ".freedive-pair",
                        help="where to keep the certificate")
    parser.add_argument("--no-qr", action="store_true", help="print only the text code")
    args = parser.parse_args(argv)

    upstream = check_upstream(args.upstream)
    host = args.host or lan_address()
    if not host or not private_host(host):
        raise SystemExit(
            f"{host or 'No address'} is not a private network address. Pass --host with this computer's "
            "Wi-Fi or Tailscale address, like 192.168.1.20 or 100.64.0.5."
        )
    if not 0 < args.port < 65536:
        raise SystemExit("--port must be between 1 and 65535")
    cert, key, fingerprint = certificate(args.folder)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(cert, key)
    token = encode(secrets.token_bytes(32))
    try:
        server = PairServer((args.bind or host, args.port), token, upstream, context)
    except OSError as error:
        raise SystemExit(f"Can't listen on {args.bind or host}:{args.port}: {error.strerror}")

    code = pairing_code(host, args.port, fingerprint, token)
    print(f"Sharing {upstream} at https://{host}:{args.port}")
    print("In Freedive, open Choose a model > Connect a server > Computer on your network, then scan or paste:\n")
    print(code + "\n")
    if not args.no_qr:
        if os.name == "nt":
            os.system("")
        if not sys.stdout.isatty():
            sys.stdout.reconfigure(encoding="utf-8")
        try:
            print(qr_text(code) + "\n")
        except UnicodeEncodeError:
            print("This terminal can't show the QR code. Use the text code.\n")
    print("Keep the code private. It stops working when you press Ctrl+C.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
