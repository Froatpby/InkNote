# CasualNotes 1.9.30 · 草稿纸与函数输入

[下载 Android 安装包](CasualNotes-1.9.30-A09-input.apk)

## 草稿纸

圈选后点击「移至正文」或「移至对屏」可移动原稿。想保留原稿时，按住选区直接拖出即可复制。两个移动按钮会根据可用宽度调整字号，窄窗口下会一起换行。

[分屏效果](preview/CasualNotes-1.9.30/scratch.png) · [常规工具栏](preview/CasualNotes-1.9.30/toolbar.png) · [最窄工具栏](preview/CasualNotes-1.9.30/compact-toolbar.png)

## 函数绘图

快捷键分为两行。点 `sin()` 会自动配对括号，并将光标放在中间。接着依次点 `x`、`)`、`^2`，即可得到 `sin(x)^2`。光标右侧已有右括号时，点 `)` 会直接跳过它。

选中 `x+1` 后点 `cos()`，可得到 `cos(x+1)`。选中多行时，程序会逐行套用函数。

[快捷键布局](preview/CasualNotes-1.9.30/keys.png) · [插入括号](preview/CasualNotes-1.9.30/pair.png) · [绘图效果](preview/CasualNotes-1.9.30/plot.png)

## 验证

331 个单元测试和 5 个 Android 设备测试通过。Lint 检查有 0 个错误、124 个警告。截图及设备测试来自 Android 15 平板模拟器，尚未在实体平板上验证。

安装包与 1.9.29 的包名和签名一致。APK SHA-256 为 `93EA259C56DA5B0EF71BF96ABCFEB8DC0B57B05F2429DAA1BEB8807487C3A42C`。
