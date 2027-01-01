package com.inknote.app.ui

import com.inknote.app.model.Page
import org.json.JSONObject

internal class ExcerptLocations {
    private class Book(val name:String, val pages:Map<String,Int>)
    private val books=HashMap<String,Book>()

    fun add(id:String,name:String,pages:List<Page>) {
        val positions=HashMap<String,Int>(pages.size)
        pages.forEachIndexed { index,page -> positions[page.id]=index+1 }
        books[id]=Book(name,positions)
    }

    fun label(source:JSONObject):String {
        val book=books[source.optString("doc")]
        val positions=Knowledge.sourceParts(source).map { part ->
            val page=book?.pages?.get(part.optString("page"))
            val previous=part.optInt("pageNumber")
            when {
                page!=null -> "第 $page 页"
                previous>0 -> "摘录时第 $previous 页"
                else -> "原页不可用"
            }
        }.distinct()
        return (book?.name ?: "原书不可用")+" · "+positions.joinToString("、")
    }

    companion object {
        private val space=Regex("\\s+")
        fun searchable(value:String)=value.replace(space,"")
    }
}
