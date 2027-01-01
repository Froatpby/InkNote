package com.inknote.app.model

import org.json.JSONArray
import org.json.JSONObject

internal class NoteTable(
    val cells: MutableList<MutableList<String>> = MutableList(5) { MutableList(3) { "" } },
    val widths: MutableList<Int> = MutableList(cells.first().size) { 154 },
    var rowHeight: Int = 54,
    var header: Boolean = true,
    var palette: Int = 0
) {
    val rows get() = cells.size
    val cols get() = widths.size
    init {
        require(rows in 1..MAX_ROWS && cols in 1..MAX_COLS && cells.all { row ->
            row.size == cols && row.all { it.length <= MAX_CHARS }
        })
        require(rowHeight in 36..126 && widths.all { it in 82..334 } && palette in 0..2)
    }
    fun insert(row: Boolean, after: Int) {
        if (row) {
            require(rows < MAX_ROWS) { "最多 $MAX_ROWS 行" }
            cells.add(after+1,MutableList(cols) { "" })
        } else {
            require(cols < MAX_COLS) { "最多 $MAX_COLS 列" }
            widths.add(after+1,widths[after])
            cells.forEach { it.add(after+1,"") }
        }
    }
    fun remove(row: Boolean, at: Int) {
        if (row) {
            require(rows > 1) { "至少保留一行" }
            cells.removeAt(at)
        } else {
            require(cols > 1) { "至少保留一列" }
            widths.removeAt(at)
            cells.forEach { it.removeAt(at) }
        }
    }
    fun paste(r: Int, c: Int, raw: String) {
        val data = raw.replace("\r\n","\n").replace('\r','\n').trimEnd('\n').split('\n').map { it.split('\t') }
        val needRows = r + data.size
        val needCols = c + data.maxOf { it.size }
        require(needRows <= MAX_ROWS && needCols <= MAX_COLS && data.all { row -> row.all { it.length <= MAX_CHARS } }) {
            "范围超出限制，每张表最多 $MAX_ROWS 行、$MAX_COLS 列，每格最多 $MAX_CHARS 字"
        }
        while (rows < needRows) insert(true,rows-1)
        while (cols < needCols) insert(false,cols-1)
        data.forEachIndexed { i, line -> line.forEachIndexed { j, text -> cells[r+i][c+j] = text } }
    }
    fun json() = JSONObject().put("kind","table").put("widths",JSONArray(widths))
        .put("height",rowHeight).put("header",header).put("palette",palette)
        .put("cells",JSONArray().apply { cells.forEach { put(JSONArray(it)) } })
    companion object {
        const val MAX_ROWS = 30
        const val MAX_COLS = 12
        const val MAX_CHARS = 120
        fun read(data: JSONObject): NoteTable {
            val rows = data.getJSONArray("cells")
            val sizes = data.getJSONArray("widths")
            require(rows.length() in 1..MAX_ROWS && sizes.length() in 1..MAX_COLS)
            val values = MutableList(rows.length()) { i ->
                val row = rows.getJSONArray(i)
                require(row.length() == sizes.length())
                MutableList(row.length()) { row.getString(it) }
            }
            return NoteTable(values, MutableList(sizes.length()) { sizes.getInt(it) },data.getInt("height"),
                data.getBoolean("header"),data.optInt("palette"))
        }
    }
}
