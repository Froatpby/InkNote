import base64, copy, struct, tempfile, threading, unittest, socket, ssl, json, zipfile
from lan import Peer, send, receive, exact
from store import *
from main import page, Window
from PyQt5.QtWidgets import QApplication
from PyQt5.QtCore import QEvent, QPointF, Qt
from PyQt5.QtGui import QImage, QMouseEvent
import pypdfium2 as pdfium


def sample():
    return {
        "d/e": dict(name="A", id="d", type="NOTEBOOK", modified=1),
        "d/p/p": page(0),
        "d/i/p/t": dict(t="text", text="内容", order=0, x=1, y=0, size=16, color=-1, width=160),
    }


class Checks(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = Store(self.tmp.name)

    def tearDown(self):
        self.db.db.close()
        self.tmp.cleanup()

    def test_merge(self):
        base = sample()
        pc = copy.deepcopy(base)
        android = copy.deepcopy(base)
        pc["d/i/p/t"]["text"] = "打字"
        android["d/i/p/a"] = {"t": "ink"}
        result, n = merge(base, pc, android)
        self.assertEqual(n, 0)
        self.assertEqual(result["d/i/p/t"]["text"], "打字")
        self.assertIn("d/i/p/a", result)
        android["d/i/p/t"]["text"] = "冲突"
        result, n = merge(base, pc, android)
        self.assertEqual(n, 1)
        self.assertEqual({v["text"] for v in result.values() if v.get("t") == "text"}, {"打字", "冲突"})
        self.assertEqual(merge(base, base, {})[0], {})
        self.assertTrue(merge(base, pc, {})[1])

    def test_lan(self):
        peer = Peer(self.db, lambda s: None)
        auth = json.loads(peer.qr())
        remote = sample()
        blob = b"InkNote test bytes" * 8192
        remote["d/b/asset.png"] = {"hash": digest(blob)}

        def sync(drop=False):
            errors = []
            with socket.socket() as listener:
                listener.bind(("127.0.0.1", 0))
                listener.listen()

                def serve():
                    try:
                        with listener.accept()[0] as raw:
                            with peer.ctx.wrap_socket(raw, server_side=True) as conn:
                                peer.exchange(conn)
                    except Exception as exc:
                        errors.append(exc)

                worker = threading.Thread(target=serve, daemon=True)
                worker.start()
                ctx = ssl.create_default_context(cafile=str(self.db.path / "lan.crt"))
                with ctx.wrap_socket(
                    socket.create_connection(listener.getsockname(), timeout=6),
                    server_hostname="InkNote",
                ) as c:
                    self.assertEqual(auth["pin"], digest(c.getpeercert(binary_form=True)))
                    send(c, dict(token=auth["token"], device=auth.get("device", "first")))
                    self.assertTrue(receive(c)["ready"])
                    send(c, {k: digest(packed(v)) for k, v in remote.items()})
                    need = receive(c)
                    for k in need:
                        send(c, remote[k])
                    for h in receive(c):
                        self.assertEqual(h, digest(blob))
                        c.sendall(struct.pack(">Q", len(blob)) + blob)
                    delta = receive(c)
                    tmp = copy.deepcopy(remote)
                    for k in delta["remove"]:
                        tmp.pop(k)
                    for k in delta["put"]:
                        tmp[k] = receive(c)
                    for h in delta["media"]:
                        length = struct.unpack(">Q", exact(c, 8))[0]
                        self.assertEqual(h, digest(exact(c, length)))
                    if not drop:
                        send(c, {"staged": True})
                        self.assertTrue(receive(c)["commit"])
                        send(c, {"applied": True})
                        self.assertTrue(receive(c)["ok"])
                        remote.clear()
                        remote.update(tmp)
                worker.join(6)
                if not drop and errors:
                    raise errors[0]
                self.assertFalse(worker.is_alive())
                return need

        sync(True)
        self.assertFalse(self.db.data)
        sync()
        self.assertEqual(self.db.data, remote)
        self.assertEqual(sync(), [])
        data, rev = self.db.snapshot()
        data["d/i/p/t"]["text"] = "再编辑"
        data["d/b/desktop.png"] = self.db.add_blob(b"x" * 165337)
        self.db.commit(data, rev)
        remote["d/i/p/new"] = {"t": "text", "text": "平板"}
        self.assertEqual(sync(), ["d/i/p/new"])
        self.assertEqual(remote, self.db.data)
        self.assertEqual(remote["d/i/p/t"]["text"], "再编辑")
        self.assertTrue(self.db.history())
        # A fresh Android install has no previous generation to delete.
        remote.clear()
        auth = json.loads(peer.qr())
        auth["device"] = "replacement"
        sync()
        self.assertEqual(remote["d/i/p/t"]["text"], "再编辑")
        self.assertIn("d/i/p/new", self.db.data)
        remote.clear()
        sync()
        self.assertIn("d/e", remote)
        self.db.restore(self.db.history()[0][0])
        self.assertEqual(len([k for k in self.db.data if k.endswith("/e")]), 2)

    def test_backup(self):
        d = sample()
        d["d/b/p.png"] = self.db.add_blob(b"picture")
        self.db.commit(d, 0)
        self.db.backup()
        self.db.media(d["d/b/p.png"]["hash"]).unlink()
        key = self.db.restore_day(next(self.db.archive.glob("*.ink")), "d")
        self.assertEqual("内容", self.db.data[key + "/i/p/t"]["text"])
        self.assertTrue(self.db.media(d["d/b/p.png"]["hash"]).exists())

    def test_live_patch_preserves_edit_and_merges_draft(self):
        self.db.commit(sample(), 0)
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.show()
        app.processEvents()
        text = w.sheet.objs["d/i/p/t"][0]
        text.setTextInteractionFlags(Qt.TextEditorInteraction)
        text.setFocus(Qt.OtherFocusReason)
        text.setPlainText("电脑正在打字")
        assert w.pending
        data, revision = self.db.snapshot()
        data["d/i/p/from_tab"] = dict(data["d/i/p/t"], text="平板", order=1)
        self.db.commit(data, revision)
        w.synced("test")
        self.assertTrue(w.pending)
        self.assertTrue(w.save())
        self.assertEqual(self.db.data["d/i/p/t"]["text"], "电脑正在打字")
        self.assertIs(w.sheet.objs["d/i/p/t"][0], text)
        self.assertIn("d/i/p/from_tab", w.sheet.objs)
        data, revision = self.db.snapshot()
        data["d/i/p/from_tab"]["text"] = "平板再次修改"
        self.db.commit(data, revision)
        w.synced("test2")
        self.assertIs(w.sheet.objs["d/i/p/t"][0], text)
        self.assertEqual(w.sheet.objs["d/i/p/from_tab"][0].toPlainText(), "平板再次修改")
        w.close()

    def test_ink_input_zoom_dots_and_release(self):
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.add("书写", "NOTEBOOK")
        w.show()
        app.processEvents()
        sheet = w.sheet

        def send(kind, position):
            button = Qt.NoButton if kind == QEvent.MouseMove else Qt.LeftButton
            buttons = Qt.NoButton if kind == QEvent.MouseButtonRelease else Qt.LeftButton
            event = QMouseEvent(kind, position, button, buttons, Qt.NoModifier)
            QApplication.sendEvent(sheet.viewport(), event)

        for zoom in (0.125, 1.0, 4.0, 9.9):
            sheet.resetTransform()
            sheet.scale(zoom, zoom)
            sheet.centerOn(280, 400)
            for tool in ("pen", "hl"):
                sheet.change(tool)
                start = sheet.viewportTransform().map(QPointF(280.125, 400.125))
                end = start + QPointF(21.25, 10.75)
                send(QEvent.MouseButtonPress, start)
                send(QEvent.MouseMove, start + QPointF(10, 4))
                send(QEvent.MouseMove, start + QPointF(10, 4))
                self.assertIsNotNone(sheet.drawing)
                app.processEvents()
                w.autosave()
                self.assertIsNotNone(sheet.drawing)
                send(QEvent.MouseButtonRelease, end)
                self.assertIsNone(sheet.drawing)
                key = next(reversed(sheet.objs))
                ink = w.data[key]
                self.assertEqual(ink["kind"], 2 if tool == "hl" else 3)
                points = list(struct.iter_unpack(">fff", base64.b64decode(ink["pts"])))
                self.assertEqual(len(points), 3)
                self.assertAlmostEqual(points[0][0], 280.125, places=3)
                self.assertAlmostEqual((points[-1][0] - points[0][0]) * zoom, 21.25, places=3)
                self.assertAlmostEqual((points[-1][1] - points[0][1]) * zoom, 10.75, places=3)
                self.assertFalse(sheet.scene().selectedItems())
                send(QEvent.MouseButtonDblClick, start)
                send(QEvent.MouseButtonRelease, start)
                self.assertEqual(len(base64.b64decode(w.data[next(reversed(sheet.objs))]["pts"])), 12)
        keys = list(sheet.objs)
        self.assertEqual(len(keys), 16)
        self.assertTrue(w.save())
        w.open(w.active)
        self.assertEqual(keys, list(sheet.objs))
        self.assertTrue(all(not obj.path().isEmpty() for obj, _ in sheet.objs.values()))
        w.close()

    def test_workspace_context(self):
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.resize(940, 600)
        w.show()
        app.processEvents()
        self.assertTrue(w.nav.isHidden())
        self.assertFalse(w.n.isVisible())
        w.add("长标题" * 40, "NOTEBOOK")
        book = w.active
        app.processEvents()
        self.assertTrue(w.n.isVisible())
        self.assertTrue(w.mode_buttons["select"].isChecked())
        self.assertFalse(w.fs.isVisible())
        w.mode_buttons["pen"].click()
        self.assertEqual(w.sheet.mode, "pen")
        self.assertTrue(w.ink_button.isVisible())
        self.assertFalse(w.fs.isVisible())
        w.mode_buttons["text"].click()
        self.assertTrue(w.fs.isVisible())
        app.processEvents()
        self.assertLessEqual(w.ink_button.geometry().right(), w.nav.width())
        obj = w.sheet.add_text(QPointF(20, 46), "编辑")
        self.assertTrue(w.mode_buttons["select"].isChecked())
        self.assertTrue(w.fs.isVisible())
        w.fs.setValue(23)
        self.assertEqual(obj.font().pixelSize(), 23)
        w.sheet.scene().clearSelection()
        self.assertFalse(w.fs.isVisible())
        w.add("大纲", "MARKDOWN")
        self.assertFalse(w.nav.isVisible())
        self.assertFalse(w.n.isVisible())
        w.open(book)
        self.assertTrue(w.nav.isVisible())
        self.assertTrue(w.n.isVisible())
        w.close()

    def test_ui(self):
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.add("测试笔记", "NOTEBOOK")
        w.show()
        app.processEvents()
        w.sheet.add_text(QPointF(22, 25), "键盘输入")
        img = QImage(100, 100, QImage.Format_ARGB32)
        img.fill(Qt.blue)
        w.sheet.image(img)
        w.sheet.append(
            t="ink",
            kind=3,
            width=2,
            color=-124,
            pts=base64.b64encode(struct.pack(">ffffff", 1, 2, 0.3, 4, 5, 0.6)).decode(),
        )
        self.assertTrue(w.save())
        w.addpage()
        self.assertEqual(len(w.pages), 2)
        w.turn(-1)
        self.assertEqual(len(w.sheet.objs), 3)
        self.assertEqual(w.stack.currentIndex(), 1, w.blank.text())
        w.add("测试文本", "MARKDOWN")
        w.md.setPlainText("# ABC")
        self.assertTrue(w.save())
        self.assertEqual(self.db.data[w.active + "/md"]["text"], "# ABC")
        f = Path(self.tmp.name) / "a.pdf"
        pdf = pdfium.PdfDocument.new()
        pg = pdf.new_page(550, 660)
        pdf.save(str(f))
        pg.close()
        pdf.close()
        w.add("PDF", "NOTEBOOK", f)
        self.assertEqual(w.stack.currentIndex(), 1, w.blank.text())
        xp = f.with_suffix(".xmind")
        with zipfile.ZipFile(xp, "w") as z:
            z.writestr("content.json", packed([{"rootTopic": {"title": "测试"}}]))
        w.add("导图", "XMIND", xp)
        self.assertEqual(w.stack.currentIndex(), 3, w.blank.text())
        w.tree.topLevelItem(0).setText(0, "节点")
        self.assertTrue(w.save())
        w.open(w.active)
        self.assertEqual(w.tree.topLevelItem(0).text(0), "节点")
        w.close()


if __name__ == "__main__":
    app = QApplication([])
    unittest.main()
