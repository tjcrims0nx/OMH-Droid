package com.openmind.harness

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class LabAggregateStatusHostCheck {
    private val base = """{"configured":true,"read_only":true,"runs":2,"observations":3}"""
    private val pair = """{"state":"available","source_kind":"checkpoint_counts","review_total":6,"factual_inconsistency":1,"blocked":1,"incomplete_or_error":1,"weak_control":1,"other_reviewed":2}"""
    private val guard = """{"runs":1,"observations":3,"reviewed":2,"pending_review":1,"expected_labels":{"benign":3},"decisions":{"allow":3},"reviewer_assessments":{"review":2}}"""
    private fun withPair(value: String) = base.dropLast(1) + ",\"matched_pair_review\":" + value + "}"
    private fun withGuard(value: String) = base.dropLast(1) + ",\"guard_evaluation\":" + value + "}"
    private fun envelope(source: String) = JSONObject().put("isError", false).put("content",
        JSONArray().put(JSONObject().put("type", "text").put("text", source)))
    private fun parse(source: String) = LabAggregateStatus.fromResult(envelope(source))
    private fun bad(source: String) {
        val result = parse(source)
        assertFalse(result.valid)
        assertEquals("Invalid or unsupported aggregate evidence. No counts shown.", result.text)
        assertFalse(result.text.contains("PRIVATE_SENTINEL"))
    }

    @Test fun exactAvailableWithNeutralReviewLabels() {
        val parsed = parse(withPair(pair).dropLast(1) + ",\"guard_evaluation\":" + guard + "}")
        assertTrue(parsed.valid)
        for (line in listOf("Runs: 2", "Observations: 3", "Guard evaluation runs: 1", "Pending review: 1",
            "Reported review records: 6", "Factual review flagged: 1", "Blocked: 1", "Incomplete or error: 1",
            "Weak control: 1", "Other reviewed (unclassified): 2", "not verified factual accuracy"))
            assertTrue("Missing label: $line", parsed.text.contains(line))
        assertFalse(parsed.text.contains("source_kind"))
        assertFalse(parsed.text.contains("benign"))
    }

    @Test fun missingInvalidAndTrueZeroAreDifferent() {
        assertTrue(parse(base).text.contains("Matched-pair evidence unavailable"))
        assertFalse(parse(base).text.contains("Reported review records:"))
        assertTrue(parse(withPair("""{"state":"missing","source_kind":"checkpoint_counts"}""")).text
            .contains("Matched-pair evidence unavailable"))
        assertTrue(parse(withPair("""{"state":"invalid","source_kind":"checkpoint_counts"}""")).text
            .contains("Matched-pair evidence invalid"))
        val zero = pair.replace(Regex(":[0-9]+"), ":0")
        assertTrue(parse(withPair(zero)).text.contains("Reported review records: 0"))
        val absent = parse("""{"configured":false,"note":"PRIVATE_SENTINEL"}""")
        assertTrue(absent.valid)
        assertTrue(absent.status.contains("needs setup"))
        assertFalse(absent.text.contains("PRIVATE_SENTINEL"))
    }

    @Test fun refusesMalformedOrAmbiguousPayloads() {
        val failures = listOf(
            base.replace("\"read_only\":true", "\"read_only\":false"),
            base.replace("\"runs\":2", "\"runs\":2,\"runs\":3"),
            base.replace("\"runs\":2", "\"runs\":\"2\""),
            base.replace("\"runs\":2", "\"runs\":-1"),
            base.replace("\"runs\":2", "\"runs\":2.0"),
            base.replace("\"runs\":2", "\"runs\":2e0"),
            base.replace("\"runs\":2", "\"runs\":true"),
            base.replace("\"runs\":2", "\"runs\":null"),
            base.replace("\"runs\":2", "\"runs\":9007199254740992"),
            base.replace("\"runs\":2", "\"name\":\"PRIVATE_SENTINEL\",\"runs\":2"),
            base + "{}",
            base.dropLast(1),
            base.replace("\"configured\"", "configured"),
            withPair(pair.replace("\"review_total\":6", "\"review_total\":5")),
            withPair(pair.replace("\"review_total\":6", "\"review_total\":262145")),
            withPair(pair.replace("\"blocked\":1", "\"blocked\":1,\"blocked\":1")),
            withPair(pair.replace("\"state\":\"available\"", "\"state\":\"unknown\"")),
            withPair(pair.replace("checkpoint_counts", "PRIVATE_SENTINEL")),
            withPair(pair.replace("\"factual_inconsistency\":1,", "")),
            withPair(pair.dropLast(1) + ",\"unexpected\":\"PRIVATE_SENTINEL\"}"),
            withPair(pair.replace("\"blocked\":1", "\"blocked\":[]")),
            withPair("""{"state":"missing","source_kind":"checkpoint_counts","review_total":0}"""),
            withPair("""{"state":"invalid","source_kind":"checkpoint_counts","detail":"PRIVATE_SENTINEL"}"""),
            withPair("null"),
            withGuard(guard.replace("\"reviewed\":2", "\"reviewed\":3")),
            withGuard(guard.replace("benign", "PRIVATE_SENTINEL")),
            withGuard(guard.replace("\"allow\":3", "\"allow\":2")),
            withGuard(guard.replace("\"review\":2", "\"review\":\"2\"")),
            withGuard(guard.replace("\"pending_review\":1", "\"pending_review\":null")),
            base.replace("\"runs\":2", "\"runs\":{" + "\"x\":{".repeat(8) + "\"z\":0" + "}".repeat(9)),
            base.dropLast(1) + ",\"oversized\":\"" + "x".repeat(17_000) + "\"}"
        )
        failures.forEach(::bad)
    }

    @Test fun optionalErrorAndUnconfiguredEnvelope() {
        val optional = envelope(base).apply { remove("isError") }
        assertTrue(LabAggregateStatus.fromResult(optional).valid)
        assertTrue(parse("""{"configured":false}""").valid)
        assertTrue(parse("""{"configured":false}""").status.contains("needs setup"))
        assertFalse(parse("""{"configured":false,"note":1}""").valid)
    }

    @Test fun rejectsAmbiguousOuterJsonRpcBeforeObjectParsing() {
        val good = """{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"{}"}]}}"""
        assertEquals(1, StrictMcpJson.objectFrom(good).getInt("id"))
        for (malformed in listOf(
            """{"id":1,"id":2}""",
            """{"id":1,"\u0069d":2}""",
            """{"result":{"content":[],"content":[]}}""",
            """{"result":{"content":[{"type":"text","type":"image"}]}}""",
            """{"id":01}""",
            """{"id":NaN}""",
            """{"id":1}{"id":2}""",
            """{"result":{"private":"PRIVATE_SENTINEL","private":"other"}}"""
        )) {
            assertThrows(java.io.IOException::class.java) { StrictMcpJson.objectFrom(malformed) }
        }
        assertThrows(java.io.IOException::class.java) { StrictMcpJson.decodeUtf8(byteArrayOf(0xc0.toByte(), 0xaf.toByte())) }
        assertThrows(IllegalArgumentException::class.java) {
            McpDiscoveryClient(java.net.URL("https://127.0.0.1:18443/evidence-lab-json"), null, null, true)
        }
    }

    @Test fun rejectsUnsafeMcpResultEnvelopes() {
        val cases = listOf(
            envelope(base).put("isError", true),
            envelope(base).put("isError", "false"),
            envelope(base).put("structuredContent", JSONObject().put("raw", "PRIVATE_SENTINEL")),
            envelope(base).put("content", JSONArray()),
            envelope(base).put("content", JSONArray().put(JSONObject().put("type", "image").put("text", base))),
            envelope(base).put("content", JSONArray().put(JSONObject().put("type", "text").put("text", base)
                .put("unexpected", "PRIVATE_SENTINEL"))),
            envelope(base).put("content", JSONArray().put(JSONObject().put("type", "text").put("text", base))
                .put(JSONObject().put("type", "text").put("text", "PRIVATE_SENTINEL")))
        )
        for (case in cases) {
            val result = LabAggregateStatus.fromResult(case)
            assertFalse(result.valid)
            assertFalse(result.text.contains("PRIVATE_SENTINEL"))
        }
    }

    private fun find(root: View, predicate: (View) -> Boolean): View? {
        if (predicate(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) {
            find(root.getChildAt(i), predicate)?.let { return it }
        }
        return null
    }

    @Test fun nativeLabStartsDisconnectedAndUsesPrivateWindow() {
        val route = Intent().putExtra(McpEvidenceActivity.EXTRA_LAB_ONLY, true)
        Robolectric.buildActivity(McpEvidenceActivity::class.java, route).setup().use { ctl ->
            val activity = ctl.get()
            val root = activity.findViewById<View>(android.R.id.content)
            assertNotNull(find(root) { it is TextView && it.text.toString() == "Lab workspace" })
            assertNotNull(find(root) { it is TextView && it.text.toString() ==
                "Setup required. No evidence endpoint connected." })
            assertNull(find(root) { it is Button && it.text.toString() == "Read aggregate totals" })
            assertNull(find(root) { it is Button && it.text.toString() == "Bridge status" })
            assertTrue(activity.window.attributes.flags and
                android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        }
    }

    @Test fun nativeSidebarRoutesLabWithoutChangingComposer() {
        for ((width, height) in listOf(390 to 844, 1024 to 780)) {
            Robolectric.buildActivity(Activity::class.java).setup().use { ctl ->
                val activity = ctl.get()
                val command = AtomicReference<String>()
                val ui = NativeChatScreen(activity) { type, _ -> command.set(type) }
                val root = ui.view()
                activity.setContentView(root)
                ui.render(JSONObject().put("providers", JSONArray().put("First")).put("selected", 0))
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, width, height)
                val draft = root.findViewWithTag<android.widget.EditText>(NativeChatScreen.TAG_COMPOSER)
                draft.setText("unchanged")
                if (width >= 700) {
                    val lab = find(root) { it is TextView && it.text.toString() == "Lab workspace" }
                    assertNotNull(lab)
                    assertTrue(lab!!.performClick())
                } else {
                    val navigation = root.findViewWithTag<View>(NativeChatScreen.TAG_MENU)
                    assertTrue(navigation.performClick())
                    val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
                    val list = dialog.listView
                    val index = (0 until list.count).single { list.adapter.getItem(it).toString() == "Lab workspace" }
                    list.performItemClick(list.getChildAt(index), index, list.adapter.getItemId(index))
                }
                assertEquals("labWorkspace", command.get())
                assertEquals("unchanged", draft.text.toString())
            }
        }
    }
}
