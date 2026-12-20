import copy, sys, io, os, zipfile, json, threading, time
from pathlib import Path
from PyQt5.QtCore import Qt, QTimer, pyqtSignal, QLockFile
from PyQt5.QtWidgets import (
    QApplication, QMainWindow, QLabel, QListWidgetItem, QVBoxLayout, QInputDialog,
    QMessageBox, QFileDialog, QDialog, QTreeWidgetItem, QMenu, QColorDialog, QShortcut,
)
from PyQt5.QtGui import QKeySequence, QImage, QPixmap
from workspace import mount, icon, button, row
from store import Store, packed, stamp, uid, merge
from canvas import signed
from lan import Peer, addresses
import qrcode
import pypdfium2 as pdfium


def page(i):
    return {
        "order": i,
        "w": 595,
        "h": 842,
        "pdf": -1,
        "template": 1,
        "bg": -1,
        "bookmark": False,
        "label": "",
        "notes": "",
        "m": [0, 0, 0, 0],
        "infinite": False,
    }


class Window(QMainWindow):
    message = pyqtSignal(str)

    def __init__(self, db):
        super().__init__()
        self.db = db
        self.data, self.rev = db.snapshot()
        self.base = copy.deepcopy(self.data)
        self.active = None
        self.pending = False
        self.save_due = 0.0
        self.loading = False
        self.page = 0
        self.peer = None
        self.backup_job = None
        self.setWindowTitle("墨记  /  InkNote")
        self.resize(1260, 840)
        self.setMinimumSize(940, 540)
        self.trail = []
        mount(self)
        QShortcut(QKeySequence("Alt+Left"), self, activated=self.back)
        self.timer = QTimer(self)
        self.timer.setSingleShot(True)
        self.timer.timeout.connect(self.autosave)
        self.preview_timer = QTimer(self)
        self.preview_timer.setSingleShot(True)
        self.preview_timer.timeout.connect(self.refresh_markdown)
        QShortcut(QKeySequence.Save, self, activated=self.save)
        self.refresh()
        if self.shelf.count():
            self.open(self.shelf.item(0).data(Qt.UserRole))
        if self.db.info("enabled"):
            self.enable()
        self.autobackup = QTimer(self)
        self.autobackup.timeout.connect(self.backup)
        self.autobackup.start(60000)
        self.backup()

    def navigate(self, ref):
        d = ref.get("doc", "")
        e = self.data.get(d + "/e")
        if not e or e.get("deletedAt"):
            QMessageBox.information(self, "墨记", "关联文档已移除")
            return
        if not self.save():
            return
        self.trail.append((self.active, self.page))
        target = d + "/p/" + ref.get("page", "")
        pages = sorted(
            [k for k in self.data if k.startswith(d + "/p/")], key=lambda k: (self.data[k]["order"], k)
        )
        self.open(d, pages.index(target) if target in pages else 0)
        if self.stack.currentIndex() == 1 and ref.get("region"):
            try:
                l, t, r, b = map(float, ref["region"].split(","))
                self.sheet.centerOn((l + r) / 2, (t + b) / 2)
            except ValueError:
                pass
        if self.stack.currentIndex() == 3:
            for item, node in self.nodes.values():
                if node.get("id") == ref.get("node"):
                    self.tree.setCurrentItem(item)
                    self.tree.scrollToItem(item)
                    break

    def back(self):
        if self.trail:
            d, i = self.trail.pop()
            if d + "/e" in self.data:
                self.open(d, i)

    def mapcontext(self, pos):
        item = self.tree.itemAt(pos)
        if not item:
            return
        target = self.nodes[id(item)][1].get("inkLink")
        if target:
            menu = QMenu(self)
            menu.addAction("打开关联笔记", lambda: self.navigate(target))
            menu.exec_(self.tree.viewport().mapToGlobal(pos))

    def context(self, pos):
        item = self.sheet.itemAt(pos)
        if not item or not item.data(0):
            return
        v = self.data[item.data(0)]
        item.setSelected(True)
        try:
            meta = json.loads(v.get("meta") or "{}")
        except ValueError:
            return
        menu = QMenu(self)
        for k, label in [("source", "打开原文"), ("inkLink", "打开关联位置")]:
            if k in meta:
                menu.addAction(label, lambda checked=False, r=meta[k]: self.navigate(r))
        if not menu.isEmpty():
            menu.exec_(self.sheet.viewport().mapToGlobal(pos))

    def refresh_markdown(self):
        if self.stack.currentIndex() == 2:
            self.preview.setMarkdown(self.md.toPlainText())

    def dirty(self, *args):
        if self.loading or not self.active:
            return
        if self.stack.currentIndex() == 2:
            self.preview_timer.start(120)
        now = time.monotonic()
        if not self.pending:
            self.save_due = now + 12
        self.pending = True
        if self.state.text() != "正在编辑":
            self.state.setText("正在编辑")
        # Keep the first deadline even if a new stroke arrives before every timeout.
        self.timer.start(max(0, min(1100, int((self.save_due - now) * 1000))))

    def style_text(self, v):
        self.sheet.fontsize = v
        for o in self.sheet.scene().selectedItems():
            if hasattr(o, "setFont") and o.data(0) in self.data:
                font = o.font()
                font.setPixelSize(v)
                o.setFont(font)
                self.data[o.data(0)]["size"] = v
                self.sheet.mark_changed(o.data(0))

    def pick(self):
        c = QColorDialog.getColor(self.sheet.ink, self, "笔与文字颜色")
        if not c.isValid():
            return
        self.sheet.ink = c
        self.ink_button.setIcon(icon("dot", c.name()))
        for o in self.sheet.scene().selectedItems():
            if hasattr(o, "setDefaultTextColor"):
                o.setDefaultTextColor(c)
                self.data[o.data(0)]["color"] = signed(c)
                self.sheet.mark_changed(o.data(0))

    def synced(self, notice):
        self.info.setText(notice)
        self.backup()
        if self.rev != self.db.version:
            # The idle save will merge with the new revision. Do not interrupt a drag,
            # a pen stroke, IME composition or an unfinished text edit.
            if self.pending:
                return
            if (self.sheet.drawing is not None or QApplication.mouseButtons() or self.sheet.composing()
                    or (QApplication.activeModalWidget() is not None
                        and QApplication.activeModalWidget() is not getattr(self, "pairing_dialog", None))):
                QTimer.singleShot(600, lambda: self.synced(notice) if self.isVisible() else None)
                return
            self.reload()

    def reload(self):
        doc = self.active
        sheet = self.sheet
        keep = self.stack.currentIndex() == 1 and sheet.prefix and doc == sheet.doc
        if keep:
            key = self.pages[self.page]
            center = sheet.mapToScene(sheet.viewport().rect().center())
            transform = sheet.transform()
            focus = sheet.scene().focusItem()
            cursor = None
            if focus and hasattr(focus, "textCursor") and focus.textInteractionFlags() & Qt.TextEditable:
                cursor = focus.data(0), focus.textCursor().position(), focus.textCursor().anchor()
        self.data, self.rev = self.db.snapshot()
        self.base = copy.deepcopy(self.data)
        self.refresh()
        if doc and doc + "/e" in self.data and not self.data[doc + "/e"].get("deletedAt"):
            if keep and key in self.data:
                pages = sorted((k for k in self.data if k.startswith(doc + "/p/")),
                               key=lambda k: (self.data[k]["order"], k))
                at = pages.index(key)
                if sheet.patch_items(self.data, key):
                    self.pages, self.page = pages, at
                    self.update_pager()
                    self.heading.setText(self.data[doc + "/e"]["name"][:48])
                    self.heading.setToolTip(self.data[doc + "/e"]["name"])
                    return
                self.open(doc, at)
                sheet.setTransform(transform)
                sheet.centerOn(center)
                if cursor and cursor[0] in sheet.objs:
                    obj = sheet.objs[cursor[0]][0]
                    if hasattr(obj, "textCursor") and obj.flags() & obj.ItemIsMovable:
                        obj.setTextInteractionFlags(Qt.TextEditorInteraction)
                        obj.setFocus(Qt.OtherFocusReason)
                        tc = obj.textCursor()
                        end = obj.document().characterCount() - 1
                        tc.setPosition(min(end, cursor[2]))
                        tc.setPosition(min(end, cursor[1]), tc.KeepAnchor)
                        obj.setTextCursor(tc)
            else:
                self.open(doc, self.page)
        elif self.shelf.count():
            self.open(self.shelf.item(0).data(Qt.UserRole))
        else:
            self.active = None
            self.stack.setCurrentIndex(0)

    def refresh(self, *args):
        self.shelf.clear()
        q = self.find.text().strip().casefold()
        docs = [
            v
            for k, v in self.data.items()
            if k.endswith("/e") and not v.get("deletedAt") and v["type"] != "FOLDER"
        ]
        hits = {
            k.split("/")[0]
            for k, v in self.data.items()
            if q and any(q in v.get(f, "").casefold() for f in ("text", "label", "notes"))
        }
        for e in sorted(docs, key=lambda e: -e["modified"]):
            if q and q not in e["name"].casefold() and e["id"] not in hits:
                continue
            kind, title, tone = {
                "MARKDOWN": ("md", "Markdown", "#167f75"),
                "XMIND": ("map", "思维导图", "#7864ad"),
                "NOTEBOOK": ("pdf", "PDF", "#bf5845") if e.get("pdf") else ("book", "笔记", "#39617d"),
            }[e["type"]]
            item = QListWidgetItem(icon(kind, tone), "  " + e["name"])
            item.setToolTip(title + " · " + e["name"])
            item.setData(Qt.UserRole, e["id"])
            self.shelf.addItem(item)
            if e["id"] == self.active:
                self.shelf.setCurrentItem(item)

    def update_pager(self):
        infinite = self.sheet.page.get("infinite", False)
        self.pager.setVisible(not infinite)
        self.n.setText("%d / %d" % (self.page + 1, len(self.pages)))
        self.prev_page.setEnabled(self.page > 0)
        self.next_page.setEnabled(self.page + 1 < len(self.pages))

    def open(self, d, i=0):
        self.sheet.finish_ink()
        if self.pending and not self.save():
            return
        if d + "/e" not in self.data:
            return
        self.preview_timer.stop()
        self.sheet.scene().clearFocus()
        self.loading = True
        self.sheet.prefix = ""
        self.active = d
        root = self.data[d + "/e"]
        self.heading.setText(root["name"][:48])
        self.heading.setToolTip(root["name"])
        self.state.setText("已保存在电脑")
        try:
            if root["type"] == "NOTEBOOK":
                self.pages = sorted(
                    [k for k in self.data if k.startswith(d + "/p/")],
                    key=lambda k: (self.data[k]["order"], k),
                )
                self.page = max(0, min(i, len(self.pages) - 1))
                key = self.pages[self.page]
                self.stack.setCurrentIndex(1)
                self.sheet.open(d, key.split("/")[-1], self.data[key], self.data)
                self.update_pager()
                self.sheet.setFocus()
                self.sheet.setToolTip("双击空白处打字，按 Ctrl 滚轮缩放，右键查看来源，Alt + ← 返回")
            elif root["type"] == "MARKDOWN":
                self.md.setPlainText(self.data[d + "/md"]["text"])
                self.preview.setMarkdown(self.md.toPlainText())
                self.stack.setCurrentIndex(2)
            else:
                self.loadmap()
                self.stack.setCurrentIndex(3)
        except Exception as exc:
            self.blank.setText("无法打开此文档 · " + str(exc))
            self.stack.setCurrentIndex(0)
        finally:
            self.loading = False

    def loadmap(self):
        self.tree.clear()
        self.mapkey = next(k for k in self.data if k.startswith(self.active + "/b/"))
        self.origin = self.db.media(self.data[self.mapkey]["hash"])
        with zipfile.ZipFile(self.origin) as z:
            if "content.json" not in z.namelist():
                raise ValueError("旧版 XMind 请在平板上另存后再打开")
            self.sheets = json.loads(z.read("content.json"))
        self.nodes = {}

        def populate(node, parent):
            item = QTreeWidgetItem(parent, [node.get("title", "")])
            self.nodes[id(item)] = (item, node)
            item.setFlags(item.flags() | Qt.ItemIsEditable)
            for group in node.get("children", {}).values():
                for child in group:
                    populate(child, item)

        for sheet in self.sheets:
            populate(sheet["rootTopic"], self.tree)
        self.tree.expandAll()

    def addnode(self):
        i = self.tree.currentItem() or self.tree.topLevelItem(0)
        if not i:
            return
        text, ok = QInputDialog.getText(self, "子节点", "标题")
        if ok and text:
            n = {"id": uid(), "class": "topic", "title": text}
            self.nodes[id(i)][1].setdefault("children", {}).setdefault("attached", []).append(n)
            child = QTreeWidgetItem(i, [text])
            self.nodes[id(child)] = (child, n)
            child.setFlags(child.flags() | Qt.ItemIsEditable)
            i.setExpanded(True)
            self.dirty()

    def autosave(self):
        # A merge may rebuild the scene. Wait until the current stroke is stored.
        if self.stack.currentIndex() == 1 and (
            self.sheet.drawing is not None or self.sheet.composing() or QApplication.mouseButtons()
        ):
            self.timer.start(350)
            return
        self.save()

    def save(self):
        if self.sheet.drawing is not None:
            self.timer.start(350)
            return False
        if not self.pending or not self.active:
            return True
        self.timer.stop()
        d = self.active
        try:
            if self.stack.currentIndex() == 1:
                self.sheet.flush()
            elif self.stack.currentIndex() == 2:
                self.data[d + "/md"]["text"] = self.md.toPlainText()
            elif self.stack.currentIndex() == 3:
                for i, n in self.nodes.values():
                    n["title"] = i.text(0)
                buf = io.BytesIO()
                with (
                    zipfile.ZipFile(self.origin) as old,
                    zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as out,
                ):
                    for name in old.namelist():
                        out.writestr(
                            name, packed(self.sheets) if name == "content.json" else old.read(name)
                        )
                self.data[self.mapkey] = self.db.add_blob(buf.getvalue())
            self.data[d + "/e"]["modified"] = stamp()
            reload = False
            with self.db.lock:
                if self.db.version != self.rev:
                    self.data, n = merge(self.base, self.data, self.db.data)
                    if n:
                        self.info.setText("冲突内容已另存副本")
                    reload = True
                changed = self.db.commit(self.data, self.db.version)
                if not reload:
                    # Advance the merge base by the exact committed delta.
                    # A concurrent revision below triggers a full reload.
                    for key in changed:
                        if key in self.data:
                            self.base[key] = copy.deepcopy(self.data[key])
                        else:
                            self.base.pop(key, None)
                    self.rev = self.db.version
            self.pending = False
            self.state.setText("已保存在电脑")
            if reload:
                self.reload()
            return True
        except Exception as e:
            self.save_due = time.monotonic() + 12
            self.state.setText("未保存 · " + str(e))
            return False

    def turn(self, by):
        target = self.page + by
        if 0 <= target < len(self.pages) and target != self.page:
            self.open(self.active, target)

    def addpage(self):
        if self.sheet.page.get("infinite") or not self.save():
            return
        self.data[self.active + "/p/" + uid()] = page(len(self.pages))
        self.dirty()
        self.open(self.active, len(self.pages))

    def image(self):
        f, _ = QFileDialog.getOpenFileName(
            self, "插入图片", "", "图片 (*.png *.jpg *.jpeg *.bmp *.webp)"
        )
        if f:
            self.sheet.image(QImage(f))

    def create(self):
        t, ok = QInputDialog.getItem(self, "新建", "类型", ["笔记本", "Markdown"], editable=False)
        if not ok:
            return
        name, ok = QInputDialog.getText(self, "新建", "标题")
        if ok and name.strip():
            self.add(name.strip(), "NOTEBOOK" if t == "笔记本" else "MARKDOWN")

    def import_file(self):
        f, _ = QFileDialog.getOpenFileName(
            self, "导入", "", "支持的文件 (*.md *.markdown *.pdf *.xmind)"
        )
        if f:
            try:
                path = Path(f)
                self.add(
                    path.stem,
                    {".pdf": "NOTEBOOK", ".xmind": "XMIND"}.get(path.suffix.lower(), "MARKDOWN"),
                    path,
                )
            except Exception as exc:
                self.reload()
                QMessageBox.warning(self, "导入失败", str(exc))

    def add(self, name, t, path=None):
        if not self.save():
            return
        d = uid()
        e = dict(
            id=d,
            name=name,
            type=t,
            modified=stamp(),
            created=stamp(),
            color=-12751883,
            parent=None,
            starred=False,
        )
        self.data[d + "/e"] = e
        if t == "NOTEBOOK":
            e.update(pdf="source.pdf" if path else "", layout=0)
            if path:
                with pdfium.PdfDocument(str(path)) as pdf:
                    if not len(pdf):
                        raise ValueError("没有页面")
                    for ix in range(len(pdf)):
                        w, h = pdf.get_page_size(ix)
                        self.data[d + "/p/" + uid()] = dict(page(ix), w=w, h=h, template=0, pdf=ix)
                self.data[d + "/b/source.pdf"] = self.db.add_blob(path.read_bytes())
            else:
                self.data[d + "/p/" + uid()] = page(0)
        elif t == "MARKDOWN":
            self.data[d + "/md"] = dict(text=path.read_text("utf-8-sig") if path else "# " + name + "\n")
        else:
            with zipfile.ZipFile(path) as z:
                json.loads(z.read("content.json"))
            self.data[d + "/b/" + d + ".xmind"] = self.db.add_blob(path.read_bytes())
        with self.db.lock:
            if self.db.version != self.rev:
                self.data, _ = merge(self.base, self.data, self.db.data)
            self.db.commit(self.data, self.db.version)
        self.active = d
        self.page = 0
        self.find.clear()
        self.reload()
        self.backup()

    def rename(self):
        if self.active:
            e = self.data[self.active + "/e"]
            text, ok = QInputDialog.getText(self, "重命名", "标题", text=e["name"])
            if ok and text.strip():
                e["name"] = text.strip()
                self.heading.setText(e["name"][:48])
                self.heading.setToolTip(e["name"])
                self.dirty()
                self.refresh()

    def backup(self):
        if self.backup_job and self.backup_job.is_alive():
            return
        if not self.db.data or self.db.saved_day == time.strftime("%Y-%m-%d"):
            return

        def task():
            try:
                self.db.backup()
            except Exception as exc:
                self.message.emit("备份失败 · " + str(exc))

        self.backup_job = threading.Thread(target=task, daemon=True)
        self.backup_job.start()

    def daily(self):
        if not self.save():
            return
        paths = sorted(self.db.archive.glob("*.ink"), reverse=True)
        if not paths:
            self.backup()
            QMessageBox.information(self, "每日备份", "书架有内容时每天自动备份，最多保留七天。")
            return
        names = [p.stem for p in paths]
        when, ok = QInputDialog.getItem(
            self, "每日备份", "选择日期，下一步选择要恢复的笔记", names, editable=False
        )
        if not ok:
            return
        try:
            path = paths[names.index(when)]
            docs = [
                v
                for k, v in self.db.daily_data(path).items()
                if k.endswith("/e") and v["type"] != "FOLDER"
            ]
            if not docs:
                return
            titles = [v["name"] + "   ·   " + v["id"][:6] for v in docs]
            value, ok = QInputDialog.getItem(
                self, "从备份恢复", "恢复为副本，保留当前内容", titles, editable=False
            )
            if ok:
                self.active = self.db.restore_day(path, docs[titles.index(value)]["id"])
                self.reload()
        except Exception as exc:
            QMessageBox.warning(self, "未能恢复", str(exc))

    def history(self):
        if not self.save():
            return
        rows = self.db.history()
        if not rows:
            QMessageBox.information(self, "历史版本", "保存下一次修改后，这里会保留上个版本。")
            return
        labels = [
            time.strftime("%m-%d %H:%M:%S", time.localtime(t / 1000)) + "   " + name + "  #" + str(i)
            for i, t, name in rows
        ]
        item, ok = QInputDialog.getItem(self, "恢复为副本", "保留原件，另建副本", labels, editable=False)
        if ok:
            self.active = self.db.restore(rows[labels.index(item)][0])
            self.reload()

    def enable(self):
        if not self.peer:
            self.peer = Peer(self.db, self.message.emit)
            threading.Thread(target=self.peer.serve, daemon=True).start()
            self.info.setText("等待平板 · 同一局域网")
            with self.db.lock:
                self.db.commit(self.db.data, self.db.version, dict(enabled=True))

    def pair(self):
        self.enable()
        dialog = QDialog(self)
        dialog.setWindowTitle("同步到平板")
        self.pairing_dialog = dialog
        l = QVBoxLayout(dialog)
        l.addWidget(QLabel("在平板书架中打开「电脑同步」并扫码。配对码 3 分钟有效。"))
        qr = qrcode.make(self.peer.qr(), box_size=5, border=4)
        buf = io.BytesIO()
        qr.save(buf, format="PNG")
        pix = QPixmap()
        pix.loadFromData(buf.getvalue())
        label = QLabel()
        label.setAlignment(Qt.AlignCenter)
        label.setPixmap(pix)
        l.addWidget(label)
        l.addWidget(QLabel("当前地址   " + ("   ".join(addresses()) or "请先连接局域网")))

        def disable():
            self.peer.stop.set()
            self.peer = None
            with self.db.lock:
                self.db.commit(self.db.data, self.db.version, dict(enabled=False, paired={}))
            self.info.setText("仅本地保存")
            dialog.reject()

        l.addWidget(row(button("解除配对并关闭同步", disable), button("完成", dialog.accept)))
        dialog.exec_()
        self.pairing_dialog = None
        if self.peer:
            self.peer.ticket = ""

    def closeEvent(self, e):
        self.sheet.finish_ink()
        if not self.save():
            e.ignore()
            QMessageBox.warning(self, "保存失败", self.state.text())
            return
        if self.peer:
            self.peer.stop.set()
        if self.backup_job:
            self.backup_job.join(3)
        e.accept()


if __name__ == "__main__":
    QApplication.setAttribute(Qt.AA_UseHighDpiPixmaps)
    app = QApplication(sys.argv)
    root = Path(os.getenv("LOCALAPPDATA", str(Path.home()))) / "InkNote"
    if "--check" in sys.argv:
        import tempfile

        sandbox = tempfile.TemporaryDirectory()
        root = Path(sandbox.name)
    root.mkdir(exist_ok=True)
    lock = QLockFile(str(root / "app.lock"))
    if not lock.tryLock(100):
        QMessageBox.information(None, "墨记", "墨记已在运行。")
        sys.exit(0)
    win = Window(Store(root))
    if "--check" in sys.argv:
        win.setAttribute(Qt.WA_DontShowOnScreen)
        win.add("离线启动检查", "MARKDOWN")
        win.show()
        app.processEvents()
        assert win.db.data and win.db.archive.is_dir()
        win.close()
        win.db.db.close()
        lock.unlock()
        sandbox.cleanup()
        sys.exit(0)
    win.show()
    sys.exit(app.exec_())
