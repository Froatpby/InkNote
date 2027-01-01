# CasualNotes 1.9.18 · 旧版 Word 导入与单屏草稿纸

[下载安卓安装包](CasualNotes-1.9.18-A09-word.apk) · 可覆盖安装 1.9.17

## 导入 .doc 试卷

在目标文件夹点「导入 → Word」，直接选择 .doc 或 .docx。多份文件可用「批量导入」，也可以在文件管理器中选择用 CasualNotes 打开 Word 文档。

旧版 Word 文件由 [Apache POI HWPF](https://poi.apache.org/components/document/index.html) 在本机读取。导入会生成可书写、摘录和加入错题本的批注页面，原始文件保持不变。书架上的 DOC 和 DOCX 标记分别对应旧版和新版格式。

[查看中文试卷、表格和插图的导入效果](preview/CasualNotes-1.9.18/doc-portrait.png)

文档会重新排版，页数、复杂表格、公式对象和浮动图形可能与 Word 中的显示有差异。带打开密码的文档需要先在 Word 中移除密码。只改文件扩展名不会改变文档格式。

## 单屏使用草稿纸

- 在手写笔记、PDF 或 Word 批注中点「学习 → 草稿纸」。拖动标题可以移动，拖动左上角或右下角可以调整大小。
- 点窗口右上角的关闭按钮，或点「学习 → 收起草稿纸」。再次打开时保留已写的内容。
- 草稿按文档单独保存在本机。切到分屏后，点原来的草稿纸图标即可继续书写。单屏无限画布的入口在「插入 → 草稿纸」。

[查看菜单入口](preview/CasualNotes-1.9.18/study-scratch.png) · [查看单屏草稿纸](preview/CasualNotes-1.9.18/scratch-doc.png)
