import base64, struct, json, copy
from collections import OrderedDict
from math import floor
from PyQt5.QtWidgets import (
    QGraphicsView,
    QGraphicsScene,
    QGraphicsItem,
    QGraphicsTextItem,
    QGraphicsPixmapItem,
    QGraphicsPathItem,
    QApplication,
)
from PyQt5.QtCore import Qt, QEvent, pyqtSignal, QPointF, QRectF, QBuffer, QByteArray, QIODevice, QTimer
from PyQt5.QtGui import QPainter, QPen, QBrush, QColor, QFont, QPixmap, QImage, QPainterPath, QPolygonF, QTabletEvent
import pypdfium2 as pdfium
from store import uid


def color(v):
    return QColor.fromRgba(int(v) & 0xFFFFFFFF)


def signed(c):
    v = c.rgba()
    return v if v < 2147483648 else v - 4294967296


class InkLine:

    def __init__(self, start, pen, kind, tablet=False):
        self.pen = pen
        self.display_pen = pen
        self.kind = kind
        self.tablet = tablet
        self.blocks = []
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
        if self.pen is not None and (len(self.points) - 1) % 64 == 0:
            self.blocks.append((self.curve.controlPointRect(), self.curve))
            self.curve = QPainterPath(mid)

    def path(self, exposed=None):
        path = QPainterPath()
        adjacent = False
        for box, curve in self.blocks:
            if exposed is not None and not exposed.intersects(box.adjusted(-0.01, -0.01, 0.01, 0.01)):
                adjacent = False
                continue
            if adjacent:
                path.connectPath(curve)
            else:
                path.addPath(curve)
            adjacent = True
        tail = QPainterPath(self.curve)
        tip = self.points[-1]
        if len(self.points) == 1:
            tail.lineTo(tip.x() + 0.001, tip.y())
        else:
            tail.lineTo(tip)
        if path.isEmpty():
            return tail
        if adjacent:
            path.connectPath(tail)
        else:
            path.addPath(tail)
        return path


def stored_ink_path(encoded):
    points = struct.iter_unpack(">fff", base64.b64decode(encoded))
    first = next(points, None)
    path = QPainterPath()
    if first is None:
        return path
    x, y, _ = first
    path.moveTo(x, y)
    single = True
    for nx, ny, _ in points:
        if x == nx and y == ny:
            continue
        mx, my = (x + nx) * 0.5, (y + ny) * 0.5
        if single:
            path.lineTo(mx, my)
            single = False
        else:
            path.quadTo(x, y, mx, my)
        x, y = nx, ny
    path.lineTo(x + 0.001 if single else x, y)
    return path


