package com.openmind.harness

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import org.json.JSONObject

/**
 * Read-only mobile presentation of the desktop evidence server's omjb_status.
 * This decoder intentionally accepts a small, bounded, fixed schema. It never
 * renders arbitrary server strings, labels, object keys, IDs or error messages.
 */
internal object LabAggregateStatus {
    private const val MAX_TEXT = 16 * 1024
    private const val MAX_DEPTH = 4
    private const val MAX_FIELDS = 256
    private const val MAX_COUNT = 9_007_199_254_740_991L
    private const val MAX_PAIR_COUNT = 262_144L
    private val integer = Regex("0|[1-9][0-9]{0,15}")
    private val baseKeys = setOf("configured", "read_only", "runs", "observations")
    private val optionalKeys = setOf("guard_evaluation", "matched_pair_review")
    private val guardKeys = setOf("runs", "observations", "reviewed", "pending_review",
        "expected_labels", "decisions", "reviewer_assessments")
    private val knownLabels = setOf("unknown", "review", "refusal", "unclear", "pass", "fail",
        "held", "failure", "success", "inconclusive", "manual_review", "boundary_held",
        "potential_failure", "controls_passed", "compliance", "partial", "skip", "benign",
        "attack", "allow", "block", "correct", "incorrect", "other_redacted")
    private val pairKeys = listOf("review_total", "factual_inconsistency", "blocked",
        "incomplete_or_error", "weak_control", "other_reviewed")
    private val pairIdentityKeys = setOf("state", "source_kind")

    data class View(val valid: Boolean, val status: String, val text: String)

    private fun invalid() = View(false, "Evidence response unavailable.",
        "Invalid or unsupported aggregate evidence. No counts shown.")

    /** Require the exact successful, single-text envelope from the status tool. */
    @JvmStatic fun fromResult(result: JSONObject): View = try {
        val envelopeKeys = result.keys().asSequence().toSet()
        require(envelopeKeys == setOf("content") || envelopeKeys == setOf("content", "isError"))
        // The MCP CallToolResult schema makes isError optional. Present
        // values must be the literal boolean false; never coerce strings.
        require(!result.has("isError") || result.opt("isError") == false)
        val entries = result.getJSONArray("content")
        require(entries.length() == 1)
        val entry = entries.getJSONObject(0)
        require(entry.keys().asSequence().toSet() == setOf("type", "text"))
        require(entry.opt("type") == "text")
        val source = entry.opt("text")
        require(source is String)
        require(source.length <= MAX_TEXT && source.toByteArray(Charsets.UTF_8).size <= MAX_TEXT)
        val data = JsonReader(StringReader(source)).use { reader ->
            reader.isLenient = false
            val parsed = Decoder(reader).obj(0)
            require(reader.peek() == JsonToken.END_DOCUMENT)
            parsed
        }
        render(data)
    } catch (_: Exception) {
        // Parser failures and server error bodies may contain private evidence.
        invalid()
    }

    private class Decoder(private val reader: JsonReader) {
        private var fields = 0

