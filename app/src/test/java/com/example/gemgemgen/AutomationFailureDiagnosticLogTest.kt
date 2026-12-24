// 역할: 자동화 실패 진단 로그의 프롬프트·이메일 비식별화 규칙, 플래그 포맷, JSONL 순환 저장소 상한 유지 및 손상 라인 복원 동작을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.automation.domain.AutomationFailureLogEntry
import com.example.gemgemgen.automation.domain.AutomationFailureLogFileStore
import com.example.gemgemgen.automation.domain.AutomationFailureLogSanitizer
import com.example.gemgemgen.automation.domain.AutomationFailureNodeSummary
import com.example.gemgemgen.automation.domain.AutomationFailureWindowSummary
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutomationFailureDiagnosticLogTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("gemgemgen_failure_log_test_").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun sanitizer_redactsEditablePromptTextAndDistinguishesEmptyAndHint() {
        assertEquals("<empty>", AutomationFailureLogSanitizer.sanitizeEditableText(null, "물어보기"))
        assertEquals("<empty>", AutomationFailureLogSanitizer.sanitizeEditableText("   ", "물어보기"))
        assertEquals("<equals_hint>", AutomationFailureLogSanitizer.sanitizeEditableText("물어보기", "물어보기"))

        val secretPrompt = "민감한 실제 운영 프롬프트 내용 1234567890"
        val redacted = AutomationFailureLogSanitizer.sanitizeEditableText(secretPrompt, "물어보기")
        assertEquals("<editable len=${secretPrompt.length}>", redacted)
        assertFalse(redacted.contains("민감한"))
    }

    @Test
    fun sanitizer_masksEmailsCollapsesWhitespaceAndTruncatesLongText() {
        assertNull(AutomationFailureLogSanitizer.sanitizeText(null))
        assertNull(AutomationFailureLogSanitizer.sanitizeText("  \n\t  "))

        val raw = "계정   joajoajoa31@gmail.com\n보조 ab@example.co.kr 확인"
        val masked = AutomationFailureLogSanitizer.sanitizeText(raw)
        assertEquals("계정 jo***@gmail.com 보조 a***@example.co.kr 확인", masked)

        val longText = "가".repeat(100)
        val truncated = AutomationFailureLogSanitizer.sanitizeText(longText, maxLength = 20)
        assertEquals("가".repeat(20) + "…", truncated)
    }

    @Test
    fun sanitizer_formatsNodeFlagsCompactly() {
        val allFlags = AutomationFailureLogSanitizer.formatFlags(
            clickable = true,
            editable = true,
            focused = true,
            enabled = false,
            scrollable = true,
            checkable = true
        )
        assertEquals("CLK,EDT,FOC,DIS,SCR,CHK", allFlags)

        val defaultEnabledOnly = AutomationFailureLogSanitizer.formatFlags(
            clickable = false,
            editable = false,
            focused = false,
            enabled = true,
            scrollable = false,
            checkable = false
        )
        assertEquals("", defaultEnabledOnly)
    }

    @Test
    fun fileStore_appendsAndCapsAtMaxEntriesAsRingBuffer() {
        val file = File(tempDir, AutomationFailureLogFileStore.LOG_FILE_NAME)
        val store = AutomationFailureLogFileStore(file = file, maxEntries = 3)

        for (i in 1..5) {
            store.append(
                AutomationFailureLogEntry(
                    timestampIso = "2026-12-24T23:5$i:00+09:00",
                    category = "PROMPT_GEMINI",
                    step = "[Subsequent] 테스트 단계 $i",
                    message = "실패 메시지 $i",
                    deviceModel = "SM-S731N",
                    androidRelease = "17",
                    appVersions = mapOf("bard" to "1.0.411", "gsa" to "17.84.16", "gemgemgen" to "1.0"),
                    activePackage = "com.google.android.googlequicksearchbox",
                    windows = listOf(
                        AutomationFailureWindowSummary(
                            pkg = "com.google.android.googlequicksearchbox",
                            nodeCount = 12,
                            nodes = listOf(
                                AutomationFailureNodeSummary(
                                    cls = "EditText",
                                    id = "com.google.android.googlequicksearchbox:id/assistant_robin_chat_input_text",
                                    text = "<editable len=42>",
                                    desc = "프롬프트 입력",
                                    flags = "CLK,EDT,FOC",
                                    bounds = "[0,1800][1080,1950]"
                                )
                            )
                        )
                    )
                )
            )
        }

        val entries = store.readAll()
        assertEquals(3, entries.size)
        assertEquals(listOf("실패 메시지 3", "실패 메시지 4", "실패 메시지 5"), entries.map { it.message })

        val last = entries.last()
        assertEquals("17.84.16", last.appVersions["gsa"])
        assertEquals(1, last.windows.size)
        assertEquals("EditText", last.windows.first().nodes.first().cls)
        assertEquals("CLK,EDT,FOC", last.windows.first().nodes.first().flags)
    }

    @Test
    fun fileStore_skipsCorruptedJsonLinesGracefully() {
        val file = File(tempDir, AutomationFailureLogFileStore.LOG_FILE_NAME)
        val store = AutomationFailureLogFileStore(file = file, maxEntries = 5)

        val validEntry = AutomationFailureLogEntry(
            timestampIso = "2026-12-24T23:55:00+09:00",
            category = "ACCOUNT_SWITCH",
            step = "GeminiAccountSwitch",
            message = "Google 계정 목록을 펼치지 못했습니다."
        )
        store.append(validEntry)
        file.appendText("{corrupted-json-line\n", Charsets.UTF_8)
        file.appendText("not json at all\n", Charsets.UTF_8)

        val recovered = store.readAll()
        assertEquals(1, recovered.size)
        assertEquals(validEntry.message, recovered.first().message)

        val secondEntry = validEntry.copy(message = "후속 정상 로그")
        store.append(secondEntry)
        val afterAppend = store.readAll()
        assertEquals(2, afterAppend.size)
        assertEquals(listOf(validEntry.message, secondEntry.message), afterAppend.map { it.message })
    }
}
