package com.apkupdateross

import com.apkupdateross.data.fourpda.FourPdaBuildPreference
import com.apkupdateross.data.fourpda.FourPdaCrawlerAttachment
import com.apkupdateross.data.ui.ReleaseType
import com.apkupdateross.repository.FourPdaRepository
import com.apkupdateross.repository.buildFourPdaDownloadChoices
import com.apkupdateross.repository.detectFourPdaReleaseType
import com.apkupdateross.repository.extractCookiePairsFromSetCookie
import com.apkupdateross.repository.isFourPdaUpdate
import com.apkupdateross.repository.parseFourPdaAuthChallenge
import com.apkupdateross.repository.parseFourPdaAuthErrors
import com.apkupdateross.repository.parseFourPdaTopicId
import com.apkupdateross.repository.selectFourPdaCrawlerAttachment
import com.apkupdateross.util.extractFourPdaMemberId
import com.apkupdateross.util.hasValidFourPdaSession
import com.apkupdateross.util.isFourPdaUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FourPdaClientTest {

    @Test
    fun parsesNativeLoginChallengeAndCaptcha() {
        val html = """
            <html><body>
              <form id="auth" action="https://4pda.to/forum/index.php?act=auth" method="post">
                <input type="hidden" name="captcha-time" value="1700000000" />
                <input type="hidden" name="captcha-sig" value="abc123sig" />
                <div class="captcha"><img src="//4pda.to/s/captcha/999.gif" /></div>
              </form>
            </body></html>
        """.trimIndent()

        val challenge = parseFourPdaAuthChallenge(html)
        assertNotNull(challenge)
        assertEquals("1700000000", challenge?.captchaTime)
        assertEquals("abc123sig", challenge?.captchaSig)
        assertEquals("https://4pda.to/s/captcha/999.gif", challenge?.captchaImageUrl)
    }

    @Test
    fun extractsErrorsAndSessionCookies() {
        val errorHtml = """
            <html><body>
              <ul class="errors-list"><li>Неверный защитный код</li></ul>
            </body></html>
        """.trimIndent()
        assertEquals("Неверный защитный код", parseFourPdaAuthErrors(errorHtml))

        val cookieHeader = extractCookiePairsFromSetCookie(
            listOf(
                "member_id=1234567; path=/; domain=.4pda.to; HttpOnly",
                "pass_hash=abcdef0123456789; path=/; domain=.4pda.to; HttpOnly",
                "member_id=deleted; expires=Thu, 01 Jan 1970 00:00:01 GMT; Max-Age=0; path=/; domain=4pda.to; HttpOnly",
                "pass_hash=deleted; expires=Thu, 01 Jan 1970 00:00:01 GMT; Max-Age=0; path=/; domain=4pda.to; HttpOnly"
            )
        )
        assertTrue(hasValidFourPdaSession(cookieHeader))
        assertEquals("1234567", extractFourPdaMemberId(cookieHeader))
        assertFalse(hasValidFourPdaSession("member_id=0; pass_hash=0"))

        val splitAttachments = listOf(
            FourPdaCrawlerAttachment(
                attachId = 50,
                fileName = "BigGame_1.0.zip",
                downloadUrl = "https://4pda.to/forum/dl/post/49/BigGame_1.0.zip.001",
                sizeBytes = 90_000_000L,
                postId = 500L,
                version = "1.0",
                partUrls = listOf(
                    "https://4pda.to/forum/dl/post/49/BigGame_1.0.zip.001",
                    "https://4pda.to/forum/dl/post/50/BigGame_1.0.zip.002"
                )
            ),
            FourPdaCrawlerAttachment(
                attachId = 48,
                fileName = "BigGame_1.0_mod.rar",
                downloadUrl = "https://4pda.to/forum/dl/post/47/BigGame_1.0_mod.part1.rar",
                sizeBytes = 92_000_000L,
                postId = 501L,
                version = "1.0",
                isMod = true,
                partUrls = listOf(
                    "https://4pda.to/forum/dl/post/47/BigGame_1.0_mod.part1.rar",
                    "https://4pda.to/forum/dl/post/48/BigGame_1.0_mod.part2.rar"
                )
            )
        )
        val pickedSplit = selectFourPdaCrawlerAttachment(splitAttachments, listOf("arm64-v8a"), FourPdaBuildPreference.ORIGINALS)
        assertEquals("BigGame_1.0.zip", pickedSplit?.fileName)
        val splitChoices = buildFourPdaDownloadChoices(splitAttachments, listOf("arm64-v8a"), "com.example.game", topicId = 999L)
        assertEquals(2, splitChoices.size)
        assertEquals(2, splitChoices[0].link.partUrls.size)
        assertEquals(2, splitChoices[1].link.partUrls.size)
    }

    @Test
    fun selectsAttachmentByPreferenceAbiAndFilter() {
        val attachments = listOf(
            FourPdaCrawlerAttachment(
                attachId = 3,
                fileName = "App_2.0_arm64-v8a_mod.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/3/App_2.0_arm64-v8a_mod.apk",
                sizeBytes = 12_000_000L,
                postId = 9003L,
                version = "2.0",
                isMod = true,
                abi = "arm64-v8a"
            ),
            FourPdaCrawlerAttachment(
                attachId = 2,
                fileName = "App_2.0_armeabi-v7a.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/2/App_2.0_armeabi-v7a.apk",
                sizeBytes = 10_000_000L,
                postId = 9002L,
                version = "2.0",
                isMod = false,
                abi = "armeabi-v7a"
            ),
            FourPdaCrawlerAttachment(
                attachId = 1,
                fileName = "App_2.0_arm64-v8a.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/1/App_2.0_arm64-v8a.apk",
                sizeBytes = 11_000_000L,
                postId = 9001L,
                version = "2.0",
                isMod = false,
                abi = "arm64-v8a"
            ),
            FourPdaCrawlerAttachment(
                attachId = 0,
                fileName = "screenshot.png",
                downloadUrl = "https://4pda.to/forum/dl/post/0/screenshot.png",
                sizeBytes = 50_000L
            )
        )

        val orig = selectFourPdaCrawlerAttachment(attachments, listOf("arm64-v8a"), FourPdaBuildPreference.ORIGINALS)
        assertEquals("App_2.0_arm64-v8a.apk", orig?.fileName)

        val mod = selectFourPdaCrawlerAttachment(attachments, listOf("arm64-v8a"), FourPdaBuildPreference.MODS)
        assertEquals("App_2.0_arm64-v8a_mod.apk", mod?.fileName)

        val filtered = selectFourPdaCrawlerAttachment(attachments, listOf("arm64-v8a"), FourPdaBuildPreference.ORIGINALS, fileFilter = "v7a")
        assertEquals("App_2.0_armeabi-v7a.apk", filtered?.fileName)

        val choices = buildFourPdaDownloadChoices(attachments, listOf("arm64-v8a"), "com.example.app", topicId = 12345L)
        assertEquals(3, choices.size)
        assertEquals("App_2.0_arm64-v8a_mod.apk", choices[0].label)
        assertEquals(9003L, choices[0].postId)
        assertEquals("https://4pda.to/forum/index.php?showtopic=12345&view=findpost&p=9003", choices[0].postUrl)
        assertEquals("App_2.0_armeabi-v7a.apk", choices[1].label)
        assertEquals("App_2.0_arm64-v8a.apk", choices[2].label)

        // Newest uploads always appear first, capped at 30
        val manyBuilds = (1..35).map { idx ->
            FourPdaCrawlerAttachment(
                attachId = 100L - idx,
                fileName = "DeepSeek_2.${40 - idx}.0.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/${100 - idx}/DeepSeek.apk",
                postId = 1000L - idx,
                version = "2.${40 - idx}.0",
                isMod = false
            )
        } + listOf(
            FourPdaCrawlerAttachment(
                attachId = 105L,
                fileName = "DeepSeek_2.39.0_mod.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/105/DeepSeek_mod.apk",
                postId = 1005L,
                version = "2.39.0",
                isMod = true
            )
        )
        val mixedChoices = buildFourPdaDownloadChoices(manyBuilds, listOf("arm64-v8a"), "com.deepseek.chat", topicId = 1100303L)
        assertEquals(30, mixedChoices.size)
        assertEquals("DeepSeek_2.39.0_mod.apk", mixedChoices[0].label)
        assertEquals("DeepSeek_2.39.0.apk", mixedChoices[1].label)
        assertEquals("DeepSeek_2.38.0.apk", mixedChoices[2].label)
    }

    @Test
    fun detectsBetaAlphaReleaseTypesAndValidatesUrlsAndVersions() {
        assertEquals(ReleaseType.Beta, detectFourPdaReleaseType(version = "12.46.1", postNotes = "Тип: Beta\nВерсия: 12.46.1"))
        assertEquals(ReleaseType.Beta, detectFourPdaReleaseType(version = "12.46.1", postNotes = "Тип: Бета\nВерсия: 12.46.1"))
        assertEquals(ReleaseType.Alpha, detectFourPdaReleaseType(version = "12.46.1", postNotes = "Тип: Альфа\nВерсия: 12.46.1"))
        assertEquals(ReleaseType.Beta, detectFourPdaReleaseType(version = "12.46.1", releaseLabel = "Бета от 26/11/2026"))
        assertEquals(ReleaseType.Stable, detectFourPdaReleaseType(version = "12.46.1", postNotes = "Тип: Новая версия\nВерсия: 12.46.1"))

        assertEquals("https://4pda-api2.notdev.top", FourPdaRepository.DEFAULT_SERVER_URL)
        assertEquals(1035213L, parseFourPdaTopicId("https://4pda.to/forum/index.php?showtopic=1035213&view=findpost&p=1"))
        assertEquals(1035213L, parseFourPdaTopicId("1035213"))
        assertNull(parseFourPdaTopicId("abc"))

        assertTrue(isFourPdaUrl("https://4pda.to/forum/dl/post/1/app.apk"))
        assertFalse(isFourPdaUrl("http://4pda.to/forum/dl/post/1/app.apk"))
        assertTrue(isFourPdaUpdate("2.1.0", "2.0.5"))
        assertFalse(isFourPdaUpdate("2.0.0", "2.0.5"))
    }
}
