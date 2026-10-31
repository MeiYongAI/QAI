package io.github.meiyongai.qai.data.settings

import org.junit.Assert.*
import org.junit.Test

class CustomEndpointsConfigTest {
    @Test fun modelCatalogCanBeRequestedBeforeChoosingAChatModel() {
        val profile = CustomEndpointProfile("a", "接口 A", "https://a.example/v1", ApiKeyConfig(listOf("a-test-key")))
        assertThrows(IllegalArgumentException::class.java) { profile.endpoint() }
        val catalog = profile.endpoint("models")
        assertEquals("https://a.example/v1", catalog.baseUrl)
        assertEquals("a-test-key", catalog.apiKey)
        assertEquals("", profile.model)
    }

    @Test fun anUnconfiguredInterfaceNeverBorrowsAnotherInterfacesKeys() {
        val config = profiles().change("b") { it.copy(apiKeys = ApiKeyConfig()) }
        assertEquals("b", config.selectedId)
        assertThrows(IllegalArgumentException::class.java) { config.profile()!!.endpoint() }
        assertEquals("a-second-test-key", config.profile("a")!!.endpoint().apiKey)
    }

    @Test fun delayedCacheFromAnOldAddressIsDiscarded() {
        val original = profiles().profile("a")!!
        val edited = original.edit(original.name, "https://new-a.example/v1")
        assertEquals(edited, edited.cacheModels(listOf("old-address-model"), original.baseUrl))
        assertEquals(listOf("new-model"), edited.cacheModels(listOf("new-model"), "https://new-a.example/v1/").cachedModels)
    }

    private fun profiles(): CustomEndpointsConfig = CustomEndpointsConfig()
        .add("接口 A", "https://a.example/v1", "a")
        .change("a") { it.copy(apiKeys = ApiKeyConfig(listOf("a-first-test-key", "a-second-test-key"), 1),
            model = "model-a", cachedModels = listOf("model-a")) }
        .add("接口 B", "https://b.example/api", "b")
        .change("b") { it.copy(apiKeys = ApiKeyConfig(listOf("b-test-key")), model = "model-b", cachedModels = listOf("model-b")) }

    @Test fun addedInterfaceIsSelectedAndItsConfigurationIsIndependent() {
        val config = profiles()
        assertEquals("b", config.selectedId)
        val a = config.profile("a")!!.endpoint()
        val b = config.profile()!!.endpoint()
        assertEquals("https://a.example/v1", a.baseUrl)
        assertEquals("model-a", a.model)
        assertEquals(listOf("a-second-test-key", "a-first-test-key"), a.apiKeys)
        assertEquals("https://b.example/api", b.baseUrl)
        assertEquals("model-b", b.model)
        assertEquals(listOf("b-test-key"), b.apiKeys)
        assertEquals(listOf("model-a"), config.profile("a")!!.cachedModels)
        assertEquals(listOf("model-b"), config.profile("b")!!.cachedModels)
    }

    @Test fun switchingAndEditingCannotChangeAnExistingRequestSnapshot() {
        val original = profiles().select("a")
        val request = original.profile()!!.endpoint()
        val changed = original.select("b").change("a") { it.copy(model = "new-model-a", apiKeys = ApiKeyConfig(listOf("new-a-test-key"))) }
        assertEquals("b", changed.selectedId)
        assertEquals("model-a", request.model)
        assertEquals(listOf("a-second-test-key", "a-first-test-key"), request.apiKeys)
        assertEquals("new-model-a", changed.profile("a")!!.model)
        assertEquals("model-b", changed.profile()!!.model)
    }

    @Test fun delayedModelResultsAddressTheOriginalInterfaceById() {
        val config = profiles().select("b").change("a") { it.copy(cachedModels = listOf("fetched-model-a")) }
        assertEquals("b", config.selectedId)
        assertEquals(listOf("fetched-model-a"), config.profile("a")!!.cachedModels)
        assertEquals(listOf("model-b"), config.profile("b")!!.cachedModels)
        assertThrows(IllegalArgumentException::class.java) { config.remove("a").change("a") { it.copy(model = "wrong") } }
    }

