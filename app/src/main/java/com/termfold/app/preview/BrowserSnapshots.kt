package com.termfold.app.preview

import org.json.JSONObject

/** One bounded history per WebView. A narrow search must not replace the page baseline. */
internal class BrowserSnapshots {
    private data class Query(val scope: String, val find: String, val all: Boolean, val links: Boolean)
    private data class Frame(val header: String, val lines: Map<Int, String>, val headings: String, val errors: Int)
    private val history = LinkedHashMap<Query, Frame>()
    private var document = ""

    @Synchronized
    fun render(data: JSONObject, args: JSONObject, errors: Int, save: (String) -> String): String {
        val query = Query(args.optString("scope").trim(), args.optString("find").trim().lowercase(),
            args.optBoolean("all"), args.optBoolean("links"))
        val url = data.optString("url")
        val identity = url + "\n" + data.optString("document")
        if (document != identity) {
            history.clear()
            document = identity
        }
        val header = buildString {
            append(data.optString("title").take(100)).append(" | ").append(url)
            val max = data.optInt("scrollHeight") - data.optInt("viewHeight")
            if (max > 0) append(" y=${data.optInt("scrollY")}/$max")
        }
        val items = data.getJSONArray("items")
        val objects = List(items.length()) { items.getJSONObject(it) }
        val file = runCatching {
            save(buildString {
                appendLine(header)
                objects.forEach { appendLine(line(it, links = true)) }
            })
        }.getOrNull()
        val candidates = when {
            query.find.isNotEmpty() -> objects.filter { item ->
                fields.any { item.optString(it).contains(query.find, ignoreCase = true) }
            }
            query.all -> objects
            else -> objects.filter { it.optBoolean("visible") }
        }
        val headings = if (query.find.isNotEmpty()) "" else data.optJSONArray("headings")?.let { heads ->
            (0 until minOf(heads.length(), 5)).map { heads.getString(it).take(60) }.distinct().joinToString(" | ")
        }.orEmpty()
        val lines = candidates.associate { it.getInt("ref") to line(it, query.links || query.find.isNotEmpty()) }
        val previous = history.remove(query)
        history[query] = Frame(header, lines, headings, errors)
        if (history.size > 8) history.remove(history.keys.first())
        val delta = args.optBoolean("changed") && previous != null
        return buildString {
            if (!delta || previous?.header != header) appendLine(header)
            if (headings != previous?.headings || !delta) {
                if (headings.isNotBlank()) appendLine(headings)
                else if (delta && previous?.headings?.isNotBlank() == true) appendLine("-headings")
            }
            if (delta && previous != null) {
                val changes = lines.filter { (ref, text) -> previous.lines[ref] != text }
                val removed = previous.lines.keys - lines.keys
                changes.entries.take(40).forEach { (ref, text) ->
                    appendLine((if (ref in previous.lines) "~" else "+") + text)
                }
                if (removed.isNotEmpty()) appendLine("-" + removed.take(40).joinToString(","))
                val omitted = (changes.size - 40).coerceAtLeast(0) + (removed.size - 40).coerceAtLeast(0)
                if (omitted > 0) appendLine("+$omitted changes; use all")
            } else {
                val limit = if (query.all && query.find.isEmpty()) lines.size else 40
                lines.values.take(limit).forEach { appendLine(it) }
                if (lines.isEmpty()) appendLine("No matching controls")
                val more = (if (query.find.isEmpty()) objects.size else lines.size) - minOf(limit, lines.size)
                if (more > 0) appendLine("+$more more" + (file?.let { " · $it" } ?: " · use find"))
            }
            if (errors > 0 && (!delta || previous?.errors != errors)) appendLine("Console errors: $errors")
            if (delta && errors == 0 && previous?.errors != 0) appendLine("Console clear")
            if (isEmpty()) append("Unchanged")
        }.trimEnd()
    }

    private fun line(o: JSONObject, links: Boolean) = buildString {
        append('[').append(o.getInt("ref")).append("] ").append(o.optString("role"))
        val name = o.optString("name").take(80)
        if (name.isNotBlank()) append(' ').append(name)
        if (o.has("value")) append('=').append(JSONObject.quote(o.optString("value").take(60)))
        if (o.has("checked")) append(if (o.optBoolean("checked")) " checked" else " unchecked")
        if (o.optBoolean("disabled")) append(" disabled")
        if (o.optBoolean("readonly")) append(" readonly")
        if (o.has("expanded")) append(if (o.optBoolean("expanded")) " expanded" else " collapsed")
        if (o.optBoolean("selected")) append(" selected")
        if (links && o.has("href")) append(" → ").append(o.optString("href").take(160))
        if (!o.optBoolean("visible")) append(" ↓")
    }

    private val fields = listOf("name", "role", "value", "href")
}
