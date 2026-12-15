"""Windows workspace layout. Storage, document edits and pairing stay in the window controller."""
from functools import lru_cache

from PyQt5.QtCore import Qt, QSize
from PyQt5.QtGui import QIcon, QPainter, QPixmap
from PyQt5.QtSvg import QSvgRenderer
from PyQt5.QtWidgets import (
    QButtonGroup, QHBoxLayout, QLabel, QLineEdit, QListWidget, QPlainTextEdit,
    QPushButton, QSizePolicy, QSpinBox, QSplitter, QStackedWidget, QTextBrowser,
    QTreeWidget, QVBoxLayout, QWidget,
)

from canvas import Sheet


STYLE = """
QWidget {color:#22373b; font-family:"Microsoft YaHei UI"; font-size:14px}
QMainWindow, QWidget#workspace, QDialog {background:#fff}
QWidget#library {background:#f4f8f7}
QLabel#name {font-size:21px; font-weight:600; color:#163f3e}
QLabel#heading {font-size:17px; font-weight:600}
QLabel#section, QLabel#muted {color:#617577; font-size:12px}
QLabel#section {font-weight:600; padding-left:5px}
QLabel#state {color:#267367; font-size:12px}
QLabel#empty {font-size:15px; color:#5c7273; background:#f4f7f7}
QFrame#rule, QWidget#rule, QSplitter::handle {background:#dfe8e6}
QLineEdit, QSpinBox {background:white; border:1px solid #dce5e3; border-radius:8px; padding:6px}
QLineEdit#search {padding:8px; border-radius:17px}
QLineEdit:focus, QSpinBox:focus {border-color:#58a29a}
QPushButton {background:transparent; border:0; border-radius:16px; padding:7px 10px; min-height:20px}
QPushButton:hover {background:#e7efed}
QPushButton:pressed {background:#d3e8e4}
QPushButton#primary {background:#106d66; color:white; font-weight:600}
QPushButton#primary:hover {background:#0a5752}
QPushButton#side {text-align:left; padding-left:9px; font-size:13px}
QPushButton#tool {padding:7px 9px; font-size:13px}
QPushButton:checked, QPushButton#tool:checked {background:#dff2ed; color:#09665e; font-weight:600}
QPushButton:disabled {color:#8b999b}
QPushButton#symbol {padding:7px; min-width:20px}
QDialog QPushButton {background:#edf5f3; padding:7px 14px}
QDialog QPushButton:default {background:#116c66; color:white}
QListWidget {background:transparent; border:0; outline:0}
QListWidget::item {padding:10px 7px; border-radius:9px; margin:1px 0}
QListWidget::item:selected {background:#dcefe9; color:#095951}
QListWidget::item:hover:!selected {background:#e8f0ed}
QTreeWidget, QPlainTextEdit, QTextBrowser {background:white; border:0; padding:18px; font-size:16px}
QGraphicsView {border:0}
QScrollBar:vertical {border:none; background:transparent; width:10px}
QScrollBar:horizontal {border:none; background:transparent; height:10px}
QScrollBar::handle {background:#c3d4d0; border-radius:4px; min-height:22px; min-width:22px}
QScrollBar::add-line, QScrollBar::sub-line {height:0; width:0}
QScrollBar::add-page, QScrollBar::sub-page {background:none}
QMenu {background:white; padding:6px; border:1px solid #dfe8e6}
QMenu::item {padding:8px 20px}
QMenu::item:selected {background:#e1f3ee; color:#106d66}
"""

PATHS = {
    "book": "M5 5Q5 3 7 3H19V21H7Q5 21 5 19ZM5 18Q5 16 7 16H19M9 7H15",
    "nib": "M4 20L7 8L17 4L20 7L16 17ZM4 20L11 13M7 8L16 17",
    "find": "M16 16L21 21M18 10.8A7.2 7.2 0 1 0 3.6 10.8A7.2 7.2 0 1 0 18 10.8",
    "add": "M12 5V19M5 12H19",
    "import": "M12 3V15M7 10L12 15L17 10M4 14V20H20V14",
    "history": "M3 4V9H8M3 9A9 9 0 1 1 4 16M12 7V12L15 14",
    "backup": "M3 4H21V9H3ZM5 9V20H19V9M10 13H14",
    "sync": "M4 10A8 8 0 0 1 18 6L21 9M21 4V9H16M20 14A8 8 0 0 1 6 18L3 15M3 20V15H8",
    "save": "M4 3H16L20 7V21H4ZM8 3V9H15V3M8 21V14H16V21",
    "pen": "M4 20L5 15L17 3L21 7L9 19ZM14 6L18 10",
    "hl": "M6 13L16 3L21 8L11 18ZM7 14L4 17L7 20L10 17M3 21H15",
    "text": "M4 8V5H20V8M12 5V20M8 20H16",
    "select": "M5 3L20 13L13 14L10 21Z",
    "pan": "M3 12H21M12 3V21M6 9L3 12L6 15M18 9L21 12L18 15M9 6L12 3L15 6M9 18L12 21L15 18",
    "image": "M3 4H21V20H3ZM3 17L9 11L14 16L17 13L21 17M15 8H16",
    "md": "M5 3H14L19 8V21H5ZM14 3V8H19M9 12H15M9 16H13",
    "pdf": "M5 3H14L19 8V21H5ZM14 3V8H19M8 17Q14 8 11 11Q10 15 16 16Q10 14 8 17",
    "map": "M3 9H10V15H3ZM15 4H21V9H15ZM15 15H21V20H15ZM10 12H12.5V6.5H15M12.5 12V17.5H15",
    "prev": "M14 6L8 12L14 18",
    "next": "M10 6L16 12L10 18",
    "dot": "M12 4A8 8 0 1 1 12 20A8 8 0 1 1 12 4",
}


