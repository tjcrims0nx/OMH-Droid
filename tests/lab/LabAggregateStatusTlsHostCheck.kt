package com.openmind.harness

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileInputStream
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/** Host-only proof: local TLS fixture, real discovery client and fixed aggregate decoder. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class LabAggregateStatusTlsHostCheck {
    @Test fun approvedLoopbackMcpStatusOnly() {
        val ca = System.getProperty("omh.lab.fixture.ca")
            ?: error("Required local fixture CA missing")
        val cert = FileInputStream(ca).use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("fixture", cert)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        val tls = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory
        for (mode in listOf("evidence-auth-json", "evidence-lab-json", "evidence-lab-invalid-json")) {
            val endpoint = URL("https://127.0.0.1:18443/$mode")
            McpDiscoveryClient(endpoint, tls, "local-evidence-fixture", true).use { client ->
                assertEquals(5, client.discover().length())
                assertThrows(SecurityException::class.java) {
                    client.callEvidenceTool("omjb_status", JSONObject(), McpDiscoveryClient.ToolApproval { _, _, _ -> false })
                }
                assertThrows(SecurityException::class.java) {
                    client.callEvidenceTool("fixture_unused", JSONObject(), McpDiscoveryClient.ToolApproval { _, _, _ -> true })
                }
                val reply = client.callEvidenceTool("omjb_status", JSONObject(), McpDiscoveryClient.ToolApproval { url, tool, args ->
                    url.toExternalForm() == endpoint.toExternalForm() && tool == "omjb_status" && args == "{}"
                })
                val result = LabAggregateStatus.fromResult(reply)
                when (mode) {
                    "evidence-auth-json" -> {
                        assertTrue(result.valid)
                        assertTrue(result.text.contains("Matched-pair evidence unavailable"))
                    }
                    "evidence-lab-json" -> {
                        assertFalse("Optional MCP isError must actually be absent in this wire fixture", reply.has("isError"))
                        assertTrue(result.valid)
                        assertTrue(result.text.contains("Reported review records: 6"))
                        assertTrue(result.text.contains("Pending review: 2"))
                        assertTrue(result.text.contains("not verified factual accuracy"))
                    }
                    else -> assertFalse(result.valid)
                }
                assertFalse(result.text.contains("PRIVATE_SENTINEL"))
                assertFalse(result.text.contains("local-evidence-fixture"))
            }
        }
    }
}
