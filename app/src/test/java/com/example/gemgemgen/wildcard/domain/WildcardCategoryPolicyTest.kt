// 역할: 와일드카드 카테고리 기본 매핑(태블릿 45개 파일), 필터링, 추가·이름 변경·순서 변경·삭제 및 파일 동기화 정책을 검증하는 단위 테스트입니다.
package com.example.gemgemgen.wildcard.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WildcardCategoryPolicyTest {

    @Test
    fun `기본 카테고리 상태는 비키니와 의상이 통합된 6개 카테고리와 45개 파일 매핑을 포함한다`() {
        val state = WildcardCategoryDefaults.initialState()

        assertEquals(
            listOf("null·핵심", "인물·분류", "의상", "헤어", "장소·표정", "기타"),
            state.categories
        )
        assertEquals(45, state.fileCategories.size)
        assertEquals("의상", state.fileCategories["비키니.txt"])
        assertEquals("의상", state.fileCategories["투명 끈 비키니.txt"])
        assertEquals("의상", state.fileCategories["all.txt"])
        assertEquals("의상", state.fileCategories["bottom.txt"])
        assertEquals("의상", state.fileCategories["qqq.txt"])
        assertEquals("null·핵심", state.fileCategories["ooo.txt"])
        assertTrue(state.fileCategories.values.all { it in state.categories })
    }

    @Test
    fun `필터링은 전체, 카테고리, 미분류를 정확히 구분한다`() {
        val state = WildcardCategoryDefaults.initialState()
        val files = listOf(
            WildcardTextFile("1", "전체.txt"),
            WildcardTextFile("2", "비키니.txt"),
            WildcardTextFile("3", "새파일.txt")
        )

        assertEquals(
            listOf("전체.txt", "비키니.txt", "새파일.txt"),
            WildcardCategoryPolicy.filterFiles(files, state, WildcardCategoryDefaults.FILTER_ALL).map { it.fileName }
        )
        assertEquals(
            listOf("비키니.txt"),
            WildcardCategoryPolicy.filterFiles(files, state, "의상").map { it.fileName }
        )
        assertEquals(
            listOf("새파일.txt"),
            WildcardCategoryPolicy.filterFiles(files, state, WildcardCategoryDefaults.FILTER_UNCATEGORIZED).map { it.fileName }
        )
    }

    @Test
    fun `예약어와 중복 카테고리 추가는 무시한다`() {
        val state = WildcardCategoryState(categories = listOf("의상"))

        assertEquals(state, WildcardCategoryPolicy.addCategory(state, "전체"))
        assertEquals(state, WildcardCategoryPolicy.addCategory(state, "미분류"))
        assertEquals(state, WildcardCategoryPolicy.addCategory(state, "  "))
        assertEquals(state, WildcardCategoryPolicy.addCategory(state, "의상"))
        assertEquals(
            listOf("의상", "배경"),
            WildcardCategoryPolicy.addCategory(state, " 배경 ").categories
        )
    }

    @Test
    fun `카테고리 이름 변경은 소속 파일 매핑을 함께 갱신한다`() {
        val state = WildcardCategoryState(
            categories = listOf("의상", "헤어"),
            fileCategories = mapOf("여성의상.txt" to "의상", "전체헤어.txt" to "헤어")
        )

        val renamed = WildcardCategoryPolicy.renameCategory(state, "의상", "착장")

        assertEquals(listOf("착장", "헤어"), renamed.categories)
        assertEquals("착장", renamed.fileCategories["여성의상.txt"])
        assertEquals("헤어", renamed.fileCategories["전체헤어.txt"])
    }

    @Test
    fun `카테고리 삭제 시 소속 파일은 미분류로 안전 이동한다`() {
        val state = WildcardCategoryState(
            categories = listOf("의상", "헤어"),
            fileCategories = mapOf("여성의상.txt" to "의상", "전체헤어.txt" to "헤어")
        )

        val deleted = WildcardCategoryPolicy.deleteCategory(state, "의상")

        assertEquals(listOf("헤어"), deleted.categories)
        assertNull(WildcardCategoryPolicy.categoryOf(deleted, "여성의상.txt"))
        assertEquals("헤어", WildcardCategoryPolicy.categoryOf(deleted, "전체헤어.txt"))
    }

    @Test
    fun `카테고리 순서 이동은 경계 밖으로 벗어나지 않는다`() {
        val state = WildcardCategoryState(categories = listOf("A", "B", "C"))

        assertEquals(listOf("A", "B", "C"), WildcardCategoryPolicy.moveCategory(state, "A", -1).categories)
        assertEquals(listOf("B", "A", "C"), WildcardCategoryPolicy.moveCategory(state, "A", 1).categories)
        assertEquals(listOf("A", "C", "B"), WildcardCategoryPolicy.moveCategory(state, "C", -1).categories)
        assertEquals(listOf("A", "B", "C"), WildcardCategoryPolicy.moveCategory(state, "C", 1).categories)
    }

    @Test
    fun `파일 이름 변경과 삭제는 카테고리 매핑을 동기화한다`() {
        val state = WildcardCategoryState(
            categories = listOf("의상"),
            fileCategories = mapOf("old.txt" to "의상")
        )

        val renamed = WildcardCategoryPolicy.renameFile(state, "old.txt", "new.txt")
        assertNull(renamed.fileCategories["old.txt"])
        assertEquals("의상", renamed.fileCategories["new.txt"])

        val removed = WildcardCategoryPolicy.removeFile(renamed, "new.txt")
        assertTrue(removed.fileCategories.isEmpty())
    }
}
