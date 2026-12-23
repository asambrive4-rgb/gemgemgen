// 역할: 와일드카드 내부 탭 카테고리 상태 모델, 태블릿 실측 기반 기본 매핑, 필터링 및 편집 정책을 정의합니다.
package com.example.gemgemgen.wildcard.domain

data class WildcardCategoryState(
    val categories: List<String> = emptyList(),
    val fileCategories: Map<String, String> = emptyMap()
)

object WildcardCategoryDefaults {
    const val FILTER_ALL = "전체"
    const val FILTER_UNCATEGORIZED = "미분류"

    val defaultCategories: List<String> = listOf(
        "null·핵심",
        "인물·분류",
        "의상",
        "헤어",
        "장소·표정",
        "기타"
    )

    val defaultFileCategories: Map<String, String> = buildMap {
        listOf(
            "전체.txt",
            "null.txt",
            "null신.txt",
            "null신코어.txt",
            "신규.txt",
            "ooo.txt",
            "성욕이넘쳐보이는.txt"
        ).forEach { put(it, "null·핵심") }

        listOf(
            "20대.txt",
            "30대.txt",
            "40대.txt",
            "배우.txt",
            "SM.txt",
            "JYP.txt",
            "YG.txt",
            "뉴진스.txt",
            "에스파.txt",
            "아이들.txt",
            "트와이스.txt",
            "일본av.txt",
            "할리우드.txt"
        ).forEach { put(it, "인물·분류") }

        listOf(
            "여성의상.txt",
            "상반신.txt",
            "하반신.txt",
            "qqq.txt",
            "술집의상.txt",
            "클럽의상.txt",
            "클럽배꼽의상.txt",
            "비키니.txt",
            "투명 끈 비키니.txt",
            "all.txt",
            "bottom.txt"
        ).forEach { put(it, "의상") }

        listOf(
            "여성헤어스타일.txt",
            "전체헤어.txt",
            "헤어모음.txt",
            "설윤헤어.txt",
            "원영헤어.txt",
            "이서헤어.txt"
        ).forEach { put(it, "헤어") }

        listOf(
            "장소.txt",
            "대학교거울장소.txt",
            "여성표정.txt",
            "메이크업.txt"
        ).forEach { put(it, "장소·표정") }

        listOf(
            "color.txt",
            "비율.txt",
            "그림체.txt",
            "굿.txt"
        ).forEach { put(it, "기타") }
    }

    fun initialState(): WildcardCategoryState = WildcardCategoryState(
        categories = defaultCategories,
        fileCategories = defaultFileCategories
    )
}

object WildcardCategoryPolicy {
    fun isReservedName(name: String): Boolean {
        val trimmed = name.trim()
        return trimmed.equals(WildcardCategoryDefaults.FILTER_ALL, ignoreCase = true) ||
            trimmed.equals(WildcardCategoryDefaults.FILTER_UNCATEGORIZED, ignoreCase = true)
    }

    fun categoryOf(state: WildcardCategoryState, fileName: String): String? {
        val mapped = state.fileCategories[fileName] ?: return null
        return mapped.takeIf { it in state.categories }
    }

    fun filterFiles(
        files: List<WildcardTextFile>,
        state: WildcardCategoryState,
        selectedFilter: String
    ): List<WildcardTextFile> = when (selectedFilter) {
        WildcardCategoryDefaults.FILTER_ALL -> files
        WildcardCategoryDefaults.FILTER_UNCATEGORIZED -> files.filter { categoryOf(state, it.fileName) == null }
        else -> {
            if (selectedFilter !in state.categories) files
            else files.filter { categoryOf(state, it.fileName) == selectedFilter }
        }
    }

    fun countFiles(
        files: List<WildcardTextFile>,
        state: WildcardCategoryState,
        filter: String
    ): Int = filterFiles(files, state, filter).size

    fun addCategory(state: WildcardCategoryState, rawName: String): WildcardCategoryState {
        val trimmed = rawName.trim()
        if (trimmed.isBlank() || isReservedName(trimmed)) return state
        if (state.categories.any { it.equals(trimmed, ignoreCase = true) }) return state
        return state.copy(categories = state.categories + trimmed)
    }

    fun renameCategory(
        state: WildcardCategoryState,
        oldName: String,
        newRawName: String
    ): WildcardCategoryState {
        val trimmed = newRawName.trim()
        if (trimmed.isBlank() || isReservedName(trimmed)) return state
        val index = state.categories.indexOf(oldName)
        if (index < 0) return state
        if (oldName == trimmed) return state
        if (state.categories.any { it != oldName && it.equals(trimmed, ignoreCase = true) }) return state

        val updatedCategories = state.categories.toMutableList().apply { set(index, trimmed) }
        val updatedMappings = state.fileCategories.mapValues { (_, category) ->
            if (category == oldName) trimmed else category
        }
        return WildcardCategoryState(
            categories = updatedCategories,
            fileCategories = updatedMappings
        )
    }

    fun deleteCategory(state: WildcardCategoryState, name: String): WildcardCategoryState {
        if (name !in state.categories) return state
        return WildcardCategoryState(
            categories = state.categories.filterNot { it == name },
            fileCategories = state.fileCategories.filterValues { it != name }
        )
    }

    fun moveCategory(state: WildcardCategoryState, name: String, delta: Int): WildcardCategoryState {
        val fromIndex = state.categories.indexOf(name)
        if (fromIndex < 0 || delta == 0) return state
        val toIndex = (fromIndex + delta).coerceIn(0, state.categories.lastIndex)
        if (fromIndex == toIndex) return state
        val updated = state.categories.toMutableList()
        val item = updated.removeAt(fromIndex)
        updated.add(toIndex, item)
        return state.copy(categories = updated)
    }

    fun assignFileCategory(
        state: WildcardCategoryState,
        fileName: String,
        categoryName: String?
    ): WildcardCategoryState {
        val normalized = categoryName?.trim()?.takeIf { it.isNotBlank() && it in state.categories }
        val updatedMappings = if (normalized == null) {
            state.fileCategories - fileName
        } else {
            state.fileCategories + (fileName to normalized)
        }
        return state.copy(fileCategories = updatedMappings)
    }

    fun renameFile(
        state: WildcardCategoryState,
        oldFileName: String,
        newFileName: String
    ): WildcardCategoryState {
        val category = state.fileCategories[oldFileName] ?: return state
        if (oldFileName == newFileName) return state
        return state.copy(
            fileCategories = (state.fileCategories - oldFileName) + (newFileName to category)
        )
    }

    fun removeFile(
        state: WildcardCategoryState,
        fileName: String
    ): WildcardCategoryState {
        if (fileName !in state.fileCategories) return state
        return state.copy(fileCategories = state.fileCategories - fileName)
    }
}
