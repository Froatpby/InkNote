from functools import lru_cache

from PyQt5.QtCore import Qt, QSize, QSettings
from PyQt5.QtGui import QColor, QIcon, QPainter, QPixmap
from PyQt5.QtSvg import QSvgRenderer
from PyQt5.QtWidgets import (
    QButtonGroup, QCheckBox, QDialog, QGridLayout, QHBoxLayout, QToolButton, QLabel, QLineEdit, QListWidget, QPlainTextEdit,
    QPushButton, QSizePolicy, QSpinBox, QSplitter, QStackedWidget, QTextBrowser, QMenu, QShortcut,
    QTreeWidget, QVBoxLayout, QWidget,
)

from canvas import Sheet


PALETTES = {
    "墨青": "106D66 085751 F4F7F7 F8FAFA FFFFFF E2E9E9 21363A 5E7376 E0F2EE",
    "雾蓝": "265EB0 1E4689 E4ECF7 EFF5FD F6F9FF D4DFEF 1F354F 506584 D7E7FF",
    "石墨灰": "37404C 212833 E8E9EB F3F4F5 FBFBFC D8DBDF 25282D 60666D E0E3E7",
    "米白": "785E3F 5D452C EFE9DC F7F2E8 FAF7EF E1DACC 40382D 746753 EAE0CC",
    "松叶绿": "416841 28482D E5ECDF EFF4EB F6F9F2 D3E1CC 24372A 566B55 D9EBD3",
    "藤紫": "674AB0 4C318C ECE8F7 F3F0FC FAF8FF DDD7EE 342B4B 695D83 E6DEFC",
}


def colors(name):
    keys = "brand deep desk sidebar bar line ink muted selected".split()
    return dict(zip(keys, ["#"+v for v in PALETTES[name].split()]))


STYLE = """
QWidget {color:@ink; font-family:"Microsoft YaHei UI"; font-size:14px}
QMainWindow, QWidget#workspace, QDialog {background:@bar}
QDialog QToolButton {background:@bar; border:1px solid @line; border-radius:13px; padding:6px; min-width:152px; min-height:112px}
QDialog QToolButton:hover {background:@sidebar}
QDialog QToolButton:checked {border:2px solid @brand; color:@brand; font-weight:600; padding:5px}
QDialog QToolButton:focus {background:@selected}
QDialog QCheckBox {padding:12px 0; spacing:9px}
QWidget#library {background:@sidebar}
QLabel#name {font-size:21px; font-weight:600; color:@deep}
QLabel#heading {font-size:17px; font-weight:600}
QLabel#section, QLabel#muted {color:@muted; font-size:12px}
QLabel#section {font-weight:600; padding-left:5px}
QLabel#state {color:@brand; font-size:12px}
QLabel#empty {font-size:15px; color:@muted; background:@desk}
QFrame#rule, QWidget#rule, QSplitter::handle {background:@line}
QLineEdit, QSpinBox {background:@bar; border:1px solid @line; border-radius:8px; padding:6px}
QLineEdit#search {padding:8px; border-radius:17px}
QLineEdit:focus, QSpinBox:focus {border-color:@brand}
QPushButton {background:transparent; border:0; border-radius:16px; padding:7px 10px; min-height:20px}
QPushButton:hover {background:@sidebar}
QPushButton:pressed {background:@selected}
QPushButton#primary {background:@brand; color:white; font-weight:600}
QPushButton#primary:hover {background:@deep}
QPushButton#side {text-align:left; padding-left:9px; font-size:13px}
QPushButton#tool {padding:6px 9px; font-size:13px; border:1px solid transparent; border-radius:10px}
QPushButton#tool:checked {border:1px solid @brand}
QPushButton#tool:hover:!checked {background:@selected}
QPushButton#tool:pressed {background:@line}
QPushButton:checked, QPushButton#tool:checked {background:@selected; color:@deep; font-weight:600}
QPushButton:disabled {color:#8b999b}
QPushButton#symbol {padding:7px; min-width:20px}
QPushButton#zoom {background:@sidebar; color:@deep; font-size:12px; padding:6px 15px 6px 5px; border-radius:9px}
QPushButton#zoom:hover, QPushButton#zoom:pressed {background:@selected}
QDialog QPushButton {background:@sidebar; padding:7px 14px}
QDialog QPushButton:default {background:@brand; color:white}
QListWidget {background:transparent; border:0; outline:0}
QListWidget::item {padding:10px 7px; border-radius:9px; margin:1px 0}
QListWidget::item:selected {background:@selected; color:@deep}
QListWidget::item:hover:!selected {background:@sidebar}
QTreeWidget, QPlainTextEdit, QTextBrowser {background:@bar; border:0; padding:18px; font-size:16px}
QGraphicsView {border:0}
QScrollBar:vertical {border:none; background:transparent; width:10px}
QScrollBar:horizontal {border:none; background:transparent; height:10px}
QScrollBar::handle {background:@line; border-radius:4px; min-height:22px; min-width:22px}
QScrollBar::add-line, QScrollBar::sub-line {height:0; width:0}
QScrollBar::add-page, QScrollBar::sub-page {background:none}
QMenu {background:@bar; padding:6px; border:1px solid @line}
QMenu::item {padding:8px 20px}
QMenu::item:selected {background:@selected; color:@brand}
"""