    @Test fun renamingKeepsCredentialsAndChangingAddressClearsOnlyThatCache() {
        val config = profiles()
        val renamed = config.change("a") { it.edit(" 新名称 ", "https://a.example/v1/") }
        assertEquals("新名称", renamed.profile("a")!!.name)
        assertEquals(listOf("model-a"), renamed.profile("a")!!.cachedModels)
        val moved = renamed.change("a") { it.edit("新名称", "https://new-a.example/v1/") }
        assertEquals("https://new-a.example/v1", moved.profile("a")!!.baseUrl)
        assertTrue(moved.profile("a")!!.cachedModels.isEmpty())
        assertEquals(config.profile("a")!!.apiKeys, moved.profile("a")!!.apiKeys)
        assertEquals("model-a", moved.profile("a")!!.model)
        assertEquals(config.profile("b"), moved.profile("b"))
    }

    @Test fun deletionPreservesOtherSelectionAndLastDeletionStaysEmptyAfterReload() {
        val config = profiles()
        assertEquals("b", config.remove("a").selectedId)
        val removedCurrent = config.remove("b")
        assertEquals("a", removedCurrent.selectedId)
        val empty = removedCurrent.remove("a")
        assertNull(empty.selectedId)
        assertNull(empty.profile())
        assertEquals(CustomEndpointsConfig(), CustomEndpointsConfig.decode(empty.encode()))
        assertThrows(IllegalArgumentException::class.java) { empty.profile("b") }
    }

    @Test fun serializationKeepsEveryProfileAndItsSelection() {
        val config = profiles().select("a")
        assertEquals(config, CustomEndpointsConfig.decode(config.encode()))
    }

    @Test fun legacySingleInterfaceRetainsKeysModelAndCache() {
        val keys = ApiKeyConfig(listOf("legacy-first-test-key", "legacy-second-test-key"), 1)
        val migrated = CustomEndpointsConfig.fromLegacy(" https://legacy.example/v1 ", keys, " legacy-model ", listOf("cached-model"))
        val profile = migrated.profile()!!
        assertEquals(1, migrated.items.size)
        assertEquals("https://legacy.example/v1", profile.baseUrl)
        assertEquals(keys, profile.apiKeys)
        assertEquals("legacy-model", profile.model)
        assertEquals(listOf("cached-model"), profile.cachedModels)
        assertEquals(migrated, CustomEndpointsConfig.decode(migrated.encode()))
        assertEquals(CustomEndpointsConfig(), CustomEndpointsConfig.fromLegacy("", ApiKeyConfig(), "", emptyList()))
    }

    @Test fun partiallyConfiguredLegacyInterfaceRemainsEditable() {
        val keys = ApiKeyConfig(listOf("legacy-test-key"))
        val config = CustomEndpointsConfig.fromLegacy("", keys, "", emptyList())
        assertEquals(keys, config.profile()!!.apiKeys)
        assertThrows(IllegalArgumentException::class.java) { config.profile()!!.endpoint() }
        val repaired = config.change(config.selectedId!!) { it.edit("已配置", "https://legacy.example/v1").copy(model = "model") }
        assertEquals("legacy-test-key", repaired.profile()!!.endpoint().apiKey)
    }

    @Test fun invalidInputsAndDamagedSavedConfigurationAreReported() {
        assertThrows(IllegalArgumentException::class.java) { CustomEndpointsConfig().add(" ", "https://example.com/v1") }
        for (url in listOf("", "not-a-url", "file:///tmp/api")) {
            assertThrows(IllegalArgumentException::class.java) { CustomEndpointsConfig().add("接口", url) }
        }
        val config = profiles()
        assertThrows(IllegalArgumentException::class.java) { config.select("missing") }
        assertThrows(IllegalArgumentException::class.java) { config.add("重复标识", "https://example.com", "a") }
        assertThrows(IllegalArgumentException::class.java) { config.change("a") { it.copy(id = "b") } }
        assertThrows(IllegalArgumentException::class.java) { CustomEndpointsConfig(config.items, "missing") }
        for (raw in listOf("not json", "{}", """{"items":[],"selectedId":"missing"}""", """{"items":[],"selectedId":123}""")) {
            assertThrows(Exception::class.java) { CustomEndpointsConfig.decode(raw) }
        }
    }
}
