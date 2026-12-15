"""Exercise the Android client's real TLS transport with isolated, disposable data."""

import tempfile, subprocess, os, threading, socket, json
from pathlib import Path
from lan import Peer
from store import Store

root = Path(__file__).resolve().parents[1]
with tempfile.TemporaryDirectory() as tmp, socket.socket() as listener:
    db = Store(tmp)
    db.commit(
        {
            "pcbook/e": dict(
                id="pcbook",
                name="Windows",
                type="NOTEBOOK",
                created=11,
                modified=11,
                color=-1,
                parent=None,
                starred=False,
                layout=0,
                pdf="",
            ),
            "pcbook/p/main": dict(order=0, w=600, h=800, template=1, bg=-1, pdf=-1, m=[0, 0, 0, 0]),
            "pcbook/i/main/photo": dict(
                order=0, t="image", file="img_desktop.png", box=[10, 20, 100, 90]
            ),
            "pcbook/b/img_desktop.png": db.add_blob(b"image-test-contents"),
            "desktop/e": dict(
                name="Desktop",
                id="desktop",
                type="MARKDOWN",
                created=10,
                modified=10,
                color=-1,
                parent=None,
                starred=False,
            ),
            "desktop/md": dict(text="# Windows"),
        },
        0,
    )
    peer = Peer(db, print)
    listener.bind(("127.0.0.1", 48732))
    listener.listen()
    qr = json.loads(peer.qr())
    qr["host"] = ["127.0.0.1"]
    env = dict(
        os.environ,
        INKNOTE_TEST_PAIR=json.dumps(qr),
        GRADLE_USER_HOME=str(root.parent / "tools/gradle-home"),
    )
    completed = []

    def serve():
        for i in range(5):
            with listener.accept()[0] as raw:
                raw.settimeout(30)
                with peer.ctx.wrap_socket(raw, server_side=True) as c:
                    peer.exchange(c)
            if i == 0:
                data, rev = db.snapshot()
                item = next(v for v in data.values() if v.get("text") == "平板")
                item["text"] = "电脑改写"
                db.commit(data, rev)
            if i == 1:
                data, rev = db.snapshot()
                item = next(v for v in data.values() if v.get("text") == "电脑改写")
                item["text"] = "编辑器收到更新"
                db.commit(data, rev)
            if i == 3:
                assert any(v.get("text") == "编辑中上传" for v in db.data.values())
        completed.append(True)

    server = threading.Thread(target=serve, daemon=True)
    server.start()
    result = subprocess.run(
        [
            str(root.parent / "tools/gradle-8.11.1/bin/gradle.bat"),
            "--offline",
            "--console=plain",
            ":app:assembleDebug",
            ":app:testDebugUnitTest",
            "--rerun",  # Always exercise this run's disposable peer, including on unchanged sources.
            "-Dorg.gradle.caching=false",
        ],
        cwd=root,
        env=env,
    )
    db.db.close()
    if result.returncode:
        raise SystemExit(result.returncode)
    assert completed and not server.is_alive(), "transport test not run"
