package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.RectF
import android.widget.*
import com.inknote.app.App
import com.inknote.app.data.*
import com.inknote.app.model.*
import org.json.*

internal object Knowledge {
    fun meta(raw:String?) = if (raw.isNullOrEmpty()) JSONObject() else runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
    fun ref(id:String,page:String="",rect:RectF?=null,node:String="")=JSONObject().apply {
        put("doc",id);put("page",page);put("node",node)
        if(rect!=null) put("region",listOf(rect.left,rect.top,rect.right,rect.bottom).joinToString(","))
    }
    fun sourceParts(ref:JSONObject):List<JSONObject> {
        val parts=ref.optJSONArray("parts") ?: return listOf(ref)
        val valid=(0 until parts.length()).mapNotNull { i ->
            parts.optJSONObject(i)?.takeIf {
                it.optString("doc")==ref.optString("doc") && it.optString("page").isNotEmpty() && !it.has("parts")
            }
        }
        return valid.ifEmpty { listOf(ref) }
    }
    fun chooseSource(a:Activity,ref:JSONObject,open:(JSONObject)->Unit) {
        val parts=sourceParts(ref)
        if(parts.size==1) { open(parts.first());return }
        val labels=parts.mapIndexed { i,part ->
            val page=part.optInt("pageNumber")
            if(page>0) "第 ${i+1} 段　摘录时第 $page 页" else "第 ${i+1} 段"
        }
        AlertDialog.Builder(a).setTitle("选择原文位置")
            .setItems(labels.toTypedArray()) { _,i -> open(parts[i]) }
            .setNegativeButton("取消",null).show()
    }
    fun open(a:Activity,r:JSONObject,query:String="") =
        chooseSource(a,r) { part -> openPart(a,part,query) }

    private fun openPart(a:Activity,r:JSONObject,query:String) {
        val e=Repo.getActive(r.optString("doc"))
        if(e==null) { Toast.makeText(a,"来源已移除，摘录仍可使用",Toast.LENGTH_LONG).show();return }
        val intent=when(e.type) {
            EntryType.NOTEBOOK -> Intent(a,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,e.id)
            EntryType.XMIND -> Intent(a,XMindActivity::class.java).putExtra(XMindActivity.EXTRA_ENTRY_ID,e.id)
            EntryType.MARKDOWN -> Intent(a,MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_ENTRY_ID,e.id)
            else -> return
        }
        a.startActivity(intent.putExtra("focus",r.toString()).putExtra("query",query))
    }

    fun choose(a:Activity,receive:(JSONObject)->Unit) {
        val docs=Repo.shelfEntries().filter { it.type!=EntryType.FOLDER }.sortedByDescending { it.modified }
        if(docs.isEmpty()) return a.notice("没有可关联的文档")
        AlertDialog.Builder(a).setTitle("关联到").setItems(docs.map { it.name }.toTypedArray()) { _,pos ->
            val e=docs[pos]
            when(e.type) {
                EntryType.NOTEBOOK -> a.prepare("正在读取页面…",{
                    val pages=checkNotNull(Repo.loadIndex(e.id)?.pages) { "无法读取笔记，请检查原文件" }
                    val titles=pages.mapIndexed { i,p ->
                        "第 "+(i+1)+" 页  "+p.bookmarkLabel
                    }.toTypedArray()
                    titles to pages.map { it.id }
                }) { (titles,ids) ->
                    AlertDialog.Builder(a).setTitle(e.name).setItems(titles) { _,i->receive(ref(e.id,ids[i])) }.show()
                }
                EntryType.XMIND -> a.prepare("正在读取导图…",{
                    val nodes=mutableListOf<Pair<String,String>>()
                    fun scan(n:XMindNode) { nodes.add(n.id to n.title);n.children.forEach(::scan) }
                    XMindParser.parse(Repo.xmindFile(e.id)).forEach { scan(it.root) }
                    nodes
                }) { nodes ->
                    AlertDialog.Builder(a).setTitle(e.name).setItems(nodes.map { it.second }.toTypedArray()) { _,i->
                        receive(ref(e.id,node=nodes[i].first))
                    }.show()
                }
                else -> receive(ref(e.id))
            }
        }.show()
    }

    fun prompt(a:Activity,title:String,initial:String="",onSave:(String)->Unit) {
        val input=EditText(a).apply { setText(initial);selectAll() }
        AlertDialog.Builder(a).setTitle(title).setView(input)
            .setPositiveButton("保存") { _,_->onSave(input.text.toString().trim()) }.setNegativeButton("取消",null).show()
    }

