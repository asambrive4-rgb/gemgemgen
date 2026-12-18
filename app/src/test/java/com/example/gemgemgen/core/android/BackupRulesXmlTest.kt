// 역할: Android 자동 백업 규칙 XML(data_extraction_rules.xml, backup_rules.xml)에 프롬프트·설정 저장소가 빠짐없이 포함되고 기기 키체인 암호화·쿠키·기기 종속 저장소가 안전하게 제외되었는지 검증합니다.
package com.example.gemgemgen.core.android

import com.example.gemgemgen.analysis.android.AndroidAnalysisCustomDirectionRepository
import com.example.gemgemgen.analysis.android.AndroidEncryptedGrokAuthRepository
import com.example.gemgemgen.automation.android.AutomationSettingsStore
import com.example.gemgemgen.automation.android.DataStoreAnimationScaleBackupStore
import com.example.gemgemgen.automation.android.DataStoreLastRunSnapshotRepository
import com.example.gemgemgen.automation.android.DataStorePromptHistoryRepository
import com.example.gemgemgen.automation.android.FloatingBarPositionStore
import com.example.gemgemgen.automation.android.PromptExperimentStore
import com.example.gemgemgen.automation.android.PromptSnippetStore
import com.example.gemgemgen.core.credential.android.AndroidEncryptedGeminiApiKeyRepository
import com.example.gemgemgen.remote.android.RemoteAutomationStore
import com.example.gemgemgen.ui.theme.ThemePaletteStore
import com.example.gemgemgen.usage.android.DataStoreMultiGeminiUsageDataSource
import com.example.gemgemgen.usage.android.GeminiAccountCookieVault
import com.example.gemgemgen.wildcard.android.AndroidWildcardFolderRepository
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class BackupRulesXmlTest {

    private data class RuleEntry(
        val domain: String,
        val path: String
    )

    private val expectedIncludedDataStores = setOf(
        PromptSnippetStore.DATASTORE_NAME,
        PromptExperimentStore.DATASTORE_NAME,
        DataStorePromptHistoryRepository.DATASTORE_NAME,
        DataStoreLastRunSnapshotRepository.DATASTORE_NAME,
        AndroidAnalysisCustomDirectionRepository.DATASTORE_NAME,
        AutomationSettingsStore.DATASTORE_NAME,
        ThemePaletteStore.DATASTORE_NAME,
        FloatingBarPositionStore.DATASTORE_NAME,
        DataStoreMultiGeminiUsageDataSource.DATASTORE_NAME
    ).map { RuleEntry("file", "datastore/$it.preferences_pb") }.toSet()

    private val expectedExcludedDataStores = setOf(
        AndroidEncryptedGeminiApiKeyRepository.DATASTORE_NAME,
        AndroidEncryptedGrokAuthRepository.DATASTORE_NAME,
        GeminiAccountCookieVault.DATASTORE_NAME,
        RemoteAutomationStore.DATASTORE_NAME,
        DataStoreAnimationScaleBackupStore.DATASTORE_NAME,
        AndroidWildcardFolderRepository.DATASTORE_NAME
    ).map { RuleEntry("file", "datastore/$it.preferences_pb") }.toSet()

    private val expectedIncludedWildcardDirs = setOf(
        RuleEntry("file", "wildcard"),
        RuleEntry("external", "Documents/wildcard"),
        RuleEntry("external", "wildcard")
    )

    private val legacyCookieSharedPref = RuleEntry(
        domain = "sharedpref",
        path = "${GeminiAccountCookieVault.PREFS_NAME}.xml"
    )

    @Test
    fun dataExtractionRules_includesPromptStoresAndExcludesSensitiveDeviceBoundStores() {
        val doc = parseXml(resolveResXml("data_extraction_rules.xml"))
        for (sectionTag in listOf("cloud-backup", "device-transfer")) {
            val section = doc.getElementsByTagName(sectionTag).item(0) as? Element
                ?: error("Missing <$sectionTag> section in data_extraction_rules.xml")
            assertSectionRules(sectionTag, section)
        }
    }

    @Test
    fun backupRules_includesPromptStoresAndExcludesSensitiveDeviceBoundStores() {
        val doc = parseXml(resolveResXml("backup_rules.xml"))
        val root = doc.documentElement
        assertSectionRules("full-backup-content", root)
    }

    private fun assertSectionRules(sectionName: String, container: Element) {
        val includes = extractEntries(container, "include")
        val excludes = extractEntries(container, "exclude")

        for (entry in includes + excludes) {
            assertFalse("$sectionName: path must not start with '/': ${entry.path}", entry.path.startsWith("/"))
            assertFalse("$sectionName: path must not contain '..': ${entry.path}", entry.path.contains(".."))
        }

        for (required in expectedIncludedDataStores + expectedIncludedWildcardDirs) {
            assertTrue("$sectionName: missing <include> for $required", required in includes)
            assertFalse("$sectionName: must not <exclude> safe store $required", required in excludes)
        }

        for (forbidden in expectedExcludedDataStores + legacyCookieSharedPref) {
            assertFalse("$sectionName: sensitive/device-bound store must not be in <include>: $forbidden", forbidden in includes)
            assertTrue("$sectionName: missing explicit <exclude> for $forbidden", forbidden in excludes)
        }
    }

    private fun extractEntries(container: Element, tagName: String): Set<RuleEntry> {
        val nodes = container.getElementsByTagName(tagName)
        val result = LinkedHashSet<RuleEntry>()
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as Element
            result += RuleEntry(
                domain = element.getAttribute("domain"),
                path = element.getAttribute("path")
            )
        }
        return result
    }

    private fun parseXml(file: File) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)

    private fun resolveResXml(fileName: String): File {
        val candidates = listOf(
            File("src/main/res/xml/$fileName"),
            File("app/src/main/res/xml/$fileName")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $fileName from ${File(".").absolutePath}")
    }
}
