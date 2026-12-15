"""Local TLS transport, paired by scanning the PC's temporary QR code."""

import datetime, hmac, ipaddress, json, secrets, socket, ssl, struct, threading, time
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization as ser
from cryptography.hazmat.primitives.asymmetric import ec
from store import digest, files, merge, packed, uid

PORT = 48732


def addresses():
    return sorted(
        {
            a
            for a in socket.gethostbyname_ex(socket.gethostname())[2]
            if ipaddress.ip_address(a).is_private and not ipaddress.ip_address(a).is_loopback
        }
    )


def certificate(root):
    cert, key = root / "lan.crt", root / "lan.key"
    if not cert.exists() or not key.exists():
        private = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "InkNote")])
        now = datetime.datetime.now(datetime.timezone.utc)
        c = (
            x509.CertificateBuilder()
            .subject_name(name)
            .issuer_name(name)
            .public_key(private.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(days=1))
            .not_valid_after(now + datetime.timedelta(days=3650))
            .sign(private, hashes.SHA256())
        )
        key.write_bytes(
            private.private_bytes(ser.Encoding.PEM, ser.PrivateFormat.PKCS8, ser.NoEncryption())
        )
        cert.write_bytes(c.public_bytes(ser.Encoding.PEM))
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(str(cert), str(key))
    return context, x509.load_pem_x509_certificate(cert.read_bytes()).fingerprint(hashes.SHA256()).hex()


def exact(conn, n):
    b = bytearray()
    while len(b) < n:
        chunk = conn.recv(min(65536, n - len(b)))
        if not chunk:
            raise ConnectionError("连接中断")
        b.extend(chunk)
    return bytes(b)


def send(conn, v):
    b = packed(v)
    conn.sendall(struct.pack(">I", len(b)) + b)


def receive(conn):
    n = struct.unpack(">I", exact(conn, 4))[0]
    if n > 64 * 1024**2:
        raise ValueError("数据块过大")
    return json.loads(exact(conn, n))


def upload(conn, store, h):
    size = struct.unpack(">Q", exact(conn, 8))[0]
    if size > 4 * 1024**3:
        raise ValueError("附件过大")
    import hashlib

    sha = hashlib.sha256()
    target = store.media(h)
    tmp = target.with_suffix("." + uid())
    try:
        with tmp.open("wb") as f:
            while size:
                block = exact(conn, min(65536, size))
                sha.update(block)
                f.write(block)
                size -= len(block)
        if sha.hexdigest() != h:
            raise ValueError("附件校验失败")
        tmp.replace(target)
    finally:
        tmp.unlink(missing_ok=True)


class Peer:
    def __init__(self, store, notify):
        self.store, self.notify = store, notify
        self.ctx, self.pin = certificate(store.path)
        self.session = secrets.token_hex(12)
        self.ticket = ""
        self.expires = 0
        self.stop = threading.Event()
        self.listener = None

    def qr(self):
        self.ticket = secrets.token_hex(32)
        self.expires = time.monotonic() + 180
        return packed(dict(app="InkNote-1", host=addresses(), pin=self.pin, token=self.ticket))

    def serve(self):
        try:
            with socket.socket() as s:
                self.listener = s
                s.settimeout(1)
                s.bind(("", PORT))
                s.listen(3)
                threading.Thread(target=self.announce, daemon=True).start()
                while not self.stop.is_set():
                    try:
                        raw, addr = s.accept()
                    except socket.timeout:
                        continue
                    with raw:
                        if not ipaddress.ip_address(addr[0]).is_private:
                            continue
                        try:
                            raw.settimeout(8)
                            with self.ctx.wrap_socket(raw, server_side=True) as c:
                                self.exchange(c)
                        except Exception as exc:
                            self.notify(str(exc)[:140])
        except OSError as exc:
            self.notify("局域网连接失败 " + str(exc))

    def announce(self):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            while not self.stop.wait(1.6):
                try:
                    s.sendto(("InkNote-1 " + self.pin).encode(), ("255.255.255.255", PORT))
                except OSError:
                    pass

    def exchange(self, c):
        db = self.store
        hello = receive(c)
        token = digest(hello["token"].encode())
        paired = db.info("paired")
        if not hmac.compare_digest(token, paired.get("hash", "")):
            if (
                not self.ticket
                or time.monotonic() >= self.expires
                or not hmac.compare_digest(hello["token"], self.ticket)
            ):
                send(c, dict(error="配对已失效，请重新扫描电脑二维码"))
                return
            with db.lock:
                db.commit(db.data, db.version, {"paired": dict(hash=token)})
            self.ticket = ""
        c.settimeout(100)
        device = hello.get("device", "legacy")
        previous = db.info("client") == device
        # A fresh server instance invalidates revisions from a previous process.
        if previous and hello.get("since") == f"{self.session}-{db.version}":
            send(c, dict(ready=True, unchanged=True))
            return
        send(c, dict(ready=True))
        checks = receive(c)
        old = db.info("cache") if previous else {}
        remote = {}
        need = []
        for k, h in checks.items():
            if k in old and old[k][0] == h:
                remote[k] = old[k][1]
            else:
                need.append(k)
        send(c, need)
        for k in need:
            remote[k] = receive(c)
        missing = [h for h in files(remote) if not db.media(h).exists()]
        send(c, missing)
        for h in missing:
            upload(c, db, h)
        pc, rev = db.snapshot()
        prior = db.info("base") if previous else {}
        if not remote and prior:
            # A cleared or damaged tablet must not wipe the surviving PC library.
            prior = {}
        result, conflicts = merge(prior, pc, remote)
        changes = [k for k in result if result[k] != remote.get(k)]
        blobs = sorted(files(result) - files(remote))
        send(
            c,
            dict(
                remove=list(remote.keys() - result.keys()), put=changes, media=blobs, conflicts=conflicts
            ),
        )
        for k in changes:
            send(c, result[k])
        for h in blobs:
            p = db.media(h)
            c.sendall(struct.pack(">Q", p.stat().st_size))
            with p.open("rb") as f:
                for block in iter(lambda: f.read(65536), b""):
                    c.sendall(block)
        if not receive(c).get("staged"):
            return
        with db.lock:
            if db.version != rev:
                send(c, dict(error="电脑刚刚保存了修改，请再同步一次"))
                return
            send(c, dict(commit=True))
            if not receive(c).get("applied"):
                return
            db.commit(
                result,
                rev,
                dict(client=device, base=result, cache={k: [checks[k], v] for k, v in remote.items()}),
            )
            revision = f"{self.session}-{db.version}"
        send(c, dict(ok=True, revision=revision))
        self.notify("已同步 · " + time.strftime("%H:%M") + (" · 已保留冲突副本" if conflicts else ""))
