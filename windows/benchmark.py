"""Run with QT_QPA_PLATFORM=offscreen. All events use a disposable library."""
import base64
import statistics
import struct
import tempfile
import time

from PyQt5.QtWidgets import QApplication
from main import Window, page
from store import Store


def measure(label, operation):
    times = []
    for i in range(9):
        start = time.perf_counter_ns()
        operation(i)
        times.append(time.perf_counter_ns() - start)
    print(label, statistics.median(times[2:]), "ns/op")


def main():
    app = QApplication([])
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
