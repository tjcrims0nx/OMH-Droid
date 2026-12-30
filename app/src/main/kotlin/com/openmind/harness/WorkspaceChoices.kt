package com.openmind.harness

import org.json.JSONArray

/** Saved preferences can order current results but never grant a model. */
internal object WorkspaceChoices {
    fun models(ids: List<String>, favorites: Set<String>, recent: List<String>, query: String): List<String> =
        ids.filter { it.contains(query, ignoreCase = true) }.sortedBy {
            when (it) {
                in favorites -> -1
                in recent -> recent.indexOf(it)
                else -> recent.size
            }
        }

    fun recent(value: String): List<String> = try {
        val raw = JSONArray(value)
        List(minOf(raw.length(), 5)) { raw.getString(it) }
    } catch (_: org.json.JSONException) { emptyList() }

    fun select(previous: List<String>, id: String): String =
        JSONArray((listOf(id) + previous).distinct().take(5)).toString()

    // The app appends chats and preserves their original indices on disk.
    fun chats(threads: JSONArray, pinned: Set<String>, raw: String): List<Int> {
        val query = raw.trim()
        return (threads.length() - 1 downTo 0).filter { index ->
            val thread = threads.optJSONArray(index) ?: return@filter false
            query.isEmpty() || (0 until thread.length()).any {
                thread.optJSONObject(it)?.optString("content")?.contains(query, ignoreCase = true) == true
            }
        }.sortedByDescending { it.toString() in pinned }
    }
}
