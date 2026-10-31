package io.github.meiyongai.qai.data.settings

import org.junit.Assert.*
import org.junit.Test

class ApiKeyConfigTest {
    @Test fun requestOrderStartsFromSelectionAndWrapsWithoutDuplicates() {
        val config = ApiKeyConfig(listOf("first-test-key", "second-test-key", "third-test-key"), 1)
        assertEquals(listOf("second-test-key", "third-test-key", "first-test-key"), config.requestKeys)
        assertEquals(1, config.selectedIndex)
        assertTrue(ApiKeyConfig().requestKeys.isEmpty())
    }

    @Test fun legacySingleKeyIsPreservedWhenNoListWasSaved() {
        assertEquals(ApiKeyConfig(listOf("legacy-test-key")), ApiKeyConfig.decode(null, " legacy-test-key "))
        assertEquals(ApiKeyConfig(), ApiKeyConfig.decode(null, "  "))
    }

    @Test fun savedListRoundTripKeepsOrderAndCurrentSelection() {
        val config = ApiKeyConfig(listOf("first-test-key", "second-test-key"), 1)
        val restored = ApiKeyConfig.decode(config.encode(), "legacy-test-key")
        assertEquals(config, restored)
        assertEquals("second-test-key", restored.activeKey)
    }

    @Test fun savedEmptyListDoesNotRestoreDeletedLegacyKey() {
        val restored = ApiKeyConfig.decode(ApiKeyConfig().encode(), "legacy-test-key")
        assertTrue(restored.keys.isEmpty())
        assertEquals(-1, restored.selectedIndex)
        assertEquals("", restored.activeKey)
    }

    @Test fun firstAddedKeyIsSelectedAndLaterAdditionsKeepCurrentSelection() {
        val first = ApiKeyConfig().add(" first-test-key ")
        assertEquals("first-test-key", first.activeKey)
        val second = first.add("second-test-key").select(1)
        val third = second.add("third-test-key")
        assertEquals(listOf("first-test-key", "second-test-key", "third-test-key"), third.keys)
        assertEquals("second-test-key", third.activeKey)
    }

    @Test fun editingKeepsTheSelectedItemAndRejectsDuplicateKeys() {
        val selected = ApiKeyConfig(listOf("first-test-key", "second-test-key"), 1)
        val updated = selected.update(0, "changed-test-key").update(1, " selected-test-key ")
        assertEquals(1, updated.selectedIndex)
        assertEquals("selected-test-key", updated.activeKey)
        assertThrows(IllegalArgumentException::class.java) { updated.add("changed-test-key") }
        assertThrows(IllegalArgumentException::class.java) { updated.update(0, "selected-test-key") }
        assertEquals(updated, updated.update(1, "selected-test-key"))
    }

    @Test fun deletingOtherKeysPreservesSelectionAndDeletingCurrentChoosesFirstRemaining() {
        val original = ApiKeyConfig(listOf("first-test-key", "second-test-key", "third-test-key"), 1)
        assertEquals("second-test-key", original.remove(0).activeKey)
        assertEquals("second-test-key", original.remove(2).activeKey)
        val removedCurrent = original.remove(1)
        assertEquals("first-test-key", removedCurrent.activeKey)
        val last = removedCurrent.remove(0)
        assertEquals("third-test-key", last.activeKey)
        assertEquals(ApiKeyConfig(), last.remove(0))
    }

    @Test fun inputMustContainOneCompleteNonEmptyKey() {
        for (value in listOf("", " ", "first,second", "first second", "first\nsecond", "first\tsecond", "first\u0000second")) {
            assertThrows(IllegalArgumentException::class.java) { ApiKeyConfig().add(value) }
            assertThrows(IllegalArgumentException::class.java) { ApiKeyConfig(listOf("old-test-key")).update(0, value) }
        }
        assertThrows(IllegalArgumentException::class.java) { ApiKeyConfig().select(0) }
        assertThrows(IllegalArgumentException::class.java) { ApiKeyConfig(listOf("first-test-key")).remove(-1) }
        assertThrows(IllegalArgumentException::class.java) { ApiKeyConfig(listOf("first-test-key")).update(1, "new-test-key") }
    }

    @Test fun invalidSavedListsAreReportedWithoutRestoringLegacyCredentials() {
        val invalid = listOf(
            "not json",
            "{}",
            """{"keys":["first-test-key"],"selected":1}""",
            """{"keys":[],"selected":0}""",
            """{"keys":["first-test-key"],"selected":"0"}""",
            """{"keys":[123],"selected":0}""",
            """{"keys":[""],"selected":0}""",
            """{"keys":["first-test-key","first-test-key"],"selected":0}"""
        )
        for (raw in invalid) assertThrows(Exception::class.java) { ApiKeyConfig.decode(raw, "legacy-test-key") }
    }

    @Test fun configurationDescriptionDoesNotExposeKeys() {
        val description = ApiKeyConfig(listOf("first-test-key", "second-test-key"), 1).toString()
        assertFalse(description.contains("first-test-key"))
        assertFalse(description.contains("second-test-key"))
        assertTrue(description.contains("count=2"))
    }
}
