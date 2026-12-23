package com.meltemiapps.epistoli

import android.content.Context

/** One third-party component, from docs/THIRD_PARTY_NOTICES.md (copied into the app when it is built). */
data class Acknowledgement(val name: String, val version: String, val licence: String, val source: String, val use: String, val licenceText: String)

object Acknowledgements {
    fun bundled(context: Context) = parse(context.assets.open("THIRD_PARTY_NOTICES.md").bufferedReader().use { it.readText() })

    /** A table whose first column names a `###` section holding the licence text in a fenced block. */
    fun parse(markdown: String): List<Acknowledgement> {
        val lines = markdown.lines()
        val separator = lines.indexOfFirst { it.startsWith("|---") }
        require(separator > 0) { "no table" }
        val rows = lines.drop(separator + 1).takeWhile { it.startsWith("|") }.map { l -> l.split("|").drop(1).dropLast(1).map { it.trim() } }
        val texts = HashMap<String, String>()
        var i = separator
        while (i < lines.size) {
            if (lines[i].startsWith("### ")) {
                val name = lines[i].removePrefix("### ").trim()
                val start = (i until lines.size).firstOrNull { lines[it].startsWith("```") } ?: break
                val end = (start + 1 until lines.size).first { lines[it].startsWith("```") }
                texts[name] = lines.subList(start + 1, end).joinToString("\n")
                i = end
            }
            i++
        }
        require(rows.isNotEmpty() && texts.keys == rows.map { it[0] }.toSet()) { "the table and the licence texts don't match: ${texts.keys} / ${rows.map { it[0] }}" }
        return rows.map { Acknowledgement(it[0], it[1], it[2], it[3], it[4], texts.getValue(it[0])) }
    }
}
