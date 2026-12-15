import base64, struct, json, copy
from PyQt5.QtWidgets import (
    QGraphicsView,
    QGraphicsScene,
    QGraphicsItem,
    QGraphicsTextItem,
    QGraphicsPixmapItem,
    QGraphicsPathItem,
    QApplication,
)
from PyQt5.QtCore import Qt, pyqtSignal, QPointF, QRectF, QBuffer, QByteArray, QIODevice
from PyQt5.QtGui import QPainter, QPen, QBrush, QColor, QFont, QPixmap, QImage, QPainterPath
import pypdfium2 as pdfium
from store import uid


def color(v):
    return QColor.fromRgba(int(v) & 0xFFFFFFFF)


def signed(c):
    v = c.rgba()
    return v if v < 2147483648 else v - 4294967296


class InkLine:
    """Keep completed midpoints separate from the provisional tip."""

    def __init__(self, start, pen, kind):
        self.pen = pen
        self.kind = kind
        self.points = [start]
        self.curve = QPainterPath(start)

    def add(self, point):
        last = self.points[-1]
        if point == last:
            return
        mid = (last + point) * 0.5
        if len(self.points) == 1:
            self.curve.lineTo(mid)
        else:
            self.curve.quadTo(last, mid)
        self.points.append(point)

    def path(self):
        path = QPainterPath(self.curve)
        tip = self.points[-1]
        if len(self.points) == 1:
            path.lineTo(tip.x() + 0.001, tip.y())
        else:
            path.lineTo(tip)
        return path


class Box(QGraphicsTextItem):
    preedit = False

    def inputMethodEvent(self, event):
        self.preedit = bool(event.preeditString())
        super().inputMethodEvent(event)

    def mouseDoubleClickEvent(self, event):
        if not self.flags() & QGraphicsItem.ItemIsMovable:
            return
        self.setTextInteractionFlags(Qt.TextEditorInteraction)
        self.setFocus(Qt.MouseFocusReason)
        super().mouseDoubleClickEvent(event)

    def focusOutEvent(self, event):
        self.preedit = False
        super().focusOutEvent(event)
        self.setTextInteractionFlags(Qt.NoTextInteraction)


