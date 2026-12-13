package app.mbrowser.engine

import app.mbrowser.data.AdBlockConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AdBlockSubscriptionsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun togglingListsChangesBundledRulesDeterministically() {
        val store = AdBlockSubscriptionStore(tempFolder.newFolder("files"))
        val allOn = store.activeRulesAndFiles(AdBlockConfig())
        assertTrue(allOn.adguardRules.any { it.contains("doubleclick.net") })
        assertTrue(allOn.adguardRules.any { it.contains("mc.yandex.ru") })
        assertTrue(allOn.adguardRules.any { it.contains("cookie-banner") })
        assertTrue(allOn.ublockRules.any { it.contains("google-analytics.com") })

        val onlyRuOff = store.activeRulesAndFiles(AdBlockConfig(easyListRu = false))
        assertFalse(onlyRuOff.adguardRules.any { it.contains("mc.yandex.ru") })
        assertNotEquals(allOn.fingerprint, onlyRuOff.fingerprint)

        val noCookieOrPrivacy = store.activeRulesAndFiles(
            AdBlockConfig(adGuardAnnoyances = false, uBlockPrivacy = false),
        )
        assertFalse(noCookieOrPrivacy.adguardRules.any { it.contains("cookie-banner") })
        assertFalse(noCookieOrPrivacy.ublockRules.any { it.contains("google-analytics.com") })
    }

    @Test
    fun saveDownloadedListValidatesPayloadsWritesAtomicAndUpdatesFingerprint() {
        val store = AdBlockSubscriptionStore(tempFolder.newFolder("files2"))
        val htmlErr = store.saveDownloadedList(
            AdBlockListId.EASYLIST_RU,
            "<!DOCTYPE html><html><body>503</body></html>".toByteArray(),
        )
        assertTrue(htmlErr.isFailure)

        val emptyErr = store.saveDownloadedList(
            AdBlockListId.EASYLIST_RU,
            "! comment only\n[Adblock Plus 2.0]\n".toByteArray(),
        )
        assertTrue(emptyErr.isFailure)

        val valid = """
            [Adblock Plus 2.0]
            ! Title: RUAdList
            ||ads.example.ru^${'$'}script
            @@||good.example.ru^
            ##.ru-ad
        """.trimIndent()
        val ok = store.saveDownloadedList(AdBlockListId.EASYLIST_RU, valid.toByteArray(), nowMs = 1234L)
        assertTrue(ok.isSuccess)
        assertEquals(3, ok.getOrThrow())

        val bundle = store.activeRulesAndFiles(AdBlockConfig())
        assertTrue(bundle.hasDownloadedLists)
        assertEquals(1, bundle.adguardFiles.size)
        val meta = store.loadMetadata()[AdBlockListId.EASYLIST_RU.key]
        assertEquals(3, meta?.ruleCount)
        assertEquals(1234L, meta?.updatedAtMs)
    }
}
