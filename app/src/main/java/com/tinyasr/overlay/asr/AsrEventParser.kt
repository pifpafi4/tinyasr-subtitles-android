package com.tinyasr.overlay.asr

import com.tinyasr.overlay.subtitle.AsrEvent
import com.tinyasr.overlay.subtitle.SubWord
import org.json.JSONArray
import org.json.JSONObject

/** Parses the JSON event arrays returned by `tinyasr_session_push`. */
object AsrEventParser {
    fun parse(json: String?): List<AsrEvent> {
        if (json.isNullOrBlank()) return emptyList()
        val trimmed = json.trim()
        if (trimmed == "[]" || trimmed == "null") return emptyList()
        return try {
            parseArray(JSONArray(trimmed))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseArray(array: JSONArray): List<AsrEvent> {
        val out = ArrayList<AsrEvent>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            when (obj.optString("type")) {
                "commit" -> out.add(AsrEvent.Commit(parseWords(obj.optJSONArray("words"))))
                "replace" -> out.add(AsrEvent.Replace(parseWords(obj.optJSONArray("words"))))
                "partial" -> out.add(
                    AsrEvent.Partial(
                        open = parseWords(obj.optJSONArray("open")),
                        tail = parseWords(obj.optJSONArray("tail")),
                    )
                )
                "eou" -> out.add(AsrEvent.Eou)
            }
        }
        return out
    }

    private fun parseWords(array: JSONArray?): List<SubWord> {
        if (array == null) return emptyList()
        val out = ArrayList<SubWord>(array.length())
        for (i in 0 until array.length()) {
            val w: JSONObject = array.optJSONObject(i) ?: continue
            val text = w.optString("text")
            if (text.isEmpty()) continue
            out.add(SubWord(text = text, join = w.optBoolean("join", false)))
        }
        return out
    }
}
