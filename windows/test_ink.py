import base64, copy, struct, tempfile, threading, unittest, socket, ssl, json, zipfile
from lan import Peer, send, receive, exact
from store import *
from main import page, Window
from PyQt5.QtWidgets import QApplication
from PyQt5.QtCore import QEvent, QPointF, QRectF, Qt
from PyQt5.QtGui import QImage, QMouseEvent, QTabletEvent, QPen, QPainter, QColor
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

    def test_pan_over_stroke_scrolls_instead_of_editing(self):
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.add("平移", "NOTEBOOK")
        w.show()
        app.processEvents()
        sheet = w.sheet
        sheet.scale(3, 3)
        sheet.centerOn(180, 250)
        sheet.change("pen")
        sheet.begin_ink(QPointF(100, 250))
        sheet.finish_ink(QPointF(260, 250))
        self.assertTrue(w.save())
        obj = next(iter(sheet.objs.values()))[0]
        sheet.change("pan")
        start = sheet.mapFromScene(QPointF(180, 250))
        self.assertIs(sheet.itemAt(start), obj)
        end = QPointF(start) + QPointF(35, 52)
        for kind, pos in ((QEvent.MouseButtonPress, QPointF(start)), (QEvent.MouseMove, end),
                          (QEvent.MouseButtonRelease, end)):
            button = Qt.NoButton if kind == QEvent.MouseMove else Qt.LeftButton
            buttons = Qt.NoButton if kind == QEvent.MouseButtonRelease else Qt.LeftButton
            QApplication.sendEvent(sheet.viewport(), QMouseEvent(kind, pos, button, buttons, Qt.NoModifier))
        self.assertEqual(sheet.mapFromScene(QPointF(180, 250)), end.toPoint())
        self.assertEqual(obj.pos(), QPointF())
        self.assertFalse(w.pending)
        sheet.change("select")
        self.assertTrue(sheet.isInteractive())
        w.close()

    def test_dense_tiles_follow_ink_pan_layer_visibility_and_remote_changes(self):
        from canvas import Sheet
        from types import SimpleNamespace
        page_key = "d/p/p"
        layers = json.dumps({"layers": {"private": {"hidden": True}}})
        data = {page_key: dict(page(0), infinite=True, layers=layers)}
        for i in range(800):
            x, y = i % 40 * 16 - 320, i // 40 * 16 - 160
            raw = struct.pack(">6f", x, y, 1, x + 12, y, 1)
            data[f"d/i/p/{i}"] = dict(t="ink", order=i, kind=3, color=-16777216, width=2,
                                       pts=base64.b64encode(raw).decode())
        obj = data["d/i/p/420"]
        obj["layer"] = "private"
        owner = SimpleNamespace(palette_name="墨青", data=data, dirty=lambda: None)
        sheet = Sheet(owner)
        sheet.setAttribute(Qt.WA_DontShowOnScreen)
        sheet.resize(640, 420)
        sheet.show()
        sheet.open("d", "p", data[page_key], data)
        sheet.resetTransform()
        app.processEvents()
        sheet.centerOn(0, 0)
        sheet.change("hl")
        app.processEvents()

        def capture():
            return sheet.viewport().grab().toImage()

        def pixel(x, y):
            pt = sheet.mapFromScene(QPointF(x, y))
            bitmap = capture()
            return bitmap.pixelColor(pt * bitmap.devicePixelRatioF())

        self.assertEqual(pixel(6, 0), QColor(Qt.white))
        self.assertEqual(pixel(6, 16), QColor(Qt.black))
        self.assertTrue(sheet.cache.tiles)
        sheet.begin_ink(QPointF(-290, -70))
        sheet.extend_ink(QPointF(290, -70))
        preview = capture()
        sheet.finish_ink()
        app.processEvents()
        ink = capture()
        self.assertEqual(preview, ink)
        sheet.change("select")
        self.assertFalse(sheet.cache.tiles)
        self.assertEqual(capture(), ink)
        sheet.change("pan")
        sheet.cache.limit = 24
        for i in range(9):
            sheet.centerOn(-i * 292, i * 332)
            app.processEvents()
            self.assertLessEqual(len(sheet.cache.tiles), sheet.cache.limit)
        sheet.centerOn(0, 0)
        self.assertEqual(capture(), ink)
        obj["layer"] = "base"
        del data["d/i/p/460"]
        self.assertTrue(sheet.patch_items(data, page_key))
        self.assertFalse(sheet.cache.tiles)
        app.processEvents()
        self.assertEqual(pixel(6, 0), QColor(Qt.black))
        self.assertEqual(pixel(6, 16), QColor(Qt.white))
        owner.palette_name = "米白"
        sheet.update_paper_color()
        self.assertEqual(pixel(6, 16), QColor("#fbf8f0"))
        sheet.scale(1.25, 1.25)
        sheet.centerOn(0, 0)
        scaled = capture()
        self.assertEqual(sheet.cache.scale, 1.25 * sheet.viewport().devicePixelRatioF())
        sheet.change("select")
        self.assertEqual(capture(), scaled)
        sheet.close()

    def test_stylus_and_mouse_do_not_mix_on_screen(self):
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.add("手写笔", "NOTEBOOK")
        w.show()
        app.processEvents()
        sheet = w.sheet
        sheet.change("pen")
        origin = sheet.viewportTransform().map(QPointF(110.25, 145.625))

        def tablet(kind, offset):
            button = Qt.NoButton if kind == QEvent.TabletMove else Qt.LeftButton
            buttons = Qt.NoButton if kind == QEvent.TabletRelease else Qt.LeftButton
            pos = origin + QPointF(offset, 0)
            event = QTabletEvent(kind, pos, pos, QTabletEvent.Stylus, QTabletEvent.Pen,
                                 0.55, 0, 0, 0, 0, 0, Qt.NoModifier, 42, button, buttons)
            QApplication.sendEvent(sheet.viewport(), event)
            self.assertTrue(event.isAccepted())

        tablet(QEvent.TabletPress, 0.0)
        self.assertTrue(sheet.drawing.tablet)
        tablet(QEvent.TabletMove, 8.25)
        sheet.mouseMoveEvent(QMouseEvent(QEvent.MouseMove, origin + QPointF(90, 12),
                                         Qt.NoButton, Qt.LeftButton, Qt.NoModifier))
        self.assertFalse(w.save())
        tablet(QEvent.TabletMove, 13.5)
        tablet(QEvent.TabletRelease, 21.625)
        self.assertIsNone(sheet.drawing)
        self.assertTrue(w.save())
        self.assertEqual(len(sheet.objs), 1)
        ink = self.db.data[next(iter(sheet.objs))]
        points = list(struct.iter_unpack(">fff", base64.b64decode(ink["pts"])))
        self.assertEqual(len(points), 4)
        self.assertAlmostEqual(points[0][1], 145.625, places=4)
        self.assertAlmostEqual((points[-1][0] - points[0][0]) * sheet.transform().m11(), 21.625, places=3)
        w.close()

    def test_fine_ink_keeps_a_visible_preview_without_changing_stored_width(self):
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.add("细笔", "NOTEBOOK")
        sheet = w.sheet
        sheet.change("pen")
        sheet.pathWidth = 0.5
        sheet.resetTransform()
        sheet.scale(0.125, 0.125)
        sheet.begin_ink(QPointF(140, 140))
        self.assertTrue(sheet.drawing.display_pen.isCosmetic())
        sheet.finish_ink(QPointF(200, 200))
        key = next(iter(sheet.objs))
        ink = sheet.objs[key][0]
        self.assertTrue(ink.pen().isCosmetic())
        small = sheet.transform()
        sheet.scale(32, 32)
        self.assertEqual(0.5, ink.pen().widthF())
        sheet.setTransform(small)
        self.assertTrue(ink.pen().isCosmetic())
        self.assertTrue(w.save())
        self.assertEqual(0.5, self.db.data[key]["width"])
        w.close()

    def test_window_switch_preserves_last_point_and_continuous_edits_get_saved(self):
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.add("切换窗口", "NOTEBOOK")
        w.show()
        app.processEvents()
        sheet = w.sheet
        sheet.change("pen")
        sheet.begin_ink(QPointF(20, 30), tablet=True)
        sheet.extend_ink(QPointF(40, 30))
        QApplication.sendEvent(sheet, QEvent(QEvent.WindowDeactivate))
        self.assertIsNone(sheet.drawing)
        self.assertEqual(len(sheet.objs), 1)
        self.assertTrue(w.pending)
        first = w.save_due
        sheet.begin_ink(QPointF(80, 60))
        sheet.finish_ink(QPointF(81, 60))
        self.assertEqual(first, w.save_due)
        w.save_due -= 13
        w.dirty()
        self.assertLessEqual(w.timer.remainingTime(), 1)
        app.processEvents()
        self.assertFalse(w.pending)
        self.assertTrue(all(k in self.db.data for k in sheet.objs))
        w.close()

    def test_stored_path_matches_live_midpoints(self):
        from canvas import InkLine, stored_ink_path
        for n in (1, 2, 3, 65, 151):
            points = [(i / 8, (i * 3) % 11) for i in range(n)]
            points.insert(1, points[0])
            encoded = base64.b64encode(b"".join(struct.pack(">fff", x, y, 1) for x, y in points))
            line = InkLine(QPointF(*points[0]), None, 0)
            for x, y in points[1:]:
                line.add(QPointF(x, y))
            self.assertEqual(stored_ink_path(encoded), line.path())

    def test_partial_repaint_matches_final_highlighter(self):
        import math
        from canvas import InkLine
        pen = QPen(QColor(255, 200, 4, 108), 15, Qt.SolidLine, Qt.RoundCap, Qt.RoundJoin)
        line = InkLine(QPointF(0, 80), pen, 2)
        reference = InkLine(QPointF(0, 80), None, 2)
        for x in range(1, 641):
            point = QPointF(x, 80 + 32 * math.sin(x / 24))
            line.add(point)
            reference.add(point)
        self.assertEqual(line.path(), reference.path())
        box = QRectF(303, 10, 48, 140)
        def render(path):
            bitmap = QImage(660, 160, QImage.Format_ARGB32_Premultiplied)
            bitmap.fill(Qt.white)
            painter = QPainter(bitmap)
            painter.setRenderHint(QPainter.Antialiasing)
            painter.setClipRect(box)
            painter.setPen(pen)
            painter.drawPath(path)
            painter.end()
            return bitmap
        partial = line.path(box.adjusted(-10, -10, 10, 10))
        self.assertLess(partial.elementCount(), reference.path().elementCount() // 2)
        self.assertEqual(render(partial), render(reference.path()))

    def test_infinite_canvas_opens_at_content_and_invalid_turn_keeps_zoom(self):
        data = sample()
        data["d/p/p"]["infinite"] = True
        data["d/i/p/t"].update(x=-540, y=1100)
        self.db.commit(data, 0)
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.show()
        app.processEvents()
        self.assertFalse(w.pager.isVisible())
        self.assertTrue(w.sheet.viewport().rect().contains(w.sheet.mapFromScene(QPointF(-530, 1100))))
        w.addpage()
        self.assertEqual(1, len(w.pages))
        w.add("分页", "NOTEBOOK")
        self.assertTrue(w.pager.isVisible())
        self.assertFalse(w.next_page.isEnabled())
        self.assertFalse(w.prev_page.isEnabled())
        w.sheet.scale(2, 2)
        zoom = w.sheet.transform()
        w.turn(-1)
        self.assertEqual(w.sheet.transform(), zoom)
        w.addpage()
        self.assertTrue(w.prev_page.isEnabled())
        self.assertFalse(w.next_page.isEnabled())
        w.close()

    def test_incremental_save_preserves_coordinates_history_and_merge_base(self):
        data = sample()
        data["d/p/p"]["infinite"] = True
        data["d/i/p/t"].update(x=-17800, y=13000)
        data["d/i/p/line"] = dict(t="tape", order=1, color=-1, width=5, box=[1, 2, 3, 4])
        self.db.commit(data, 0)
        w = Window(self.db)
        sheet = w.sheet
        line = sheet.objs["d/i/p/line"][0]
        text = sheet.objs["d/i/p/t"][0]
        self.assertTrue(sheet.paper.contains(text.sceneBoundingRect()))
        line.setPos(30, 50)
        self.assertTrue(w.pending)
        self.assertEqual(sheet.changed_keys, {"d/i/p/line"})
        self.assertTrue(w.save())
        self.assertFalse(sheet.changed_keys)
        self.assertEqual(self.db.data["d/i/p/line"]["box"], [31, 52, 33, 54])
        self.assertEqual(w.base, self.db.data)
        w.data["d/i/p/line"]["box"][0] = 77
        self.assertEqual(self.db.data["d/i/p/line"]["box"][0], 31)
        self.assertEqual(w.base["d/i/p/line"]["box"][0], 31)
        w.data["d/i/p/line"]["box"][0] = 31
        line.setPos(33, 51)
        text.setPlainText("changed")
        self.assertTrue(w.save())
        self.assertEqual(self.db.data["d/i/p/line"]["box"], [34, 53, 36, 55])
        self.assertEqual(self.db.data["d/i/p/t"]["text"], "changed")
        self.assertEqual(w.base, self.db.data)
        self.assertTrue(self.db.history())
        w.close()

    def test_moved_then_deleted_item_does_not_reappear_at_autosave(self):
        from PyQt5.QtGui import QKeyEvent
        self.db.commit(sample(), 0)
        w = Window(self.db)
        obj = w.sheet.objs["d/i/p/t"][0]
        obj.setPos(20, 30)
        obj.setSelected(True)
        w.sheet.keyPressEvent(QKeyEvent(QEvent.KeyPress, Qt.Key_Delete, Qt.NoModifier))
        self.assertTrue(w.save())
        self.assertNotIn("d/i/p/t", self.db.data)
        self.assertEqual(w.base, self.db.data)
        self.assertFalse(w.sheet.changed_keys)
        w.close()

    def test_dotted_page_and_locked_layers(self):
        data = sample()
        data["d/p/p"]["template"] = 3
        data["d/p/p"]["layers"] = json.dumps({"current": "base", "layers": {"base": {"locked": True}}})
        self.db.commit(data, 0)
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.show()
        app.processEvents()
        self.assertLess(len(w.sheet.scene().items()), 6)
        self.assertFalse(w.sheet.grab().isNull())
        w.sheet.begin_ink(QPointF(100, 100))
        self.assertIsNone(w.sheet.drawing)
        self.assertIsNone(w.sheet.add_text(QPointF(100, 100), "不可写"))
        self.assertFalse(w.pending)
        self.assertEqual(w.data, data)
        w.close()

    def test_selecting_ink_ends_text_edit_before_color_change(self):
        self.db.commit(sample(), 0)
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.show()
        app.processEvents()
        text = w.sheet.add_text(QPointF(12, 64), "文字")
        self.assertTrue(text.isSelected())
        w.sheet.change("pen")
        self.assertFalse(text.isSelected())
        self.assertFalse(w.fs.isVisible())
        self.assertFalse(text.textInteractionFlags() & Qt.TextEditable)
        w.close()

    def test_palette_stays_local(self):
        from workspace import apply_palette, PALETTES, colors
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.add("界面测试","NOTEBOOK")
        w.show()
        app.processEvents()
        old = copy.deepcopy(w.data)
        ink = w.sheet.ink.name()
        for name in PALETTES:
            apply_palette(w, name)
            self.assertEqual(w.sheet.backgroundBrush().color().name(),colors(name)["desk"].lower())
            self.assertNotIn("@",w.styleSheet())
            self.assertEqual("#fbf8f0" if name=="米白" else "#ffffff",w.sheet.paper_item.brush().color().name())
            self.assertEqual(ink,w.sheet.ink.name())
            self.assertEqual(old,w.data)
        apply_palette(w,"米白")
        w.close()
        again = Window(self.db)
        self.assertEqual("米白",again.palette_name)
        again.close()

    def test_rack_visibility_and_preferences(self):
        from PyQt5.QtCore import QTimer
        from PyQt5.QtWidgets import QToolButton, QCheckBox
        w = Window(self.db)
        w.setAttribute(Qt.WA_DontShowOnScreen)
        w.show()
        w.add("手绘笔记", "NOTEBOOK")
        app.processEvents()
        height = w.sheet.height()
        w.rack.click()
        app.processEvents()
        self.assertFalse(w.nav.isVisible())
        self.assertGreater(w.sheet.height(), height)
        self.assertTrue(w.rack.isVisible())
        self.assertFalse(w.appearance.value("show_rack", type=bool))
        def inspect():
            d = app.activeModalWidget()
            if d is None:
                return
            for b in d.findChildren(QToolButton):
                if b.text() == "米白":
                    b.click()
            d.findChild(QCheckBox).click()
            d.accept()
        QTimer.singleShot(100, inspect)
        QTimer.singleShot(1200, lambda: app.activeModalWidget() and app.activeModalWidget().reject())
        w.palette_button.click()
        self.assertEqual("米白", w.palette_name)
        self.assertTrue(w.nav.isVisible())
        self.assertTrue(w.rack.isChecked())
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
        self.assertLessEqual(w.zoom.geometry().right(), w.nav.width())
        self.assertEqual(w.zoom.text(), "115%")
        w.zoom.menu().actions()[0].trigger()
        self.assertLessEqual(w.sheet.paper.height() * w.sheet.transform().m11(), w.sheet.viewport().height())
        next(a for a in w.zoom.menu().actions() if a.text() == "125%").trigger()
        self.assertAlmostEqual(w.sheet.transform().m11(), 1.25)
        self.assertEqual(w.zoom.text(), "125%")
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
