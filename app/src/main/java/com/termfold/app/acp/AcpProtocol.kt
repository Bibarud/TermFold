package com.termfold.app.acp

import org.json.JSONObject

// Some agents publish slash commands before session/new returns the id.
internal fun acceptsSession(active: String?, incoming: String) =
    active == null || incoming.isBlank() || incoming == active

internal fun explainSandboxError(agentId: String, output: String): String {
    if (agentId != "codex-acp" ||
        !output.contains("cannot establish app-server socket mount isolation")) return output
    return "Codex could not start Bubblewrap under Android PRoot. The command never ran. " +
        "Ask Codex to use run_approved for a one-time command or the browser MCP tools for browser tasks.\n\n$output"
}

internal fun parsePermission(id: Any, params: JSONObject): AcpPendingPermission? {
    val options = params.optJSONArray("options") ?: return null
    val choices = buildList {
        for (index in 0 until options.length()) {
            val option = options.optJSONObject(index) ?: continue
            val key = option.text("optionId")
            if (key.isBlank()) continue
            add(AcpPermissionOption(key, option.text("name").ifBlank { key }, option.text("kind")))
        }
    }.distinctBy { it.id }
    if (choices.isEmpty()) return null
    val tool = params.optJSONObject("toolCall")
    val input = tool?.optJSONObject("rawInput")
    val detail = listOf("command", "path", "filePath", "url").mapNotNull { field ->
        input?.text(field)?.takeIf { it.isNotBlank() }
    }.joinToString("\n")
    return AcpPendingPermission(id, tool?.text("toolCallId"), choices, tool?.text("title").orEmpty(), detail)
}

/** A bounded edit preview, removing unchanged leading and trailing lines. */
internal fun diffPreview(entry: JSONObject): String {
    val before = entry.text("oldText").lines()
    val after = entry.text("newText").lines()
    val limit = minOf(before.size, after.size)
    var start = 0
    while (start < limit && before[start] == after[start]) start++
    var end = 0
    while (end < limit - start && before[before.lastIndex - end] == after[after.lastIndex - end]) end++
    return buildString {
        append(entry.text("path"))
        fun lines(prefix: String, text: List<String>) {
            if (text.size == 1 && text.first().isEmpty()) return
            for (i in start until minOf(start + 80, text.size - end)) {
                append('\n').append(prefix).append(text[i].take(400))
            }
            if (text.size - end > start + 80) append("\n…")
        }
        lines("- ", before)
        lines("+ ", after)
    }
}