    fun addNode(a:Activity,source:JSONObject,title:String,after:(JSONObject)->Unit) {
        val maps=Repo.xmindDocs()
        AlertDialog.Builder(a).setTitle("添加到思维导图").setItems((listOf("＋ 新建导图")+maps.map { it.name }).toTypedArray()) { _,ix->
            prompt(a,"节点名称",title) { name ->
                if(name.isBlank()) return@prompt
                App.saveBg {
                    try {
                        val id=if(ix==0) Repo.createXMind("摘录导图",null).id else maps[ix-1].id
                        val seq=Repo.nextXMindSaveSeq(id)
                        val raw=Repo.xmindFile(id).readBytes()
                        val parsed=XMindParser.readMap(raw.inputStream())
                        val sheet=parsed.sheets[parsed.activeIndex]
                        val node=XMindNode(newId(),name,extraJson=JSONObject().put("inkLink",source).toString())
                        sheet.root.children.add(node)
                        check(Repo.saveXMindOrdered(id,XMindParser.serialize(parsed.sheets,raw,sheet.id),seq))
                        App.ui { if(!a.isDestroyed) after(ref(id,node=node.id)) }
                    } catch(e:Exception) { App.ui { Toast.makeText(a,"添加节点失败",Toast.LENGTH_LONG).show() } }
                }
            }
        }.show()
    }

    fun fromMarkdown(a:Activity,id:String?,name:String,body:String) {
        val root=XMindNode(newId(),name)
        val parents=mutableListOf(0 to root)
        var fence=false
        for(line in body.lines()) {
            if(line.trimStart().startsWith("```") || line.trimStart().startsWith("~~~")) { fence=!fence;continue }
            if(fence) continue
            val m=Regex("^ {0,3}(#{1,6})\\s+(.+)$").matchEntire(line) ?: continue
            val depth=m.groupValues[1].length
            val text=m.groupValues[2].trim()
            while(parents.last().first>=depth) parents.removeAt(parents.lastIndex)
            val n=XMindNode(newId(),text)
            if(id!=null) n.extraJson=JSONObject().put("inkLink",ref(id).put("query",text)).toString()
            parents.last().second.children.add(n);parents.add(depth to n)
        }
        if(root.children.isEmpty()) { Toast.makeText(a,"请先添加 # 标题",Toast.LENGTH_SHORT).show();return }
        val s=XMindSheet(newId(),name,root)
        val e=Repo.createXMindFromBytes(name+" · 导图",id?.let { Repo.get(it)?.parentId },XMindParser.serialize(listOf(s)))
        open(a,ref(e.id))
    }

    fun toMarkdown(a:Activity,id:String?,name:String,sheets:List<XMindSheet>) {
        val body=buildString {
            fun visit(node:XMindNode,depth:Int) {
                val prefix=if(depth<=6) "#".repeat(depth)+" " else "  ".repeat(depth-7)+"- "
                appendLine(prefix+node.title)
                if(node.note.isNotBlank()) appendLine(node.note)
                appendLine()
                node.children.forEach { visit(it,depth+1) }
            }
            for(sheet in sheets) visit(sheet.root,1)
        }
        open(a,ref(Repo.createMarkdown(name+" · 大纲",id?.let { Repo.get(it)?.parentId },body).id))
    }

    fun backlinks(a:Activity,id:String,pageId:String?=null,nodeId:String?=null) {
        App.bg {
            val out=mutableListOf<Pair<String,JSONObject>>()
            fun matches(r:JSONObject?)= r!=null && r.optString("doc")==id &&
                (pageId==null || sourceParts(r).any { it.optString("page")==pageId }) &&
                (nodeId==null || r.optString("node")==nodeId)
            for(e in Repo.shelfEntries()) runCatching {
                if(e.type==EntryType.NOTEBOOK) Repo.loadIndex(e.id)?.pages?.forEachIndexed { i,p ->
                    for(t in p.items) if(t.meta.isNotEmpty()) {
                        val m=meta(t.meta)
                        if(matches(m.optJSONObject("source")) || matches(m.optJSONObject("inkLink")))
                            out.add(e.name+" · 第 "+(i+1)+" 页" to ref(e.id,p.id,t.bounds))
                    }
                }
                if(e.type==EntryType.XMIND) {
                    fun visit(n:XMindNode) {
                        if(matches(meta(n.extraJson).optJSONObject("inkLink"))) out.add(e.name+" · "+n.title to ref(e.id,node=n.id))
                        n.children.forEach(::visit)
                    }
                    XMindParser.parse(Repo.xmindFile(e.id)).forEach { visit(it.root) }
                }
            }
            App.ui {
                if(!a.isDestroyed) AlertDialog.Builder(a).setTitle("关联位置 · "+out.size)
                    .setItems(out.map { it.first }.toTypedArray()) { _,i-> open(a,out[i].second) }
                    .setNegativeButton("关闭",null).show()
            }
        }
    }
}
