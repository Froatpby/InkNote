import base64
import statistics
import struct
import tempfile
import time

from PyQt5.QtCore import QPointF, Qt
from PyQt5.QtWidgets import QApplication
from canvas import Sheet
from main import Window, page
from store import Store


def measure(label, operation):
    times = []
    for i in range(9):
        start = time.perf_counter_ns()
        operation(i)
        times.append(time.perf_counter_ns() - start)
    print(label, statistics.median(times[2:]), "ns/op")


def dense_canvas(app):
    class Owner:
        palette_name = "墨青"
        data = {}

        def dirty(self):
            pass

    owner = Owner()
    for i in range(10000):
        x, y = i % 100 * 10, i // 100 * 8
        raw = b"".join(struct.pack(">fff", x + j, y + (j * 3) % 7, 0.6) for j in range(16))
        owner.data[f"d/i/p/{i}"] = dict(order=i, t="ink", pts=base64.b64encode(raw).decode(),
                                          kind=3, width=1.5, color=-13940091)
    sheet = Sheet(owner)
    sheet.setAttribute(Qt.WA_DontShowOnScreen)
    sheet.resize(900, 700)
    sheet.show()
    sheet.open("d", "p", dict(page(0), infinite=True), owner.data)
    sheet.change("pan")
    app.processEvents()

    def pan(i):
        step = 12 if i % 2 else -12
        start = sheet.viewportTransform()
        for _ in range(12):
            sheet.horizontalScrollBar().setValue(sheet.horizontalScrollBar().value() + step)
            sheet.verticalScrollBar().setValue(sheet.verticalScrollBar().value() + step)
            app.processEvents()
        end = sheet.viewportTransform()
        assert end.dx() == start.dx() - 12 * step and end.dy() == start.dy() - 12 * step

    def write(i):
        y = 200 + i * 13
        sheet.begin_ink(QPointF(160, y))
        for j in range(128):
            sheet.extend_ink(QPointF(161 + j, y + j % 9))
            if j % 4 == 3:
                app.processEvents()
        sheet.finish_ink()
        app.processEvents()

    measure("pan-12-frames-dense-10k", pan)
    sheet.change("pen")
    app.processEvents()
    measure("write-128-samples-dense-10k", write)
    assert len(sheet.objs) == 10009
    assert len(base64.b64decode(owner.data[next(reversed(sheet.objs))]["pts"])) == 129 * 12
    sheet.close()


def main():
    app = QApplication([])
    dense_canvas(app)
    with tempfile.TemporaryDirectory() as directory:
        store = Store(directory)
        data = {"d/e": dict(id="d", name="Bench", type="NOTEBOOK", modified=1),
                "d/p/p": dict(page(0), infinite=True)}
        for i in range(10000):
            x, y = i % 100 * 80, i // 100 * 80
            pts = base64.b64encode(struct.pack(">6f", x, y, 1, x+10, y+10, 1)).decode()
            data[f"d/i/p/{i}"] = dict(order=i, t="ink", pts=pts, kind=3, width=2, color=-1)
        store.commit(data, 0)
        w = Window(store)
        app.processEvents()
        assert len(w.sheet.objs) == 10000
        obj = w.sheet.objs["d/i/p/0"][0]

        def move(i):
            obj.setPos(i+1, 1)
            w.sheet.flush()

        def save(i):
            obj.setPos(i+11, 2)
            w.dirty()
            assert w.save()

        measure("flush-1-of-10k", move)
        measure("save-1-of-10k", save)
        assert struct.unpack(">6f", base64.b64decode(store.data["d/i/p/0"]["pts"]))[0] == 19
        w.close()
        store.db.close()


if __name__ == "__main__":
    main()