@lru_cache(maxsize=100)
def icon(key, color="#405c60"):
    fill = color if key == "dot" else "none"
    svg = f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
    <path d="{PATHS[key]}" fill="{fill}" stroke="{color}" stroke-width="1.8"
          stroke-linecap="round" stroke-linejoin="round"/></svg>"""
    pix = QPixmap(64, 64)
    pix.fill(Qt.transparent)
    painter = QPainter(pix)
    QSvgRenderer(svg.encode()).render(painter)
    painter.end()
    return QIcon(pix)


def button(text, fn, glyph=None, role="", tip=None):
    b = QPushButton(text)
    b.setObjectName(role)
    if glyph:
        b.setIcon(icon(glyph, "#ffffff" if role == "primary" else "#365458"))
        b.setIconSize(QSize(18, 18))
    b.setToolTip(tip or text)
    b.setAccessibleName(text or tip or "")
    b.setCursor(Qt.PointingHandCursor)
    b.setFocusPolicy(Qt.NoFocus)
    b.clicked.connect(lambda _=False: fn())
    return b


def row(*widgets, margin=0, height=0, spacing=4):
    w = QWidget()
    layout = QHBoxLayout(w)
    layout.setContentsMargins(margin, 0, margin, 0)
    layout.setSpacing(spacing)
    if height:
        w.setFixedHeight(height)
    for part in widgets:
        if part is None:
            layout.addStretch()
        else:
            layout.addWidget(part)
    return w


def label(text, role):
    w = QLabel(text)
    w.setObjectName(role)
    return w


def rule(vertical=False):
    w = QWidget()
    w.setObjectName("rule")
    if vertical:
        w.setFixedSize(1, 20)
    else:
        w.setFixedHeight(1)
    return w


def library(win):
    side = QWidget()
    side.setObjectName("library")
    side.setMinimumWidth(222)
    side.setMaximumWidth(350)
    layout = QVBoxLayout(side)
    layout.setContentsMargins(16, 21, 16, 17)
    layout.setSpacing(9)
    badge = label("", "badge")
    badge.setPixmap(icon("nib", "#ffffff").pixmap(23, 23))
    badge.setAlignment(Qt.AlignCenter)
    badge.setStyleSheet("background:#106d66; border-radius:11px")
    badge.setFixedSize(36, 36)
    layout.addWidget(row(badge, label("墨记", "name"), label("InkNote", "muted"), None, spacing=9))
    layout.addSpacing(8)
    win.find = QLineEdit()
    win.find.setObjectName("search")
    win.find.setPlaceholderText("搜索书架和文字")
    win.find.addAction(icon("find", "#71898b"), QLineEdit.LeadingPosition)
    win.find.setClearButtonEnabled(True)
    win.find.textChanged.connect(win.refresh)
    layout.addWidget(win.find)
    layout.addWidget(row(button("新建", win.create, "add", "primary"), button("导入", win.import_file, "import")))
    layout.addSpacing(10)
    layout.addWidget(label("我的书架", "section"))
    win.shelf = QListWidget()
    win.shelf.setIconSize(QSize(19, 19))
    win.shelf.itemClicked.connect(lambda i: win.open(i.data(Qt.UserRole)))
    layout.addWidget(win.shelf, 1)
    layout.addWidget(rule())
    layout.addWidget(button("历史版本", win.history, "history", "side"))
    layout.addWidget(button("每日备份", win.daily, "backup", "side"))
    layout.addWidget(button("局域网同步", win.pair, "sync", "side"))
    win.info = label("本地保存 · 未连接", "muted")
    win.info.setWordWrap(True)
    win.info.setContentsMargins(10, 0, 0, 0)
    win.message.connect(win.synced)
    layout.addWidget(win.info)
    return side


def mount(win):
    win.setStyleSheet(STYLE)
    layout = QSplitter()
    layout.setHandleWidth(1)
    layout.setChildrenCollapsible(False)
    win.setCentralWidget(layout)
    layout.addWidget(library(win))
    main = QWidget()
    main.setObjectName("workspace")
    col = QVBoxLayout(main)
    col.setContentsMargins(0, 0, 0, 0)
    col.setSpacing(0)
    win.heading = label("我的书架", "heading")
    win.heading.setMinimumWidth(40)
    win.heading.setToolTip("当前文档")
    win.state = label("", "state")
    win.state.setMaximumWidth(210)
    rename = button("", win.rename, "pen", "symbol", "重命名")
    save = button("保存", win.save, "save", "tool", "保存  Ctrl+S")
    header = row(win.heading, rename, None, win.state, save, margin=20, height=59, spacing=10)
    win.heading.setSizePolicy(QSizePolicy.Preferred, QSizePolicy.Preferred)
    col.addWidget(header)
    col.addWidget(rule())
    win.stack = QStackedWidget()
    win.blank = label("从左侧书架打开笔记，或新建一份笔记", "empty")
    win.blank.setAlignment(Qt.AlignCenter)
    win.stack.addWidget(win.blank)
    win.sheet = Sheet(win)
    win.stack.addWidget(win.sheet)
    win.sheet.setContextMenuPolicy(Qt.CustomContextMenu)
    win.sheet.customContextMenuRequested.connect(win.context)
    win.md = QPlainTextEdit()
    win.md.setTabStopDistance(32)
    win.preview = QTextBrowser()
    win.preview.setOpenLinks(False)
    win.md.textChanged.connect(win.dirty)
    split = QSplitter()
    split.setHandleWidth(1)
    split.addWidget(win.md)
    split.addWidget(win.preview)
    win.stack.addWidget(split)
    win.tree = QTreeWidget()
    win.tree.setHeaderLabel("思维导图大纲    双击编辑标题")
    win.tree.itemChanged.connect(win.dirty)
    win.tree.setContextMenuPolicy(Qt.CustomContextMenu)
    win.tree.customContextMenuRequested.connect(win.mapcontext)
    win.stack.addWidget(win.tree)

    win.fs = QSpinBox()
    win.fs.setRange(6, 120)
    win.fs.setValue(17)
    win.fs.setToolTip("文字大小")
    win.fs.setFixedWidth(68)
    win.fs.valueChanged.connect(win.style_text)
    win.ink_button = button("颜色", win.pick, "dot", "tool")
    win.ink_button.setIcon(icon("dot", win.sheet.ink.name()))
    win.mode_buttons = {}
    win.mode_group = QButtonGroup(win)
    for key, text in [("select", "选择"), ("text", "文字"), ("pen", "书写"), ("hl", "荧光"), ("pan", "平移")]:
        b = button(text, lambda k=key: win.sheet.change(k), key, "tool")
        b.setCheckable(True)
        win.mode_group.addButton(b)
        win.mode_buttons[key] = b

    def update_tools(*_):
        mode = win.sheet.mode
        win.mode_buttons[mode].setChecked(True)
        selection = [o for o in win.sheet.scene().selectedItems() if hasattr(o, "setFont")]
        if selection:
            size = selection[0].font().pixelSize()
            if size > 0:
                win.fs.blockSignals(True)
                win.fs.setValue(size)
                win.fs.blockSignals(False)
        elif win.fs.value() != win.sheet.fontsize:
            win.fs.blockSignals(True)
            win.fs.setValue(win.sheet.fontsize)
            win.fs.blockSignals(False)
        win.fs.setVisible(mode == "text" or bool(selection))
        win.ink_button.setVisible(mode in ("text", "pen", "hl") or bool(selection))

    win.sheet.mode_changed.connect(update_tools)
    win.sheet.scene().selectionChanged.connect(update_tools)
    win.nav = row(*win.mode_buttons.values(), rule(True), button("图片", win.image, "image", "tool"),
                  None, win.fs, win.ink_button, margin=12, height=50, spacing=3)
    update_tools()
    win.mapbar = row(button("添加子节点", win.addnode, "add"), button("展开全部", win.tree.expandAll),
                     button("折叠全部", win.tree.collapseAll), None, margin=12, height=50)
    col.addWidget(win.nav)
    col.addWidget(win.mapbar)
    col.addWidget(win.stack, 1)
    win.n = label("1 / 1", "muted")
    win.n.setAlignment(Qt.AlignCenter)
    win.n.setMinimumWidth(54)
    pager = row(None, button("", lambda: win.turn(-1), "prev", "symbol", "上一页"), win.n,
                button("", lambda: win.turn(1), "next", "symbol", "下一页"), rule(True),
                button("添加页", win.addpage, "add", "tool"), None, height=44)
    col.addWidget(pager)

    def document_changed(at):
        for w in (save, rename):
            w.setVisible(at != 0)
        win.nav.setVisible(at == 1)
        win.mapbar.setVisible(at == 3)
        pager.setVisible(at == 1)
        if at == 0:
            win.heading.setText("我的书架")
            win.state.clear()

    win.stack.currentChanged.connect(document_changed)
    document_changed(0)
    layout.addWidget(main)
    layout.setSizes([256, 1004])
    layout.setStretchFactor(1, 1)
