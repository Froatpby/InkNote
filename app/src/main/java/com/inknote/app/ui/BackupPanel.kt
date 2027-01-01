package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.widget.*
import com.inknote.app.R
import com.inknote.app.data.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class BackupPanel(private val a: Activity, private val pick: () -> Unit, private val refresh: () -> Unit) {
    private val prefs get() = Backups.prefs
    private val location get() = Backups.location
    private val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.CHINA)
    private fun label(value: String) = TextView(a).apply {
        text = value
        textSize = 14f
        setTextColor(UiKit.color(a,R.color.icon_dim))
        val pad = UiKit.dp(a,8f)
        setPadding(pad,pad,pad,pad)
    }

    fun selectTree(uri: Uri?) {
        if (uri == null) return show()
        try {
            a.contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            destination(uri.toString())
        } catch (_: Exception) {
            a.notice("无法保留该目录的读写权限，请重新选择")
        }
        show()
    }

    private fun destination(address: String, user: String = "", secret: String = "") {
        prefs.edit().putString("location",address).putString("user",user).putString("secret",secret)
            .remove("result").putBoolean("enabled",false).apply()
        Backups.schedule()
    }

    private fun webDav() {
        val box = a.column()
        fun field(title: String, value: String = "") = EditText(a).apply {
            hint = title
            setSingleLine()
            isSaveEnabled = false
            setText(value)
            box.addView(this)
        }
        box.addView(label("填写已建好的专用目录。请勿和其他设备同时写入同一目录。"))
        val url = field("https://…/CasualNotes/",location.takeIf { it.startsWith("https://") }.orEmpty())
        val user = field("账号",prefs.getString("user","").orEmpty())
        val password = field("应用密码").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val dialog = AlertDialog.Builder(a).setTitle("HTTPS WebDAV").setView(a.scrolling(box))
            .setNegativeButton("取消",null).setPositiveButton("保存",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address = url.text.toString().trim()
            val account = user.text.toString().trim()
            val pass = password.text.toString()
            if (!address.startsWith("https://") || runCatching { DavStorage(address,account,pass) }.isFailure) {
                url.error = "请填写 HTTPS 目录地址，账号和密码分开输入"
                return@setOnClickListener
            }
            a.prepare("正在检查备份目录…",{
                BackupShelf(DavStorage(address,account,pass)).list()
                BackupPassword.protect(pass)
            }) { secret ->
                destination(address,account,secret)
                dialog.dismiss()
                show()
            }
        }
    }

    fun show() {
        val box = a.column()
        val path = when {
            location.isEmpty() -> "应用内目录 · 卸载应用会丢失"
            location.startsWith("content://") -> "系统目录 · " + Uri.parse(location).lastPathSegment
            else -> location
        }
        box.addView(label(path))
        lateinit var dialog: AlertDialog
        fun action(title: String, click: () -> Unit) {
            box.addView(a.pill(title) {
                dialog.dismiss()
                click()
            }.apply {
                setTextColor(UiKit.color(a,R.color.brand))
                background = UiKit.rippleRound(a,UiKit.color(a,R.color.tool_sel),12f)
                textSize = 14f
            },LinearLayout.LayoutParams(-1,-2).apply {
                topMargin = UiKit.dp(a,4f)
                bottomMargin = topMargin
            })
        }
        action("更换位置") {
            a.chooseItem("更换后需重新开启自动备份",listOf("应用内目录","选择文件夹或 U 盘","HTTPS WebDAV")) {
                when (it) {
                    0 -> { destination(""); show() }
                    1 -> pick()
                    else -> webDav()
                }
            }
        }
        fun toggle(name: String, title: String) {
            box.addView(Switch(a).apply {
                text = title
                textSize = 15f
                minHeight = UiKit.dp(a,44f)
                isChecked = prefs.getBoolean(name,false)
                setOnClickListener {
                    prefs.edit().putBoolean(name,isChecked).apply()
                    if (name != "scratch") try {
                        Backups.schedule()
                    } catch (_: Exception) {
                        isChecked = !isChecked
                        prefs.edit().putBoolean(name,isChecked).apply()
                        a.notice("系统未能安排备份，请检查后台运行权限")
                    }
                }
            })
        }
        toggle("enabled","每天自动备份")
        toggle("charging","自动备份仅在充电时进行")
        toggle("wifi","自动备份仅在 Wi-Fi 下进行")
        toggle("scratch","同时备份每份笔记的草稿纸")
        action("每份文档保留最近 " + prefs.getInt("keep",7) + " 个版本") {
            val choices = listOf(3,7,15,30)
            a.chooseItem("下次备份时清理超出的旧版本",choices.map { "$it 个版本" }) {
                prefs.edit().putInt("keep",choices[it]).apply()
                show()
            }
        }
        box.addView(label("只备份已保存的内容，未变化的文件会复用。备份文件未加密，请使用私有目录。"))
        box.addView(label(prefs.getString("result",null) ?: "此位置尚未执行备份"))
        action("预览与恢复单份文档") {
            a.prepare("正在读取版本…",{ Backups.versions() },::browse)
        }
        dialog = AlertDialog.Builder(a).setTitle("增量备份").setView(a.scrolling(box))
            .setNegativeButton("完成",null).setPositiveButton("立即备份") { _,_ ->
                a.prepare("正在检查变更并备份…",{ Backups.run() }) { show() }
            }.show()
    }

    private fun browse(versions: List<BackupVersion>) {
        if (versions.isEmpty()) return a.notice("此位置暂无备份")
        val groups = versions.groupBy { it.id }.values.toList()
        a.chooseItem("选择要恢复的文档",groups.map { it.first().name + "  ·  " + it.size + " 个版本" }) { i ->
            val items = groups[i]
            a.chooseItem(items.first().name,items.map {
                date.format(Date(it.time)) + (if (it.pages > 0) "  ·  ${it.pages} 页" else "") +
                    if (it.scratch != null) "  ·  含草稿" else ""
            }) { preview(items[it]) }
        }
    }

    private fun preview(v: BackupVersion) {
        a.prepare("正在读取预览…",{ Backups.preview(v) }) { preview ->
            val box = a.column()
            preview.image?.let { bitmap ->
                box.addView(ImageView(a).apply {
                    setImageBitmap(bitmap)
                    adjustViewBounds = true
                    maxHeight = UiKit.dp(a,270f)
                },LinearLayout.LayoutParams(-1,-2))
            }
            if (preview.text.isNotBlank()) box.addView(label(preview.text))
            box.addView(label(date.format(Date(v.time)) + if (v.scratch != null) "  ·  含草稿纸" else ""))
            box.addView(label("恢复后会在书架中创建副本，保留现有文档。"))
            AlertDialog.Builder(a).setTitle(v.name).setView(a.scrolling(box))
                .setNegativeButton("取消",null).setPositiveButton("恢复为副本") { _,_ ->
                    a.prepare("正在校验并恢复…",{ Backups.restore(v) }) {
                        refresh()
                        a.notice("已恢复 · " + it.name)
                    }
                }.show()
        }
    }
}