PATHS = {
    "settings": "M3 6H8M14 6H21M3 12H13M19 12H21M3 18H6M12 18H21M13 6a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0M18 12a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0M11 18a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0",
    "rack": "M5 5H19Q22 5 22 8V16Q22 19 19 19H5Q2 19 2 16V8Q2 5 5 5M7 9V15M12 9V15M17 9V15",
    "palette": "M12 3a9 9 0 1 0 0 18c2 0 2-2 1-3s-1-3 2-3h2a4 4 0 0 0 4-4c0-4-4-8-9-8ZM7 12h.6M10 8h.6M15 8h.6",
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
        b.setProperty("glyph", glyph)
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
    win.badge = badge
    badge.setFixedSize(36, 36)
    layout.addWidget(row(badge, label("墨记", "name"), label("InkNote", "muted"), None, spacing=9))
    layout.addSpacing(8)
    win.find = QLineEdit()
    win.find.setObjectName("search")
    win.find.setPlaceholderText("搜索书架和文字")
    win.find_icon = win.find.addAction(icon("find"), QLineEdit.LeadingPosition)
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
    win.palette_button = button("设置", lambda: preferences(win), "settings", "side")
    layout.addWidget(win.palette_button)
    layout.addWidget(button("局域网同步", win.pair, "sync", "side"))
    win.info = label("本地保存 · 未连接", "muted")
    win.info.setWordWrap(True)
    win.info.setContentsMargins(10, 0, 0, 0)
    win.message.connect(win.synced)
    layout.addWidget(win.info)
    return side


def apply_palette(win, name, persist=True):
    if name not in PALETTES:
        name = "墨青"
    c = colors(name)
    style = STYLE
    for key, value in c.items():
        style = style.replace("@"+key, value)
    win.setStyleSheet(style)
    win.sheet.setBackgroundBrush(QColor(c["desk"]))
    win.badge.setStyleSheet("background:"+c["brand"]+"; border-radius:11px")
    win.find_icon.setIcon(icon("find", c["muted"]))
    for b in win.findChildren(QPushButton):
        glyph = b.property("glyph")
        if glyph and glyph != "dot":
            b.setIcon(icon(glyph, "#ffffff" if b.objectName()=="primary" else c["ink"]))
    win.palette_name = name
    win.sheet.update_paper_color()
    win.palette_button.setToolTip("设置 · " + name)
    if persist:
        win.appearance.setValue("palette", name)
        win.appearance.sync()


@lru_cache(maxsize=6)
def landscape(name):
    p = colors(name)
    svg = f"""<svg xmlns="http://www.w3.org/2000/svg" width="152" height="82" viewBox="0 0 152 82">
        <rect width="152" height="82" fill="{p['desk']}"/>
        <circle cx="111" cy="29" r="56" fill="{p['selected']}"/>
        <circle cx="111" cy="29" r="13" fill="{p['brand']}"/>
        <path d="M0 53Q39 25 73 32T152 26V82H0Z" fill="{p['brand']}" opacity=".22"/>
        <path d="M0 55Q28 27 73 54T152 49V82H0Z" fill="{p['brand']}" opacity=".39"/>
        <path d="M0 58Q36 75 90 65T152 40V82H0Z" fill="{p['deep']}" opacity=".85"/>
        <path d="M0 68Q65 94 152 49" stroke="white" stroke-width="1.6" fill="none"/></svg>"""
    pix = QPixmap(304, 164)
    pix.fill(Qt.transparent)
    painter = QPainter(pix)
    QSvgRenderer(svg.encode()).render(painter)
    painter.end()
    return QIcon(pix)


def show_rack(win, visible):
    win.appearance.setValue("show_rack", visible)
    win.appearance.sync()
    win.rack.setChecked(visible)
    win.rack.setToolTip("收起笔栏" if visible else "展开笔栏")
    win.nav.setVisible(visible and win.stack.currentIndex() == 1)


def preferences(win):
    dlg = QDialog(win)
    dlg.setWindowTitle("设置")
    box = QVBoxLayout(dlg)
    box.setContentsMargins(24, 22, 24, 20)
    box.setSpacing(14)
    box.addWidget(label("界面配色", "heading"))
    grid = QGridLayout()
    grid.setSpacing(12)
    group = QButtonGroup(dlg)
    for i, name in enumerate(PALETTES):
        preview = QToolButton()
        preview.setToolButtonStyle(Qt.ToolButtonTextUnderIcon)
        preview.setIcon(landscape(name))
        preview.setIconSize(QSize(152, 82))
        preview.setText(name)
        preview.setCheckable(True)
        preview.setCursor(Qt.PointingHandCursor)
        group.addButton(preview)
        preview.setChecked(win.palette_name == name)
        grid.addWidget(preview, i//3, i%3)
    group.buttonClicked.connect(lambda b: apply_palette(win, b.text()))
    box.addLayout(grid)
    box.addWidget(label("米白会将普通白纸显示为暖白，原稿和导出颜色保持不变。", "muted"))
    box.addWidget(rule())
    rack = QCheckBox("显示笔栏")
    rack.setChecked(win.rack.isChecked())
    rack.toggled.connect(lambda on: show_rack(win, on))
    done = button("完成", dlg.accept, role="primary")
    done.setDefault(True)
    box.addWidget(row(rack, None, done))
    dlg.exec_()
    dlg.deleteLater()


def mount(win):
    win.appearance = QSettings(str(win.db.path / "appearance.ini"), QSettings.IniFormat)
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
    win.rack = button("笔栏", lambda: show_rack(win, win.rack.isChecked()), "rack", "tool")
    win.rack.setCheckable(True)
    win.rack.setChecked(win.appearance.value("show_rack", True, type=bool))
    win.rack.setToolTip("收起笔栏" if win.rack.isChecked() else "展开笔栏")
    header = row(win.heading, rename, None, win.state, save, win.rack, margin=16, height=54, spacing=8)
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
    win.zoom = QPushButton("100%")
    win.zoom.setObjectName("zoom")
    win.zoom.setFixedWidth(80)
    win.zoom.setCursor(Qt.PointingHandCursor)
    win.zoom.setToolTip("缩放 · Ctrl + 滚轮调整，Ctrl + 0 恢复 100%")
    menu = QMenu(win.zoom)
    menu.addAction("适合窗口", lambda: win.sheet.set_zoom("fit"))
    menu.addSeparator()
    for percent in (50, 75, 100, 125, 150, 200, 300):
        menu.addAction(f"{percent}%", lambda checked=False, p=percent: win.sheet.set_zoom(p / 100))
    win.zoom.setMenu(menu)
    win.sheet.zoom_changed.connect(lambda p: win.zoom.setText(f"{p:.0f}%" if p >= 1 else f"{p:.1f}%"))
    QShortcut("Ctrl+0", win.sheet, activated=lambda: win.sheet.set_zoom(1))
    win.nav = row(*win.mode_buttons.values(), rule(True), button("图片", win.image, "image", "tool"),
                  None, win.fs, win.ink_button, win.zoom, margin=12, height=50, spacing=3)
    update_tools()
    win.mapbar = row(button("添加子节点", win.addnode, "add"), button("展开全部", win.tree.expandAll),
                     button("折叠全部", win.tree.collapseAll), None, margin=12, height=50)
    col.addWidget(win.nav)
    col.addWidget(win.mapbar)
    col.addWidget(win.stack, 1)
    win.n = label("1 / 1", "muted")
    win.n.setAlignment(Qt.AlignCenter)
    win.n.setMinimumWidth(54)
    win.prev_page = button("", lambda: win.turn(-1), "prev", "symbol", "上一页")
    win.next_page = button("", lambda: win.turn(1), "next", "symbol", "下一页")
    win.pager = row(None, win.prev_page, win.n, win.next_page, rule(True),
                    button("添加页", win.addpage, "add", "tool"), None, height=44)
    col.addWidget(win.pager)

    def document_changed(at):
        for w in (save, rename):
            w.setVisible(at != 0)
        win.rack.setVisible(at == 1)
        win.nav.setVisible(at == 1 and win.rack.isChecked())
        win.mapbar.setVisible(at == 3)
        win.pager.setVisible(at == 1)
        if at == 0:
            win.heading.setText("我的书架")
            win.state.clear()

    win.stack.currentChanged.connect(document_changed)
    document_changed(0)
    layout.addWidget(main)
    layout.setSizes([256, 1004])
    layout.setStretchFactor(1, 1)
    apply_palette(win, win.appearance.value("palette", "墨青"), persist=False)
