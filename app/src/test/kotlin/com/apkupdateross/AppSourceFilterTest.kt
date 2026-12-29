package com.apkupdateross

import com.apkupdateross.data.ui.isAppSourceAllowed
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSourceFilterTest {

    @Test
    fun allowsAllSourcesWhenNoRulesConfigured() {
        assertTrue(isAppSourceAllowed("ru.yandex.searchplugin", "RuStore", emptyMap(), emptyMap()))
        assertTrue(isAppSourceAllowed("ru.yandex.searchplugin", "Play", emptyMap(), emptyMap()))
    }

    @Test
    fun blocksSpecificallyIgnoredSourcesForApp() {
        val ignored = mapOf("ru.yandex.searchplugin" to listOf("Play", "ApkPure"))
        assertTrue(isAppSourceAllowed("ru.yandex.searchplugin", "RuStore", ignored, emptyMap()))
        assertFalse(isAppSourceAllowed("ru.yandex.searchplugin", "Play", ignored, emptyMap()))
        assertFalse(isAppSourceAllowed("ru.yandex.searchplugin", "apkpure", ignored, emptyMap()))
        assertTrue(isAppSourceAllowed("com.other.app", "Play", ignored, emptyMap()))
    }

    @Test
    fun exclusiveSourceAllowsOnlySelectedSourceIncludingFutureStores() {
        val exclusive = mapOf("ru.yandex.searchplugin" to "RuStore")
        assertTrue(isAppSourceAllowed("ru.yandex.searchplugin", "RuStore", emptyMap(), exclusive))
        assertTrue(isAppSourceAllowed("ru.yandex.searchplugin", "rustore", emptyMap(), exclusive))
        assertFalse(isAppSourceAllowed("ru.yandex.searchplugin", "Play", emptyMap(), exclusive))
        assertFalse(isAppSourceAllowed("ru.yandex.searchplugin", "4PDA", emptyMap(), exclusive))
        assertFalse(isAppSourceAllowed("ru.yandex.searchplugin", "FutureStore", emptyMap(), exclusive))
        assertTrue(isAppSourceAllowed("com.other.app", "Play", emptyMap(), exclusive))
    }
}