class Sheet(QGraphicsView):
    mode_changed = pyqtSignal()

    def __init__(self, owner):
        super().__init__()
        self.owner = owner
        self.setScene(QGraphicsScene(self))
        self.setBackgroundBrush(QColor("#eaf0ef"))
        self.setRenderHints(
            QPainter.Antialiasing | QPainter.TextAntialiasing | QPainter.SmoothPixmapTransform
        )
        self.setTransformationAnchor(self.AnchorUnderMouse)
        self.setDragMode(self.RubberBandDrag)
        self.objs = {}
        self.prefix = ""
        self.mode = "select"
        self.drawing = None
        self.ink = QColor("#284b85")
        self.fontsize = 17
        self.pathWidth = 2

    def change(self, mode):
        self.mode = mode
        self.mode_changed.emit()
        self.setDragMode(
            self.ScrollHandDrag
            if mode == "pan"
            else self.RubberBandDrag
            if mode == "select"
            else self.NoDrag
        )
        self.setCursor(
            Qt.IBeamCursor if mode == "text" else Qt.ArrowCursor if mode == "select" else Qt.CrossCursor
        )

    def open(self, doc, pid, p, data, reset=True):
        self.objs = {}
        self.scene().clear()
        self.drawing = None
        self.doc = doc
        self.prefix = doc + "/i/" + pid + "/"
        self.page = copy.deepcopy(p)
        self.rendered = {}
        self.next_order = 0
        self.layers = json.loads(p.get("layers") or "{}")
        w, h = p["w"], p["h"]
        self.paper = QRectF(0, 0, w, h)
        if p["infinite"]:
            self.paper = QRectF(-10000, -10000, 20000, 20000)
        self.scene().setSceneRect(self.paper.adjusted(-35, -35, 35, 35))
        self.scene().addRect(self.paper, QPen(Qt.NoPen), QBrush(color(p["bg"]))).setZValue(-10)
        if p["pdf"] >= 0:
            f = data[doc + "/e"]["pdf"]
            file = self.owner.db.media(data[doc + "/b/" + f]["hash"])
            with pdfium.PdfDocument(str(file)) as pdf:
                page = pdf[p["pdf"]]
                bitmap = page.render(scale=min(3, 2200 / max(page.get_size())))
                im = bitmap.to_pil().convert("RGBA")
                image = QImage(im.tobytes(), im.width, im.height, QImage.Format_RGBA8888).copy()
                l, t, r, b = p["m"]
                pix = self.scene().addPixmap(QPixmap.fromImage(image))
                pix.setPos(l, t)
                pix.setScale((w - l - r) / image.width())
                pix.setZValue(-6)
        elif p["template"] and not p["infinite"]:
            template = p["template"]
            grid = QPen(QColor("#d5dee6"), 0.55)

            def line(x1, y1, x2, y2):
                self.scene().addLine(x1, y1, x2, y2, grid).setZValue(-5)

            if template == 1:
                for y in range(72, int(h) - 20, 26):
                    line(0, y, w, y)
                line(56, 0, 56, h)
            elif template in (2, 3):
                for y in range(0, int(h) + 1, 20):
                    if template == 2:
                        line(0, y + h % 20 / 2, w, y + h % 20 / 2)
                    else:
                        for x in range(0, int(w) + 1, 20):
                            self.scene().addEllipse(
                                x + w % 20 / 2, y + h % 20 / 2, 1.8, 1.8, grid
                            ).setZValue(-5)
                if template == 2:
                    for x in range(0, int(w) + 1, 20):
                        line(x + w % 20 / 2, 0, x + w % 20 / 2, h)
            elif template == 4:
                for y in range(106, int(h * 0.8), 26):
                    line(w * 0.28, y, w, y)
                line(0, 80, w, 80)
                line(0, h * 0.8, w, h * 0.8)
                line(w * 0.28, 80, w * 0.28, h * 0.8)
            elif template == 5:
                for top in range(60, int(h) - 68, 72):
                    for i in range(5):
                        line(36, top + 7 * i, w - 36, top + 7 * i)
        for k in sorted(
            (k for k in data if k.startswith(self.prefix)), key=lambda k: (data[k]["order"], k)
        ):
            self.mount(k, data[k])
        if reset:
            self.resetTransform()
            self.scale(1.15, 1.15)
            # Open at the start of the page regardless of window height.
            self.centerOn(w / 2, 0)
            self.verticalScrollBar().setValue(self.verticalScrollBar().minimum())

    def composing(self):
        return getattr(self.scene().focusItem(), "preedit", False)

    def patch_items(self, data, key):
        if self.page != data[key]:
            return False
        keys = {k for k in data if k.startswith(self.prefix)}
        changed = {k for k in keys if data[k] != self.rendered.get(k)}
        removed = self.objs.keys() - keys
        focus = self.scene().focusItem()
        if focus is not None and focus.data(0) in changed | removed:
            return False
        for k in removed | changed:
            old = self.objs.pop(k, None)
            if old:
                self.scene().removeItem(old[0])
            self.rendered.pop(k, None)
        for k in changed:
            self.mount(k, data[k])
        for i, k in enumerate(sorted(keys, key=lambda k: (data[k]["order"], k))):
            self.objs[k][0].setZValue(i)
        return True

    def mount(self, k, v, ink_path=None):
        self.next_order = max(self.next_order, v.get("order", 0) + 1)
        self.rendered[k] = copy.deepcopy(v)
        t = v["t"]
        if t == "text":
            obj = Box()
            obj.document().setDocumentMargin(0)
            font = QFont("Microsoft YaHei")
            font.setPixelSize(round(v["size"]))
            obj.setFont(font)
            obj.setDefaultTextColor(color(v["color"]))
            obj.setTextWidth(v["width"])
            obj.setPlainText(v["text"])
            obj.setPos(v["x"], v["y"])
            obj.document().contentsChanged.connect(self.owner.dirty)
        elif t == "image":
            loc = self.owner.db.media(self.owner.data[self.doc + "/b/" + v["file"]]["hash"])
            pix = QPixmap()
            pix.loadFromData(loc.read_bytes())
            obj = QGraphicsPixmapItem(pix)
            x, y, r, b = v["box"]
            obj.setPos(x, y)
            obj.setTransform(
                obj.transform().scale((r - x) / max(1, pix.width()), (b - y) / max(1, pix.height()))
            )
            obj.setTransformationMode(Qt.SmoothTransformation)
        else:
            if t == "ink":
                path = ink_path
                if path is None:
                    pts = struct.iter_unpack(">fff", base64.b64decode(v["pts"]))
                    first = next(pts, None)
                    path = QPainterPath()
                    if first is not None:
                        line = InkLine(QPointF(*first[:2]), None, v.get("kind"))
                        for x, y, _ in pts:
                            line.add(QPointF(x, y))
                        path = line.path()
            else:
                path = QPainterPath()
                x, y, r, b = v["box"]
                path.moveTo(x, y)
                path.lineTo(r, b)
            obj = QGraphicsPathItem(path)
            c = color(v["color"])
            if v.get("shown"):
                c.setAlpha(50)
            obj.setPen(QPen(c, v["width"], Qt.SolidLine, Qt.RoundCap, Qt.RoundJoin))
        flags = self.layers.get("layers", {}).get(v.get("layer", "base"), {})
        obj.setVisible(not flags.get("hidden"))
        obj.setFlag(QGraphicsItem.ItemIsSelectable, not flags.get("locked"))
        obj.setFlag(QGraphicsItem.ItemIsMovable, not flags.get("locked"))
        obj.setData(0, k)
        self.scene().addItem(obj)
        obj.setZValue(v.get("order", 0))
        self.objs[k] = (obj, QPointF(obj.pos()))
        return obj

    def flush(self):
        if not self.prefix:
            return
        for k, (o, start) in list(self.objs.items()):
            v = self.owner.data.get(k)
            if v is None:
                continue
            d = o.pos() - start
            if v["t"] == "text":
                v.update(text=o.toPlainText(), x=o.x(), y=o.y())
            elif not d.isNull():
                if "box" in v:
                    v["box"] = [a + b for a, b in zip(v["box"], [d.x(), d.y()] * 2)]
                else:
                    pts = struct.iter_unpack(">fff", base64.b64decode(v["pts"]))
                    v["pts"] = base64.b64encode(
                        b"".join(struct.pack(">fff", x + d.x(), y + d.y(), p) for x, y, p in pts)
                    ).decode()
            if v != self.rendered.get(k):
                self.rendered[k] = copy.deepcopy(v)
            if not d.isNull():
                self.objs[k] = (o, QPointF(o.pos()))

    def append(self, *, ink_path=None, **v):
        k = self.prefix + uid()
        v.update(
            meta="",
            layer=self.layers.get("current", "base"),
            order=self.next_order,
        )
        self.owner.data[k] = v
        obj = self.mount(k, v, ink_path)
        self.scene().clearSelection()
        if ink_path is None:
            obj.setSelected(True)
        self.owner.dirty()
        return obj

    def add_text(self, where, text=""):
        obj = self.append(
            t="text",
            x=where.x(),
            y=where.y(),
            width=max(70, min(340, self.paper.right() - where.x())),
            size=self.fontsize,
            text=text,
            color=signed(self.ink),
        )
        self.change("select")
        obj.setTextInteractionFlags(Qt.TextEditorInteraction)
        obj.setFocus(Qt.MouseFocusReason)
        return obj

    def image(self, img):
        if img.isNull():
            return
        data = QByteArray()
        buf = QBuffer(data)
        buf.open(QIODevice.WriteOnly)
        img.save(buf, "PNG")
        f = "img_" + uid() + ".png"
        self.owner.data[self.doc + "/b/" + f] = self.owner.db.add_blob(bytes(data))
        c = self.mapToScene(self.viewport().rect().center())
        s = min(1, 350 / img.width(), 350 / img.height())
        w, h = img.width() * s, img.height() * s
        self.append(t="image", file=f, box=[c.x() - w / 2, c.y() - h / 2, c.x() + w / 2, c.y() + h / 2])

    def mouseDoubleClickEvent(self, event):
        if self.mode in ("pen", "hl") and event.button() == Qt.LeftButton:
            # Qt sends a double-click instead of a second press for quick dots.
            self.mousePressEvent(event)
            return
        obj = self.itemAt(event.pos())
        pt = self.mapToScene(event.pos())
        if self.mode == "select" and self.paper.contains(pt) and (obj is None or not obj.data(0)):
            self.add_text(pt)
            event.accept()
            return
        super().mouseDoubleClickEvent(event)

    def ink_position(self, event):
        # mapToScene(QPoint) would quantize high-resolution input before zoom.
        return self.viewportTransform().inverted()[0].map(event.localPos())

    def drawForeground(self, painter, rect):
        super().drawForeground(painter, rect)
        if self.drawing is not None:
            painter.save()
            painter.setPen(self.drawing.pen)
            painter.setBrush(Qt.NoBrush)
            painter.drawPath(self.drawing.path())
            painter.restore()

    def extend_ink(self, point, final=False):
        line = self.drawing
        last = line.points[-1]
        zoom = self.transform().m11()
        if not final and (point - last).manhattanLength() * zoom < 0.25:
            return
        # Only the segment from the previous midpoint to the tip changes.
        start = line.curve.currentPosition()
        pad = line.pen.widthF() * 0.5 + 3 / zoom
        bounds = QRectF(start, last).normalized().adjusted(-pad, -pad, pad, pad)
        bounds |= QRectF(last, point).normalized().adjusted(-pad, -pad, pad, pad)
        line.add(point)
        self.viewport().update(self.viewportTransform().mapRect(bounds).toAlignedRect())

    def mousePressEvent(self, e):
        pt = self.ink_position(e)
        if e.button() == Qt.LeftButton and self.paper.contains(pt):
            if self.mode == "text":
                self.add_text(pt)
                return
            if self.mode in ("pen", "hl"):
                c = QColor(self.ink)
                hl = self.mode == "hl"
                if hl:
                    c.setAlpha(105)
                pen = QPen(c, 14 if hl else self.pathWidth, Qt.SolidLine, Qt.RoundCap, Qt.RoundJoin)
                self.drawing = InkLine(pt, pen, 2 if hl else 3)
                self.extend_ink(pt, final=True)
                e.accept()
                return
        super().mousePressEvent(e)

    def mouseMoveEvent(self, e):
        if self.drawing is not None:
            self.extend_ink(self.ink_position(e))
            e.accept()
            return
        super().mouseMoveEvent(e)

    def mouseReleaseEvent(self, e):
        if self.drawing is not None:
            if e.button() != Qt.LeftButton:
                return
            self.extend_ink(self.ink_position(e), final=True)
            line = self.drawing
            self.drawing = None
            b = b"".join(struct.pack(">fff", p.x(), p.y(), 0.6) for p in line.points)
            self.append(
                ink_path=line.path(),
                t="ink",
                pts=base64.b64encode(b).decode(),
                color=signed(line.pen.color()),
                width=line.pen.widthF(),
                kind=line.kind,
            )
            e.accept()
            return
        super().mouseReleaseEvent(e)
        if any(o.pos() != pos for o, pos in self.objs.values()):
            self.owner.dirty()

    def keyPressEvent(self, e):
        focus = self.scene().focusItem()
        if isinstance(focus, Box) and focus.textInteractionFlags() & Qt.TextEditable:
            super().keyPressEvent(e)
            return
        if e.key() == Qt.Key_Delete:
            for obj in self.scene().selectedItems():
                key = obj.data(0)
                if key:
                    del self.objs[key]
                    del self.owner.data[key]
                    self.scene().removeItem(obj)
                    self.owner.dirty()
            return
        if e.key() == Qt.Key_V and e.modifiers() & Qt.ControlModifier:
            cb = QApplication.clipboard()
            if cb.mimeData().hasImage():
                self.image(cb.image())
            elif cb.text():
                self.add_text(self.mapToScene(self.viewport().rect().center()), cb.text())
            return
        super().keyPressEvent(e)

    def wheelEvent(self, e):
        if e.modifiers() & Qt.ControlModifier:
            f = 1.12 if e.angleDelta().y() > 0 else 1 / 1.12
            if 0.12 < self.transform().m11() * f < 10:
                self.scale(f, f)
            return
        super().wheelEvent(e)
