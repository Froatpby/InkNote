"""One local store. Keys are scoped to a document, page and stable element."""

import copy, shutil, hashlib, json, re, secrets, sqlite3, threading, time, zlib
from pathlib import Path


def uid():
    return secrets.token_hex(8)


def packed(v):
    return json.dumps(v, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode()


def stamp():
    return int(time.time() * 1000)


def digest(b):
    return hashlib.sha256(b).hexdigest()


def subset(r, doc):
    return {k: v for k, v in r.items() if k.startswith(doc + "/")}


def files(r):
    return {v["hash"] for k, v in r.items() if "/b/" in k}


def fork(r, dest, label):
    root = next(v for k, v in r.items() if k.endswith("/e"))
    clone = {dest + k[k.index("/") :]: copy.deepcopy(v) for k, v in r.items()}
    clone[dest + "/e"].update(
        id=dest, name=root["name"] + label, modified=stamp(), deletedAt=0, parent=None
    )
    return clone


def merge_doc(base, pc, tablet):
    if pc == tablet or pc == base:
        return copy.deepcopy(tablet), False
    if tablet == base:
        return copy.deepcopy(pc), False
    if not pc or not tablet:
        return copy.deepcopy(pc or tablet), True
    out = {}
    for key in base.keys() | pc.keys() | tablet.keys():
        a, b, c = base.get(key), pc.get(key), tablet.get(key)
        if b == c or c == a:
            v = b
        elif b == a:
            v = c
        elif b is None or c is None:
            return pc, True
        else:
            v = {}
            for field in (a or {}).keys() | b.keys() | c.keys():
                prev, left, right = (a or {}).get(field), b.get(field), c.get(field)
                if left == right or right == prev:
                    v[field] = left
                elif left == prev:
                    v[field] = right
                elif field == "modified":
                    v[field] = max(left, right)
                else:
                    return pc, True
        if v is not None:
            out[key] = v
    # A concurrent edit to a child of a removed page must not be orphaned.
    if any("/i/" in k and "/".join([k.split("/")[0], "p", k.split("/")[2]]) not in out for k in out):
        return pc, True
    return out, False


def merge(base, pc, tab):
    out = {}
    count = 0

    def group(data):
        groups = {}
        for k, v in data.items():
            groups.setdefault(k.split("/")[0], {})[k] = v
        return groups

    first, second, third = map(group, (base, pc, tab))
    for doc in first.keys() | second.keys() | third.keys():
        a, b, c = [x.get(doc, {}) for x in (first, second, third)]
        result, conflict = merge_doc(a, b, c)
        out.update(result)
        if conflict:
            count += 1
            if c and b:
                dest = hashlib.sha256(packed([doc, sorted(c.items())])).hexdigest()[:16]
                out.update(fork(c, dest, "（平板冲突副本）"))
            else:
                out[doc + "/e"].update(
                    deletedAt=0, parent=None, name=result[doc + "/e"]["name"] + "（删除冲突）"
                )
    for k, v in out.items():
        if k.endswith("/e") and v.get("parent") and v["parent"] + "/e" not in out:
            v["parent"] = None
    return out, count


class Store:
    def __init__(self, path):
        self.path = Path(path)
        self.blobs = self.path / "media"
        self.blobs.mkdir(parents=True, exist_ok=True)
        self.lock = threading.RLock()
        self.db = sqlite3.connect(self.path / "library.db", check_same_thread=False)
        self.db.executescript("""
        PRAGMA journal_mode=WAL;
        CREATE TABLE IF NOT EXISTS records(k TEXT PRIMARY KEY,v BLOB);
        CREATE TABLE IF NOT EXISTS sync(k TEXT PRIMARY KEY,v BLOB);
        CREATE TABLE IF NOT EXISTS versions(seq INTEGER PRIMARY KEY,at INTEGER,name TEXT,data BLOB);
        """)
        self.data = {k: json.loads(v) for k, v in self.db.execute("select k,v from records")}
        self.version = 0
        self.archive = self.path / "Snapshots"
        self.archive_lock = threading.Lock()
        self.saved_day = ""

    def media(self, h):
        if not re.fullmatch("[a-f0-9]{64}", h):
            raise ValueError("文件校验码错误")
        return self.blobs / h

    def add_blob(self, b):
        h = digest(b)
        p = self.media(h)
        if not p.exists():
            t = p.with_suffix("." + uid())
            t.write_bytes(b)
            t.replace(p)
        return dict(hash=h)

    def snapshot(self):
        with self.lock:
            return copy.deepcopy(self.data), self.version

    def info(self, key):
        with self.lock:
            row = self.db.execute("select v from sync where k=?", (key,)).fetchone()
            return json.loads(zlib.decompress(row[0])) if row else {}

    def history(self):
        with self.lock:
            return list(self.db.execute("select seq,at,name from versions order by seq desc limit 200"))

    def backup(self):
        """Keep seven independent daily manifests plus content-addressed attachments."""
        day = time.strftime("%Y-%m-%d")
        with self.archive_lock:
            if self.saved_day == day:
                return
            data, _ = self.snapshot()
            if not data:
                return
            media = self.archive / "media"
            media.mkdir(parents=True, exist_ok=True)

            def safe_copy(src, dest):
                tmp = dest.with_suffix(".tmp")
                shutil.copyfile(src, tmp)
                tmp.replace(dest)

            for h in files(data):
                if not (media / h).exists():
                    safe_copy(self.media(h), media / h)
            target = self.archive / (day + ".ink")
            tmp = target.with_suffix(".tmp")
            tmp.write_bytes(zlib.compress(packed(data), 2))
            tmp.replace(target)
            for expired in sorted(self.archive.glob("*.ink"), reverse=True)[7:]:
                expired.unlink()
            self.saved_day = day

    def daily_data(self, path):
        return json.loads(zlib.decompress(path.read_bytes()))

    def restore_day(self, path, doc):
        with self.lock:
            old = subset(self.daily_data(path), doc)
            for h in files(old):
                if not self.media(h).exists():
                    data = (self.archive / "media" / h).read_bytes()
                    if digest(data) != h:
                        raise ValueError("附件校验未通过")
                    self.add_blob(data)
            cur = self.data.copy()
            new = uid()
            cur.update(fork(old, new, "（备份恢复）"))
            self.commit(cur, self.version)
            return new

    def restore(self, seq):
        with self.lock:
            old = json.loads(
                zlib.decompress(
                    self.db.execute("select data from versions where seq=?", (seq,)).fetchone()[0]
                )
            )
            cur = self.data.copy()
            new = uid()
            cur.update(fork(old, new, "（恢复）"))
            self.commit(cur, self.version)
            return new

    def commit(self, updated, expected, extra=None):
        with self.lock, self.db:
            if expected != self.version:
                raise RuntimeError("内容已变化，请重新同步")
            changed = {k for k, v in updated.items() if self.data.get(k) != v}
            changed.update(self.data.keys() - updated.keys())
            if changed:
                # Publish only after SQLite commits. Unmodified records are
                # already isolated from caller-owned mutable dictionaries.
                next_data = self.data.copy()
                for key in changed:
                    if key in updated:
                        next_data[key] = copy.deepcopy(updated[key])
                    else:
                        next_data.pop(key)
                # During sync many documents can change together. Collect
                # previous revisions in one pass over the library.
                documents = {k.partition("/")[0] for k in changed}
                versions = {d: {} for d in documents if d + "/e" in self.data}
                if versions:
                    for key, value in self.data.items():
                        version = versions.get(key.partition("/")[0])
                        if version is not None:
                            version[key] = value
                    self.db.executemany(
                        "insert into versions(at,name,data) values(?,?,?)",
                        ((stamp(), old[d + "/e"]["name"], zlib.compress(packed(old), 1))
                         for d, old in versions.items()),
                    )
                self.db.execute("delete from versions where seq <= (select max(seq)-300 from versions)")
                self.db.executemany(
                    "delete from records where k=?", [(k,) for k in changed if k not in updated]
                )
                self.db.executemany(
                    "insert or replace into records values(?,?)",
                    [(k, packed(updated[k])) for k in changed if k in updated],
                )
            for k, v in (extra or {}).items():
                self.db.execute(
                    "insert or replace into sync values(?,?)", (k, zlib.compress(packed(v), 1))
                )
            self.db.commit()
            if changed:
                self.data = next_data
                self.version += 1
            return changed