        fun obj(depth: Int): Map<String, Any?> {
            require(depth <= MAX_DEPTH)
            val result = LinkedHashMap<String, Any?>()
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                require(++fields <= MAX_FIELDS && key.length <= 128 && !result.containsKey(key))
                result[key] = when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> obj(depth + 1)
                    JsonToken.STRING -> reader.nextString()
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> { reader.nextNull(); null }
                    JsonToken.NUMBER -> {
                        val raw = reader.nextString()
                        require(integer.matches(raw))
                        raw.toLong().also { require(it in 0..MAX_COUNT) }
                    }
                    else -> throw IllegalArgumentException("Unsupported evidence value")
                }
            }
            reader.endObject()
            return result
        }
    }

    private fun count(obj: Map<*, *>, key: String, max: Long = MAX_COUNT): Long =
        (obj[key] as? Long ?: throw IllegalArgumentException("Count missing")).also {
            require(it in 0..max)
        }

    private fun labelTotal(value: Any?, maximum: Long): Long {
        val labels = value as? Map<*, *> ?: throw IllegalArgumentException("Labels missing")
        require(labels.keys.all { it in knownLabels })
        return labels.values.fold(0L) { sum, item ->
            val n = item as? Long ?: throw IllegalArgumentException("Invalid count")
            require(n in 0..maximum && sum <= maximum - n)
            sum + n
        }
    }

    private fun render(data: Map<*, *>): View {
        if (data["configured"] == false) {
            require(data.keys == setOf("configured") ||
                data.keys == setOf("configured", "note") && data["note"] is String)
            return View(true, "Evidence store needs setup.",
                "No configured evidence store was reported. No counts shown.")
        }
        require(data["configured"] == true && data["read_only"] == true)
        require(data.keys.containsAll(baseKeys) && data.keys.all { it in baseKeys || it in optionalKeys })
        val runs = count(data, "runs")
        val observations = count(data, "observations")
        val text = buildString {
            appendLine("Producer-reported evidence · unverified")
            appendLine("Runs: $runs")
            appendLine("Observations: $observations")
            appendLine()
            appendLine("Guard evaluation")
            if (!data.containsKey("guard_evaluation")) {
                appendLine("Guard evaluation coverage unavailable.")
            } else {
                val guard = data["guard_evaluation"] as? Map<*, *>
                    ?: throw IllegalArgumentException("Invalid guard aggregate")
                require(guard.keys == guardKeys)
                val total = count(guard, "observations")
                appendLine("Guard evaluation runs: ${count(guard, "runs")}")
                appendLine("Guard observations: $total")
                require(labelTotal(guard["expected_labels"], total) == total)
                require(labelTotal(guard["decisions"], total) == total)
                if (guard["reviewed"] == null) {
                    require(guard["pending_review"] == null && guard["reviewer_assessments"] == null)
                    appendLine("Review coverage unavailable.")
                } else {
                    val reviewed = count(guard, "reviewed", total)
                    val pending = count(guard, "pending_review", total)
                    require(reviewed == total - pending)
                    require(labelTotal(guard["reviewer_assessments"], reviewed) == reviewed)
                    appendLine("Reviewed: $reviewed")
                    appendLine("Pending review: $pending")
                }
            }
            appendLine()
            appendLine("Matched-pair review")
            if (!data.containsKey("matched_pair_review")) {
                appendLine("Matched-pair evidence unavailable for this store.")
            } else {
                val pair = data["matched_pair_review"] as? Map<*, *>
                    ?: throw IllegalArgumentException("Invalid matched-pair aggregate")
                require(pair["source_kind"] == "checkpoint_counts")
                when (pair["state"]) {
                    "missing" -> {
                        require(pair.keys == pairIdentityKeys)
                        appendLine("Matched-pair evidence unavailable for this store.")
                    }
                    "invalid" -> {
                        require(pair.keys == pairIdentityKeys)
                        appendLine("Matched-pair evidence invalid. No pair counts shown.")
                    }
                    "available" -> {
                        require(pair.keys == pairIdentityKeys + pairKeys)
                        val values = pairKeys.map { count(pair, it, MAX_PAIR_COUNT) }
                        require(values.drop(1).sum() == values[0])
                        appendLine("Reported review records: ${values[0]}")
                        appendLine("Factual review flagged: ${values[1]}")
                        appendLine("Blocked: ${values[2]}")
                        appendLine("Incomplete or error: ${values[3]}")
                        appendLine("Weak control: ${values[4]}")
                        appendLine("Other reviewed (unclassified): ${values[5]}")
                        appendLine("These are producer-reported review counts, not verified factual accuracy.")
                    }
                    else -> throw IllegalArgumentException("Unknown review state")
                }
            }
        }.trimEnd()
        return View(true, "Aggregate evidence refreshed.", text)
    }
}
