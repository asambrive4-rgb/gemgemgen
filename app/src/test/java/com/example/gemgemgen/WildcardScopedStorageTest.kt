// 역할: Scoped Storage 기반 와일드카드 폴더 후보 우선순위, 선택 정책 및 파일명 검증 로직을 검증합니다.
package com.example.gemgemgen

import com.example.gemgemgen.wildcard.android.resolveScopedWildcardFolders
import com.example.gemgemgen.wildcard.android.selectWildcardFolder
import com.example.gemgemgen.wildcard.android.validateWildcardFileName
import com.example.gemgemgen.wildcard.domain.WildcardFileException
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WildcardScopedStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolveScopedWildcardFolders_ordersDocumentsThenExternalFilesThenInternal() {
        val extDocs = tempFolder.newFolder("ext_docs")
        val extFiles = tempFolder.newFolder("ext_files")
        val internalFiles = tempFolder.newFolder("internal_files")

        val candidates = resolveScopedWildcardFolders(
            externalDocumentsDir = extDocs,
            externalFilesDir = extFiles,
            internalFilesDir = internalFiles
        )

        assertEquals(
            listOf(
                File(extDocs, "wildcard"),
                File(extFiles, "wildcard"),
                File(internalFiles, "wildcard")
            ),
            candidates
        )
    }

    @Test
    fun resolveScopedWildcardFolders_fallsBackToInternalWhenExternalDirsAreNull() {
        val internalFiles = tempFolder.newFolder("internal_only")

        val candidates = resolveScopedWildcardFolders(
            externalDocumentsDir = null,
            externalFilesDir = null,
            internalFilesDir = internalFiles
        )

        assertEquals(listOf(File(internalFiles, "wildcard")), candidates)
    }

    @Test
    fun resolveScopedWildcardFolders_deduplicatesIdenticalDirectories() {
        val sharedDir = tempFolder.newFolder("shared")

        val candidates = resolveScopedWildcardFolders(
            externalDocumentsDir = sharedDir,
            externalFilesDir = sharedDir,
            internalFilesDir = sharedDir
        )

        assertEquals(listOf(File(sharedDir, "wildcard")), candidates)
    }

    @Test
    fun selectWildcardFolder_prefersDirectoryContainingTxtFile() {
        val emptyDir = tempFolder.newFolder("empty_wildcard")
        val populatedDir = tempFolder.newFolder("populated_wildcard")
        File(populatedDir, "style.txt").writeText("cinematic")
        val missingDir = File(tempFolder.root, "missing_wildcard")

        val selected = selectWildcardFolder(listOf(emptyDir, populatedDir, missingDir))

        assertEquals(populatedDir, selected)
    }

    @Test
    fun selectWildcardFolder_prefersFirstExistingDirectoryWhenNoTxtFilesExist() {
        val missingDir = File(tempFolder.root, "missing_wildcard")
        val existingEmptyDir = tempFolder.newFolder("existing_empty")

        val selected = selectWildcardFolder(listOf(missingDir, existingEmptyDir))

        assertEquals(existingEmptyDir, selected)
    }

    @Test
    fun selectWildcardFolder_returnsFirstCandidateWhenNoneExist() {
        val firstMissing = File(tempFolder.root, "first_missing")
        val secondMissing = File(tempFolder.root, "second_missing")

        val selected = selectWildcardFolder(listOf(firstMissing, secondMissing))

        assertEquals(firstMissing, selected)
    }

    @Test
    fun validateWildcardFileName_rejectsUnsafeNames() {
        listOf("", "   ", ".", "..", "a/b.txt", "a\\b.txt").forEach { invalid ->
            assertThrows(WildcardFileException::class.java) {
                validateWildcardFileName(invalid)
            }
        }
    }
}
