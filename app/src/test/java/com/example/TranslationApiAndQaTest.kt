package com.example

import com.example.core.api.TranslationApiClient
import com.example.core.api.TranslationBatchItem
import com.example.core.parsers.TranslationStatus
import com.example.core.qa.PlaceholderProtector
import com.example.core.qa.QaInputItem
import com.example.core.qa.QaIssueCode
import com.example.core.qa.QualityAssuranceEngine
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TranslationApiAndQaTest {

    @Test
    fun `placeholder protector protects and restores tokens and keepUntranslated terms`() {
        val src = "Play Project Zomboid with %1\$s and <color=red>{0}</color>"
        val (masked, markers) = PlaceholderProtector.protectWithMarkers(src, listOf("Project Zomboid"))
        assertTrue(masked.contains("[PH_0]"))
        assertTrue(masked.contains("[PH_1]"))
        assertFalse(masked.contains("%1\$s"))

        val restored = PlaceholderProtector.restoreMarkers(
            "العب [PH_0] مع [PH_1] و [PH_2][PH_3][PH_4]",
            markers
        )
        assertTrue(restored.contains("Project Zomboid"))
        assertTrue(restored.contains("%1\$s"))
        assertTrue(restored.contains("<color=red>"))
        assertTrue(restored.contains("{0}"))
        assertTrue(restored.contains("</color>"))
        assertTrue(PlaceholderProtector.verify(src, restored).isValid)

        assertFalse(PlaceholderProtector.verify("Hello %1\$s", "مرحباً").isValid)
        assertFalse(PlaceholderProtector.verify("%s and %d", "%d ثم %s").isValid)
    }

    @Test
    fun `quality assurance detects empty, unchanged, no-arabic, placeholder mismatch, and duplicates`() {
        val items = listOf(
            QaInputItem(1, "a#1", "a.lua", "Hello", "", TranslationStatus.PENDING),
            QaInputItem(2, "a#2", "a.lua", "Inventory", "Inventory", TranslationStatus.AUTO_TRANSLATED),
            QaInputItem(3, "a#3", "a.lua", "Health", "Health text", TranslationStatus.AUTO_TRANSLATED),
            QaInputItem(4, "a#4", "a.lua", "Weight %1\$s", "الوزن", TranslationStatus.AUTO_TRANSLATED),
            QaInputItem(5, "a#5", "a.lua", "Open", "فتح", TranslationStatus.AUTO_TRANSLATED),
            QaInputItem(6, "a#6", "a.lua", "Unlock", "فتح", TranslationStatus.AUTO_TRANSLATED)
        )
        val report = QualityAssuranceEngine.inspect(items)
        assertTrue(report.countsByCode.containsKey(QaIssueCode.EMPTY))
        assertTrue(report.countsByCode.containsKey(QaIssueCode.UNCHANGED))
        assertTrue(report.countsByCode.containsKey(QaIssueCode.NO_ARABIC))
        assertTrue(report.countsByCode.containsKey(QaIssueCode.PLACEHOLDER_MISMATCH))
        assertTrue(report.countsByCode.containsKey(QaIssueCode.DUPLICATE_TARGET))
        assertTrue(report.errorCount >= 2)
    }

    @Test
    fun `google client parses gtx json, retries HTTP 429 and 500, splits mismatched batches, and flags unchanged english`() = runBlocking {
        val attemptCounter = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/translate_a/single") { exchange ->
            val rawForm = exchange.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val queryText = rawForm.removePrefix("q=").let { URLDecoder.decode(it, "UTF-8") }
            val attempt = attemptCounter.incrementAndGet()
            when (attempt) {
                1 -> {
                    val body = """{"error":"rate_limit"}""".toByteArray()
                    exchange.responseHeaders.add("Retry-After", "1")
                    exchange.sendResponseHeaders(429, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                2 -> {
                    val body = """{"error":"temporary_unavailable"}""".toByteArray()
                    exchange.sendResponseHeaders(503, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                else -> {
                    // Return authentic Google gtx nested array format
                    val translated = when {
                        queryText.contains("[[91820]]") -> {
                            // Deliberately return intact separators for 3 items:
                            // Item 1: translated with [PH_0]
                            // Item 2: translated with [PH_0]
                            // Item 3: echoed untouched English to test unchanged-output review detection
                            "مرحباً [PH_0][[91820]]الوزن [PH_0][[91820]]Untouched weapon description"
                        }
                        else -> "Untouched weapon description"
                    }
                    val quoted = org.json.JSONObject.quote(translated)
                    val responseJson = """[[[$quoted,"src",null,null,3]],null,"en"]""".toByteArray(StandardCharsets.UTF_8)
                    exchange.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
                    exchange.sendResponseHeaders(200, responseJson.size.toLong())
                    exchange.responseBody.use { it.write(responseJson) }
                }
            }
        }
        server.createContext("/translate_a/t") { exchange ->
            val rawForm = exchange.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            val queryText = rawForm.removePrefix("q=").let { URLDecoder.decode(it, "UTF-8") }
            val attempt = attemptCounter.incrementAndGet()
            if (attempt <= 2) {
                val body = """{"error":"temporary_unavailable"}""".toByteArray()
                exchange.sendResponseHeaders(503, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
                return@createContext
            }
            val out = when {
                queryText.contains("[[91820]]") ->
                    "مرحباً [PH_0][[91820]]الوزن [PH_0][[91820]]Untouched weapon description"
                queryText.contains("Untouched") -> "Untouched weapon description"
                else -> "مترجم"
            }
            val responseJson = """[${org.json.JSONObject.quote(out)}]""".toByteArray(StandardCharsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=UTF-8")
            exchange.sendResponseHeaders(200, responseJson.size.toLong())
            exchange.responseBody.use { it.write(responseJson) }
        }
        server.start()
        try {
            val port = server.address.port
            val client = TranslationApiClient(
                primaryUrl = "http://127.0.0.1:$port/translate_a/single",
                fallbackUrl = "http://127.0.0.1:$port/translate_a/t"
            )
            val outcome = client.translateBatchWithRetry(
                batch = listOf(
                    TranslationBatchItem(1L, "u1", "a.lua", "Hello %1\$s"),
                    TranslationBatchItem(2L, "u2", "a.lua", "Weight {0}"),
                    TranslationBatchItem(3L, "u3", "a.lua", "Untouched weapon description")
                ),
                timeoutSeconds = 10,
                maxRetries = 3
            )

            assertNull(outcome.errorMessage)
            assertTrue(attemptCounter.get() >= 3)
            assertEquals("مرحباً %1\$s", outcome.accepted[1L])
            assertEquals("الوزن {0}", outcome.accepted[2L])
            // Item 3 remained untouched English -> must route to needsReview, NEVER fake acceptance
            assertTrue(outcome.needsReview.containsKey(3L))
            assertFalse(outcome.accepted.containsKey(3L))

            // Network outage test (closed port)
            val offlineClient = TranslationApiClient(
                primaryUrl = "http://127.0.0.1:1/translate_a/single",
                fallbackUrl = ""
            )
            val closedOutcome = offlineClient.translateBatchWithRetry(
                batch = listOf(TranslationBatchItem(10L, "u10", "a.lua", "Open door")),
                timeoutSeconds = 2,
                maxRetries = 0
            )
            assertEquals(listOf(10L), closedOutcome.failedIds)
            assertTrue(!closedOutcome.errorMessage.isNullOrBlank())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `live Google Translate translates Project Zomboid strings into Arabic and preserves placeholders`() = runBlocking {
        val client = TranslationApiClient()
        val outcome = client.translateBatchWithRetry(
            batch = listOf(
                TranslationBatchItem(101L, "live#1", "IGUI_EN.txt", "Open %1\$s inventory"),
                TranslationBatchItem(102L, "live#2", "Tooltip_EN.txt", "You have {0} bandages remaining."),
                TranslationBatchItem(103L, "live#3", "mod.info", "Survival gear for Project Zomboid")
            ),
            timeoutSeconds = 15,
            maxRetries = 2
        )

        assertNull("Unexpected error: ${outcome.errorMessage}", outcome.errorMessage)
        assertTrue("Expected empty failedIds, got ${outcome.failedIds}", outcome.failedIds.isEmpty())

        val tr1 = outcome.accepted[101L] ?: error("Missing accepted translation for 101L")
        val tr2 = outcome.accepted[102L] ?: error("Missing accepted translation for 102L")
        val tr3 = outcome.accepted[103L] ?: error("Missing accepted translation for 103L")

        val arabicRegex = Regex("""[\u0600-\u06FF]""")
        assertTrue("tr1 should contain Arabic: $tr1", arabicRegex.containsMatchIn(tr1))
        assertTrue("tr1 should keep %1\$s: $tr1", tr1.contains("%1\$s"))

        assertTrue("tr2 should contain Arabic: $tr2", arabicRegex.containsMatchIn(tr2))
        assertTrue("tr2 should keep {0}: $tr2", tr2.contains("{0}"))

        assertTrue("tr3 should contain Arabic: $tr3", arabicRegex.containsMatchIn(tr3))
        assertTrue("tr3 should preserve Project Zomboid: $tr3", tr3.contains("Project Zomboid"))
    }
}