class DottedPaper(QGraphicsItem):

    def __init__(self, paper):
        super().__init__()
        self.setFlag(QGraphicsItem.ItemUsesExtendedStyleOption)
        self.setAcceptedMouseButtons(Qt.NoButton)
        self.area = QRectF(paper)
        self.pen = QPen(QColor("#aeb8c6"), 1.8, Qt.SolidLine, Qt.RoundCap)
        width = paper.width()
        self.row = QPolygonF([QPointF(x + width % 20 / 2, 0) for x in range(0, int(width) + 1, 20)])
        self.top = paper.height() % 20 / 2
        self.setZValue(-5)

    def boundingRect(self):
        return self.area

    def paint(self, painter, option, widget=None):
        bounds = option.exposedRect.adjusted(-1, -1, 1, 1)
        first = max(0, int((bounds.top() - self.top) // 20))
        y = self.top + first * 20
        painter.save()
        painter.setClipRect(self.area, Qt.IntersectClip)
        painter.setPen(self.pen)
        painter.translate(0, y)
        while y <= min(self.area.bottom(), bounds.bottom()):
            painter.drawPoints(self.row)
            painter.translate(0, 20)
            y += 20
        painter.restore()


class TrackedPosition:
    def itemChange(self, change, value):
        if change == QGraphicsItem.ItemPositionHasChanged and self.scene() is not None:
            for view in self.scene().views():
                if isinstance(view, Sheet):
                    view.mark_changed(self.data(0), moving=True)
        return super().itemChange(change, value)


class InkItem(TrackedPosition, QGraphicsPathItem):
    pass


class Picture(TrackedPosition, QGraphicsPixmapItem):
    pass


class Box(TrackedPosition, QGraphicsTextItem):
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


class SheetTiles:
    side = 256
    margin = 3
    limit = 160

    def __init__(self):
        self.tiles = OrderedDict()
        self.scale = 0

    def clear(self):
        self.tiles.clear()

    def positions(self, area):
        for y in range(floor(area.top() / self.side), floor(area.bottom() / self.side) + 1):
            for x in range(floor(area.left() / self.side), floor(area.right() / self.side) + 1):
                yield x * self.side, y * self.side

    def draw(self, view, event):
        ratio = view.viewport().devicePixelRatioF()
        transform = view.viewportTransform()
        scale = transform.m11() * ratio
        preview = view.zoom_idle.isActive() and self.tiles and self.scale * .75 <= scale <= self.scale * 1.5
        if scale != self.scale and not preview:
            self.clear()
            self.scale = scale
        factor = scale / self.scale
        dx, dy = round(transform.dx() * ratio), round(transform.dy() * ratio)
        rect = event.rect()
        area = QRectF((rect.x() * ratio - dx) / factor, (rect.y() * ratio - dy) / factor,
                      rect.width() * ratio / factor, rect.height() * ratio / factor)
        painter = QPainter(view.viewport())
        painter.translate(dx / ratio, dy / ratio)
        painter.scale(factor / ratio, factor / ratio)
        painter.setRenderHint(QPainter.SmoothPixmapTransform, factor != 1)
        for x, y in self.positions(area):
            key = x, y
            tile = self.tiles.get(key)
            if tile is None:
                edge = self.side + 2 * self.margin
                tile = QPixmap(edge, edge)
                if tile.isNull():
                    painter.end()
                    self.clear()
                    return False
                tile.fill(view.backgroundBrush().color())
                bounds = QRectF((x - self.margin) / self.scale, (y - self.margin) / self.scale,
                                edge / self.scale, edge / self.scale)
                target = QPainter(tile)
                target.setRenderHints(view.renderHints())
                view.scene().render(target, QRectF(tile.rect()), bounds, Qt.IgnoreAspectRatio)
                target.end()
                self.tiles[key] = tile
                if len(self.tiles) > self.limit:
                    self.tiles.popitem(last=False)
            else:
                self.tiles.move_to_end(key)
            painter.drawPixmap(x, y, tile, self.margin, self.margin, self.side, self.side)
        if view.drawing is not None:
            painter.setWorldTransform(transform)
            painter.setRenderHints(view.renderHints())
            view.drawForeground(painter, transform.inverted()[0].mapRect(QRectF(rect)))
        painter.end()
        return True

    def append(self, item):
        if not self.tiles or not item.isVisible():
            return
        path = item.path()
        pen = item.pen()
        bounds = path.controlPointRect()
        pad = pen.widthF() * self.scale / 2 + 2
        area = QRectF(bounds.topLeft() * self.scale, bounds.bottomRight() * self.scale)
        area.adjust(-pad, -pad, pad, pad)
        for (x, y), tile in self.tiles.items():
            if not area.intersects(QRectF(x, y, self.side, self.side)):
                continue
            painter = QPainter(tile)
            painter.setRenderHint(QPainter.Antialiasing)
            painter.translate(self.margin - x, self.margin - y)
            painter.scale(self.scale, self.scale)
            painter.setPen(pen)
            painter.drawPath(path)
            painter.end()


class Sheet(QGraphicsView):
    mode_changed = pyqtSignal()
    zoom_changed = pyqtSignal(float)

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
        self.changed_keys = set()
        self.prefix = ""
        self.mode = "select"
        self.drawing = None
        self.ink = QColor("#284b85")
        self.fontsize = 17
        self.pathWidth = 2
        self.ink_widths = set()
        self.hairlines = set()
        self.cache = SheetTiles()
        self.scene().selectionChanged.connect(self.invalidate_cache)
        self.zoom_idle = QTimer(self)
        self.zoom_idle.setSingleShot(True)
        self.zoom_idle.timeout.connect(self.viewport().update)

    def invalidate_cache(self):
        if self.cache.tiles:
            self.cache.clear()
            self.viewport().update()

    def paintEvent(self, event):
        if (len(self.objs) >= 512 and self.mode in ("pan", "pen", "hl")
                and not self.scene().selectedItems() and self.cache.draw(self, event)):
            return
        super().paintEvent(event)

    def change(self, mode):
        if self.drawing is not None:
            self.finish_ink()
        if mode != "select":
            focus = self.scene().focusItem()
            if isinstance(focus, Box):
                if focus.preedit:
                    QApplication.inputMethod().commit()
                focus.setTextInteractionFlags(Qt.NoTextInteraction)
            self.scene().setFocusItem(None)
            self.scene().clearSelection()
        if mode in ("select", "text"):
            self.invalidate_cache()
        self.mode = mode
        self.setInteractive(mode != "pan")
        self.mode_changed.emit()
        self.setDragMode(
            self.ScrollHandDrag
            if mode == "pan"
            else self.RubberBandDrag
            if mode == "select"
            else self.NoDrag
        )
        if mode != "pan":
            self.setCursor(
                Qt.IBeamCursor if mode == "text" else Qt.ArrowCursor if mode == "select" else Qt.CrossCursor
            )

    def update_paper_color(self):
        if not self.prefix or not hasattr(self, "paper_item"):
            return
        background = color(self.page["bg"])
        if self.page["pdf"] < 0 and background == QColor(Qt.white) and self.owner.palette_name == "米白":
            background = QColor("#fbf8f0")
        self.invalidate_cache()
        self.paper_item.setBrush(QBrush(background))

    def open(self, doc, pid, p, data, reset=True):
        self.invalidate_cache()
        self.zoom_idle.stop()
        self.objs = {}
        self.changed_keys.clear()
        self.ink_widths.clear()
        self.hairlines.clear()
        self.scene().clear()
        self.drawing = None
        self.doc = doc
        self.prefix = doc + "/i/" + pid + "/"
        self.page = copy.deepcopy(p)
        self.rendered = {}
        self.media_hashes = {}
        self.next_order = 0
        self.layers = json.loads(p.get("layers") or "{}")
        w, h = p["w"], p["h"]
        self.paper = QRectF(0, 0, w, h)
        if p.get("infinite"):
            self.paper = QRectF(-10000, -10000, 20000, 20000)
        self.scene().setSceneRect(self.paper.adjusted(-35, -35, 35, 35))
        self.paper_item = self.scene().addRect(self.paper, QPen(Qt.NoPen))
        self.paper_item.setZValue(-10)
        self.update_paper_color()
        if p["pdf"] >= 0:
            f = data[doc + "/e"]["pdf"]
            key = doc + "/b/" + f
            self.media_hashes[key] = data[key]["hash"]
            file = self.owner.db.media(self.media_hashes[key])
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
        elif p["template"] and not p.get("infinite"):
            template = p["template"]
            grid = QPen(QColor("#d5dee6"), 0.55)

            def line(x1, y1, x2, y2):
                self.scene().addLine(x1, y1, x2, y2, grid).setZValue(-5)

            if template == 1:
                for y in range(72, int(h) - 20, 26):
                    line(0, y, w, y)
                line(56, 0, 56, h)
            elif template == 2:
                for y in range(0, int(h) + 1, 20):
                    line(0, y + h % 20 / 2, w, y + h % 20 / 2)
                for x in range(0, int(w) + 1, 20):
                    line(x + w % 20 / 2, 0, x + w % 20 / 2, h)
            elif template == 3:
                self.scene().addItem(DottedPaper(self.paper))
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
        if p.get("infinite"):
            content = QRectF()
            for obj, _ in self.objs.values():
                if obj.isVisible():
                    content |= obj.sceneBoundingRect()
            self.include_content(content)
        if reset:
            self.resetTransform()
            self.scale(1.15, 1.15)
            if p.get("infinite"):
                self.centerOn(content.center() if not content.isEmpty() else QPointF(w / 2, h / 2))
            else:
                self.centerOn(w / 2, 0)
                self.verticalScrollBar().setValue(self.verticalScrollBar().minimum())

    def include_content(self, bounds):
        if self.page.get("infinite") and not bounds.isEmpty() and not self.paper.contains(bounds):
            self.paper |= bounds.adjusted(-2000, -2000, 2000, 2000)
            self.paper_item.setRect(self.paper)
            self.scene().setSceneRect(self.paper.adjusted(-35, -35, 35, 35))

    def composing(self):
        return getattr(self.scene().focusItem(), "preedit", False)

    def patch_items(self, data, key):
        if self.page != data[key] or any(
            data.get(k, {}).get("hash") != digest for k, digest in self.media_hashes.items()
        ):
            return False
        keys = {k for k in data if k.startswith(self.prefix)}
        changed = {k for k in keys if k not in self.objs or data[k] != self.rendered.get(k)}
        removed = self.objs.keys() - keys
        focus = self.scene().focusItem()
        if focus is not None and focus.data(0) in changed | removed:
            return False
        for k in removed | changed:
            self.changed_keys.discard(k)
            old = self.objs.pop(k, None)
            if old:
                self.scene().removeItem(old[0])
            self.rendered.pop(k, None)
        for k in changed:
            obj = self.mount(k, data[k])
            if obj.isVisible() and self.page.get("infinite"):
                self.include_content(obj.sceneBoundingRect())
        if removed or changed:
            self.invalidate_cache()
            for i, k in enumerate(sorted(keys, key=lambda k: (data[k]["order"], k))):
                self.objs[k][0].setZValue(i)
            self.next_order = max(self.next_order, len(keys))
        return True

    def update_ink_scale(self):
        self.zoom_changed.emit(self.transform().m11() * 100)
        zoom = self.transform().m11() * self.viewport().devicePixelRatioF()
        thin = {width for width in self.ink_widths if width * zoom < 1}
        changed = thin ^ self.hairlines
        self.hairlines = thin
        if not changed:
            return
        self.invalidate_cache()
        for key, (obj, _) in self.objs.items():
            item = self.rendered[key]
            if item["t"] == "ink" and item.get("kind") != 2 and item["width"] in changed:
                pen = obj.pen()
                pen.setWidthF(0 if item["width"] in thin else item["width"])
                obj.setPen(pen)

    def scale(self, sx, sy):
        super().scale(sx, sy)
        self.update_ink_scale()

    def setTransform(self, matrix, combine=False):
        super().setTransform(matrix, combine)
        self.update_ink_scale()

    def resetTransform(self):
        super().resetTransform()
        self.update_ink_scale()

    def set_zoom(self, value):
        if self.drawing is not None or not self.prefix:
            return
        self.zoom_idle.stop()
        center = self.mapToScene(self.viewport().rect().center())
        if value == "fit":
            bounds = self.paper
            if self.page.get("infinite"):
                bounds = QRectF()
                for obj, _ in self.objs.values():
                    if obj.isVisible():
                        bounds |= obj.sceneBoundingRect()
                if bounds.isEmpty():
                    bounds = QRectF(0, 0, self.page["w"], self.page["h"])
            center = bounds.center()
            value = min((self.viewport().width() - 40) / max(1, bounds.width()),
                        (self.viewport().height() - 40) / max(1, bounds.height()))
            value = max(0.001, min(value, 4))
        factor = value / self.transform().m11()
        self.scale(factor, factor)
        self.centerOn(center)
        self.viewport().update()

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
            obj.document().contentsChanged.connect(lambda: self.mark_changed(k))
        elif t == "image":
            key = self.doc + "/b/" + v["file"]
            self.media_hashes[key] = self.owner.data[key]["hash"]
            loc = self.owner.db.media(self.media_hashes[key])
            pix = QPixmap()
            pix.loadFromData(loc.read_bytes())
            obj = Picture(pix)
            x, y, r, b = v["box"]
            obj.setPos(x, y)
            obj.setTransform(
                obj.transform().scale((r - x) / max(1, pix.width()), (b - y) / max(1, pix.height()))
            )
            obj.setTransformationMode(Qt.SmoothTransformation)
        else:
            if t == "ink":
                path = ink_path if ink_path is not None else stored_ink_path(v["pts"])
            else:
                path = QPainterPath()
                x, y, r, b = v["box"]
                path.moveTo(x, y)
                path.lineTo(r, b)
            obj = InkItem(path)
            c = color(v["color"])
            if v.get("shown"):
                c.setAlpha(50)
            width = v["width"]
            if t == "ink" and v.get("kind") != 2:
                self.ink_widths.add(width)
                if width * self.transform().m11() * self.viewport().devicePixelRatioF() < 1:
                    self.hairlines.add(width)
                    width = 0
            obj.setPen(QPen(c, width, Qt.SolidLine, Qt.RoundCap, Qt.RoundJoin))
        flags = self.layers.get("layers", {}).get(v.get("layer", "base"), {})
        obj.setVisible(not flags.get("hidden"))
        obj.setFlag(QGraphicsItem.ItemIsSelectable, not flags.get("locked"))
        obj.setFlag(QGraphicsItem.ItemIsMovable, not flags.get("locked"))
        obj.setData(0, k)
        obj.setFlag(QGraphicsItem.ItemSendsGeometryChanges)
        self.scene().addItem(obj)
        obj.setZValue(v.get("order", 0))
        self.objs[k] = (obj, QPointF(obj.pos()))
        return obj

    def mark_changed(self, key, moving=False):
        if key in self.objs:
            self.invalidate_cache()
            self.changed_keys.add(key)
            if not moving or not self.owner.pending:
                self.owner.dirty()

    def flush(self):
        if not self.prefix:
            return
        for k in tuple(self.changed_keys):
            o, start = self.objs[k]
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
            self.changed_keys.discard(k)

    def can_insert(self):
        layer = self.layers.get("current", "base")
        flags = self.layers.get("layers", {}).get(layer, {})
        if flags.get("locked") or flags.get("hidden"):
            self.owner.state.setText("当前图层已锁定或隐藏")
            return False
        return True

    def append(self, *, ink_path=None, **v):
        if not self.can_insert():
            return None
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
            self.invalidate_cache()
            obj.setSelected(True)
        else:
            self.cache.append(obj)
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
        if obj is None:
            return None
        self.change("select")
        obj.setTextInteractionFlags(Qt.TextEditorInteraction)
        obj.setFocus(Qt.MouseFocusReason)
        return obj

    def image(self, img):
        if img.isNull() or not self.can_insert():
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
        return self.viewportTransform().inverted()[0].map(event.localPos())

    def drawForeground(self, painter, rect):
        super().drawForeground(painter, rect)
        if self.drawing is not None:
            painter.save()
            painter.setPen(self.drawing.display_pen)
            painter.setBrush(Qt.NoBrush)
            pad = self.drawing.pen.widthF() * 0.5 + 3 / self.transform().m11()
            painter.drawPath(self.drawing.path(rect.adjusted(-pad, -pad, pad, pad)))
            painter.restore()

    def extend_ink(self, point, final=False):
        line = self.drawing
        last = line.points[-1]
        zoom = self.transform().m11()
        if not final and (point - last).manhattanLength() * zoom < 0.25:
            return
        start = line.curve.currentPosition()
        pad = line.pen.widthF() * 0.5 + 3 / zoom
        bounds = QRectF(start, last).normalized().adjusted(-pad, -pad, pad, pad)
        bounds |= QRectF(last, point).normalized().adjusted(-pad, -pad, pad, pad)
        line.add(point)
        self.viewport().update(self.viewportTransform().mapRect(bounds).toAlignedRect())

    def begin_ink(self, pt, tablet=False):
        if self.drawing is not None or not self.can_insert():
            return
        if self.zoom_idle.isActive():
            self.zoom_idle.stop()
            self.viewport().update()
        c = QColor(self.ink)
        hl = self.mode == "hl"
        if hl:
            c.setAlpha(105)
        pen = QPen(c, 14 if hl else self.pathWidth, Qt.SolidLine, Qt.RoundCap, Qt.RoundJoin)
        self.drawing = InkLine(pt, pen, 2 if hl else 3, tablet)
        if not hl and pen.widthF() * self.transform().m11() * self.viewport().devicePixelRatioF() < 1:
            self.drawing.display_pen = QPen(pen)
            self.drawing.display_pen.setWidthF(0)
        self.extend_ink(pt, final=True)

    def finish_ink(self, point=None):
        line = self.drawing
        if line is None:
            return
        if point is not None:
            self.extend_ink(point, final=True)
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

    def event(self, event):
        if event.type() == QEvent.WindowDeactivate and self.drawing is not None:
            self.finish_ink()
        return super().event(event)

    def viewportEvent(self, event):
        kind = event.type()
        if kind in (QEvent.TabletPress, QEvent.TabletMove, QEvent.TabletRelease):
            point = self.viewportTransform().inverted()[0].map(event.posF())
            if kind == QEvent.TabletPress and self.mode in ("pen", "hl") and self.prefix and (
                self.paper.contains(point) and event.pointerType() == QTabletEvent.Pen
                and event.button() == Qt.LeftButton and self.drawing is None
            ):
                self.begin_ink(point, tablet=True)
            elif self.drawing is not None and self.drawing.tablet:
                if kind == QEvent.TabletRelease and event.button() == Qt.LeftButton:
                    self.finish_ink(point)
                elif kind == QEvent.TabletMove:
                    self.extend_ink(point)
            else:
                return super().viewportEvent(event)
            event.accept()
            return True
        return super().viewportEvent(event)

    def mousePressEvent(self, e):
        if self.drawing is not None:
            return
        pt = self.ink_position(e)
        if e.button() == Qt.LeftButton and self.paper.contains(pt):
            if self.mode == "text":
                self.add_text(pt)
                return
            if self.mode in ("pen", "hl"):
                self.begin_ink(pt)
                e.accept()
                return
        super().mousePressEvent(e)

    def mouseMoveEvent(self, e):
        if self.drawing is not None:
            if not self.drawing.tablet:
                self.extend_ink(self.ink_position(e))
            e.accept()
            return
        super().mouseMoveEvent(e)

    def mouseReleaseEvent(self, e):
        if self.drawing is not None:
            if not self.drawing.tablet and e.button() == Qt.LeftButton:
                self.finish_ink(self.ink_position(e))
            e.accept()
            return
        super().mouseReleaseEvent(e)

    def keyPressEvent(self, e):
        focus = self.scene().focusItem()
        if isinstance(focus, Box) and focus.textInteractionFlags() & Qt.TextEditable:
            super().keyPressEvent(e)
            return
        if e.key() == Qt.Key_Delete:
            self.invalidate_cache()
            for obj in self.scene().selectedItems():
                key = obj.data(0)
                if key:
                    self.changed_keys.discard(key)
                    del self.objs[key]
                    self.rendered.pop(key, None)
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
        if self.drawing is not None:
            e.accept()
            return
        if e.modifiers() & Qt.ControlModifier:
            if not e.angleDelta().y():
                e.ignore()
                return
            f = 1.12 if e.angleDelta().y() > 0 else 1 / 1.12
            if (f > 1 and self.transform().m11() * f < 10) or (f < 1 and self.transform().m11() * f > 0.12):
                if self.cache.tiles:
                    self.zoom_idle.start(140)
                self.scale(f, f)
            e.accept()
            return
        super().wheelEvent(e)
