// 역할: PC Gemini 계정 입력 유효성, JSON 백업 내보내기·가져오기 파싱 오류 방어 및 병합/교체 규칙을 검증합니다.
package com.example.gemgemgen.pcsender

import com.example.gemgemgen.pcsender.domain.AccountImportMode
import com.example.gemgemgen.pcsender.domain.AccountImportParseResult
import com.example.gemgemgen.pcsender.domain.PcGeminiAccount
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountGroup
import com.example.gemgemgen.pcsender.domain.PcGeminiAccountPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcGeminiAccountPolicyTest {
    @Test
    fun validateInput_checksBlankFormatAndCaseInsensitiveDuplicates() {
        val existing = listOf(
            PcGeminiAccount(id = "acc_1", alias = "본계정", email = "MainUser@gmail.com")
        )

        assertNotNull(PcGeminiAccountPolicy.validateInput("   ", "   ", existing))
        assertNotNull(PcGeminiAccountPolicy.validateInput("별칭", "invalid-email", existing))
        assertNotNull(PcGeminiAccountPolicy.validateInput("중복", "mainuser@gmail.com", existing))

        assertNull(PcGeminiAccountPolicy.validateInput("수정본", "MAINUSER@gmail.com", existing, editingAccountId = "acc_1"))
        assertNull(PcGeminiAccountPolicy.validateInput("별칭만", "", existing))
        assertNull(PcGeminiAccountPolicy.validateInput("", "sub@gmail.com", existing))
    }

    @Test
    fun exportAndImport_roundTripsAndAppliesMergeOrReplace() {
        val initial = listOf(
            PcGeminiAccount(
                id = "acc_1",
                alias = "본계정",
                email = "main@gmail.com",
                group = PcGeminiAccountGroup.MAIN,
                isExhausted = false,
                sortOrder = 0,
                createdAtMs = 100L
            ),
            PcGeminiAccount(
                id = "acc_2",
                alias = "보조1",
                email = "sub1@gmail.com",
                group = PcGeminiAccountGroup.SUB,
                isExhausted = true,
                sortOrder = 1,
                createdAtMs = 200L
            )
        )

        val exported = PcGeminiAccountPolicy.encodeBackupJson(initial, exportedAtMs = 999L)
        val parsed = PcGeminiAccountPolicy.parseImportJson("\uFEFF$exported")
        assertTrue(parsed is AccountImportParseResult.Success)
        val importedList = (parsed as AccountImportParseResult.Success).accounts
        assertEquals(2, importedList.size)
        assertEquals("main@gmail.com", importedList[0].email)
        assertEquals(PcGeminiAccountGroup.SUB, importedList[1].group)
        assertTrue(importedList[1].isExhausted)

        val incomingForMerge = listOf(
            PcGeminiAccount(
                id = "other_id",
                alias = "본계정(갱신)",
                email = "MAIN@gmail.com",
                group = PcGeminiAccountGroup.MAIN,
                isExhausted = true
            ),
            PcGeminiAccount(
                id = "",
                alias = "신규계정",
                email = "newbie@gmail.com",
                group = PcGeminiAccountGroup.SUB,
                isExhausted = false
            )
        )
        var seq = 0
        val merged = PcGeminiAccountPolicy.applyImport(
            existing = initial,
            imported = incomingForMerge,
            mode = AccountImportMode.MERGE,
            nowMs = 500L,
            idGenerator = { "id_${++seq}" }
        )
        assertEquals(1, merged.updatedCount)
        assertEquals(1, merged.addedCount)
        assertEquals(3, merged.totalCount)
        assertEquals("acc_1", merged.accounts[0].id)
        assertEquals("본계정(갱신)", merged.accounts[0].alias)
        assertTrue(merged.accounts[0].isExhausted)
        assertEquals("acc_id_1", merged.accounts[2].id)
        assertEquals(2, merged.accounts[2].sortOrder)

        val replaced = PcGeminiAccountPolicy.applyImport(
            existing = initial,
            imported = incomingForMerge,
            mode = AccountImportMode.REPLACE,
            nowMs = 600L,
            idGenerator = { "rep_${++seq}" }
        )
        assertEquals(2, replaced.totalCount)
        assertEquals("other_id", replaced.accounts[0].id)
        assertFalse(replaced.accounts.any { it.email == "sub1@gmail.com" })
    }

    @Test
    fun parseImportJson_rejectsCorruptedOrInvalidPayloads() {
        assertTrue(PcGeminiAccountPolicy.parseImportJson("") is AccountImportParseResult.Failure)
        assertTrue(PcGeminiAccountPolicy.parseImportJson("{ broken json") is AccountImportParseResult.Failure)
        assertTrue(PcGeminiAccountPolicy.parseImportJson("""{"version":1}""") is AccountImportParseResult.Failure)
        assertTrue(PcGeminiAccountPolicy.parseImportJson("""{"accounts":[]}""") is AccountImportParseResult.Failure)
        assertTrue(
            PcGeminiAccountPolicy.parseImportJson(
                """{"accounts":[{"alias":"A","email":"a@gmail.com","group":"UNKNOWN"}]}"""
            ) is AccountImportParseResult.Failure
        )
        assertTrue(
            PcGeminiAccountPolicy.parseImportJson(
                """{"accounts":[{"alias":"A","email":"not-email"}]}"""
            ) is AccountImportParseResult.Failure
        )
        assertTrue(
            PcGeminiAccountPolicy.parseImportJson(
                """{"accounts":[{"alias":"A","email":"dup@gmail.com"},{"alias":"B","email":"DUP@gmail.com"}]}"""
            ) is AccountImportParseResult.Failure
        )
    }
}
