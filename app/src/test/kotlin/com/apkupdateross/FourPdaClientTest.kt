package com.apkupdateross

import com.apkupdateross.data.fourpda.FourPdaBuildPreference
import com.apkupdateross.data.fourpda.FourPdaCrawlerAttachment
import com.apkupdateross.data.fourpda.FourPdaMatchResponse
import com.apkupdateross.data.ui.ReleaseType
import com.apkupdateross.repository.FourPdaRepository
import com.apkupdateross.repository.FourPdaTopicHtmlParser
import com.apkupdateross.repository.buildFourPdaDownloadChoices
import com.apkupdateross.repository.detectFourPdaReleaseType
import com.apkupdateross.repository.evaluateFourPdaUpdateCandidate
import com.apkupdateross.repository.extractCookiePairsFromSetCookie
import com.apkupdateross.repository.filterAttachmentsForPackageInMultiAppTopic
import com.apkupdateross.repository.isFourPdaUpdate
import com.apkupdateross.repository.parseFourPdaAttachId
import com.apkupdateross.repository.parseFourPdaAuthChallenge
import com.apkupdateross.repository.parseFourPdaAuthErrors
import com.apkupdateross.repository.parseFourPdaTopicId
import com.apkupdateross.repository.selectFourPdaCrawlerAttachment
import com.google.gson.Gson
import com.apkupdateross.util.extractFourPdaMemberId
import com.apkupdateross.util.hasValidFourPdaSession
import com.apkupdateross.util.isAllowedFourPdaLoginNavigation
import com.apkupdateross.util.isFourPdaExpiredDownloadResponse
import com.apkupdateross.util.isFourPdaUrl
import com.apkupdateross.util.normalizeFourPdaLink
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
        assertEquals(ReleaseType.Beta, detectFourPdaReleaseType(version = "12.46.1", serverReleaseType = "beta"))
        assertEquals(ReleaseType.Alpha, detectFourPdaReleaseType(version = "12.46.1", serverReleaseType = "alpha"))
        assertEquals(ReleaseType.PreRelease, detectFourPdaReleaseType(version = "12.46.1", serverReleaseType = "prerelease"))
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

    @Test
    fun separatesMultiPackageTopicAttachmentsForAppGalleryAndHmsCore() {
        val topicPackages = listOf("com.huawei.appmarket", "com.huawei.hwid")
        val attachments = listOf(
            FourPdaCrawlerAttachment(
                attachId = 36647320,
                fileName = "AppGallery(com.huawei.appmarket)-16.9.2.300(160902300)-base.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/36647320/AppGallery.apk",
                version = "16.9.2.300"
            ),
            FourPdaCrawlerAttachment(
                attachId = 36586314,
                fileName = "HMS Core_v6.16.4.372.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/36586314/HMS_Core.apk",
                version = "6.16.4.372"
            ),
            FourPdaCrawlerAttachment(
                attachId = 36431468,
                fileName = "AppGallery.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/36431468/AppGallery.apk",
                version = "16.8.1.300"
            ),
            FourPdaCrawlerAttachment(
                attachId = 36378071,
                fileName = "HMS Core(com.huawei.hwid)-6.16.4.362(61604362)-base.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/36378071/HMS_Core_362.apk",
                version = "6.16.4.362"
            ),
            FourPdaCrawlerAttachment(
                attachId = 35902425,
                fileName = "com.huawei.hwid_6.16.2.321.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/35902425/com.huawei.hwid.apk",
                version = "6.16.2.321"
            )
        )

        val knownNames = mapOf(
            "com.huawei.appmarket" to "AppGallery",
            "com.huawei.hwid" to "HMS Core"
        )

        val hmsOnly = filterAttachmentsForPackageInMultiAppTopic(
            attachments = attachments,
            targetPackageName = "com.huawei.hwid",
            targetAppName = "HMS Core",
            topicPackageNames = topicPackages,
            topicTitle = "AppGallery (Huawei)",
            knownAppNamesByPackage = knownNames
        )
        assertEquals(3, hmsOnly.size)
        assertTrue(hmsOnly.all { !it.fileName.contains("AppGallery", ignoreCase = true) })
        val pickedHms = selectFourPdaCrawlerAttachment(hmsOnly, listOf("arm64-v8a"))
        assertEquals("6.16.4.372", pickedHms?.version)

        // Works even when AppGallery is NOT installed on the phone
        val hmsWithoutAppGalleryInstalled = filterAttachmentsForPackageInMultiAppTopic(
            attachments = attachments,
            targetPackageName = "com.huawei.hwid",
            targetAppName = "HMS Core",
            topicPackageNames = topicPackages,
            topicTitle = "AppGallery (Huawei)",
            knownAppNamesByPackage = mapOf("com.huawei.hwid" to "HMS Core")
        )
        assertEquals(3, hmsWithoutAppGalleryInstalled.size)
        assertEquals("6.16.4.372", selectFourPdaCrawlerAttachment(hmsWithoutAppGalleryInstalled, listOf("arm64-v8a"))?.version)

        val appGalleryOnly = filterAttachmentsForPackageInMultiAppTopic(
            attachments = attachments,
            targetPackageName = "com.huawei.appmarket",
            targetAppName = "AppGallery",
            topicPackageNames = topicPackages,
            topicTitle = "AppGallery (Huawei)",
            knownAppNamesByPackage = knownNames
        )
        assertEquals(2, appGalleryOnly.size)
        assertEquals("16.9.2.300", selectFourPdaCrawlerAttachment(appGalleryOnly, listOf("arm64-v8a"))?.version)

        // If a secondary package in a shared topic has NO matching uploads of its own, return empty instead of foreign APKs
        val onlyAppGalleryAttachments = attachments.filter { it.fileName.contains("AppGallery") }
        val missingSecondary = filterAttachmentsForPackageInMultiAppTopic(
            attachments = onlyAppGalleryAttachments,
            targetPackageName = "com.huawei.hwid",
            targetAppName = "HMS Core",
            topicPackageNames = topicPackages,
            topicTitle = "AppGallery (Huawei)",
            knownAppNamesByPackage = knownNames
        )
        assertTrue(missingSecondary.isEmpty())
    }

    @Test
    fun normalizesEmailLoginLinksAndDetectsExpiredDownloads() {
        assertEquals(
            "https://4pda.to/forum/index.php?act=auth&code=login&token=abc123",
            normalizeFourPdaLink("http://4pda.ru/forum/index.php?act=auth&code=login&token=abc123")
        )
        assertEquals(
            "https://4pda.to/forum/index.php?act=auth&code=mail&id=42",
            normalizeFourPdaLink(
                "Здравствуйте! Для входа перейдите по ссылке: https://4pda.to/forum/index.php?act=auth&code=mail&id=42 (действует 15 минут)"
            )
        )
        assertNull(normalizeFourPdaLink("https://evil.example/forum/index.php?act=auth"))
        assertNull(normalizeFourPdaLink("javascript:alert(1)"))

        assertTrue(isAllowedFourPdaLoginNavigation("https://4pda.to/forum/index.php?act=auth"))
        assertTrue(isAllowedFourPdaLoginNavigation("https://challenges.cloudflare.com/turnstile"))
        assertFalse(isAllowedFourPdaLoginNavigation("https://evil.example/phish"))

        assertTrue(isFourPdaExpiredDownloadResponse(403, "text/html; charset=utf-8", "https://4pda.to/forum/dl/post/1/app.apk"))
        assertTrue(isFourPdaExpiredDownloadResponse(401, null, "https://4pda.to/forum/dl/post/1/app.apk"))
        assertTrue(isFourPdaExpiredDownloadResponse(404, "text/html; charset=windows-1251", "https://4pda.to/forum/dl/post/1/app.apk"))
        assertTrue(isFourPdaExpiredDownloadResponse(200, "text/html; charset=windows-1251", "https://4pda.to/forum/index.php?act=auth"))
        assertFalse(isFourPdaExpiredDownloadResponse(200, "application/vnd.android.package-archive", "https://4pda.to/forum/dl/post/1/app.apk"))
        assertFalse(isFourPdaExpiredDownloadResponse(200, "application/octet-stream", "https://4pda.to/forum/dl/post/1/app.apk"))
        assertFalse(isFourPdaExpiredDownloadResponse(404, "application/octet-stream", "https://4pda.to/forum/dl/post/1/app.apk"))
    }

    @Test
    fun evaluatesVersionCodeWithoutHeaderReuploadAndParsesMatchJson() {
        assertEquals(36586314L, parseFourPdaAttachId("https://4pda.to/forum/dl/post/36586314/app.apk"))
        assertEquals(0L, parseFourPdaAttachId("https://example.com/app.apk"))

        // 1. Crowdsourced versionCode > installedVersionCode triggers update even when versionName is identical
        val byCode = evaluateFourPdaUpdateCandidate(
            candidateVersion = "5.3.0",
            installedVersion = "5.3.0",
            remoteVersionCode = 196L,
            installedVersionCode = 187L
        )
        assertEquals("5.3.0", byCode)

        // 2. Crowdsourced versionCode < installedVersionCode suppresses downgrade
        val downgrade = evaluateFourPdaUpdateCandidate(
            candidateVersion = "5.3.1",
            installedVersion = "5.3.0",
            remoteVersionCode = 180L,
            installedVersionCode = 196L
        )
        assertNull(downgrade)

        // 3. Same versionName without higher versionCode is NOT an update (post_upd removed)
        val sameVer = evaluateFourPdaUpdateCandidate(
            candidateVersion = "5.3.0",
            installedVersion = "5.3.0",
            remoteVersionCode = 0L,
            installedVersionCode = 196L
        )
        assertNull(sameVer)

        // 4. Higher semantic version updates when versionCode is unknown
        val semverUpd = evaluateFourPdaUpdateCandidate(
            candidateVersion = "5.4.0",
            installedVersion = "5.3.0",
            remoteVersionCode = 0L,
            installedVersionCode = 196L
        )
        assertEquals("5.4.0", semverUpd)

        // 5. Match endpoint JSON deserializes ranked topic candidates
        val json = """
            {
              "matchedCount": 1,
              "results": [
                {
                  "packageName": "org.telegram.messenger",
                  "status": "matched",
                  "alreadyIndexed": false,
                  "confidence": "exact_package",
                  "matchedTopic": {"topicId": 561742, "title": "Telegram"},
                  "candidates": [{"topicId": 561742, "title": "Telegram"}]
                }
              ]
            }
        """.trimIndent()
        val parsed = Gson().fromJson(json, FourPdaMatchResponse::class.java)
        assertEquals(1, parsed.matchedCount)
        assertEquals("exact_package", parsed.results.first().confidence)
        assertEquals(561742L, parsed.results.first().matchedTopic?.topicId)
    }

    @Test
    fun parsesTopicAndPostHtmlForClosedSectionCrowdsourceFallback() {
        val topicHtml = """
            <html>
            <head><title>OsmAnd+ - 4PDA</title></head>
            <body>
            <div id="navstrip">
              <a href="https://4pda.to/forum/index.php?showforum=237">Навигация</a>
            </div>
            <div class="post_body" id="post-main-70001">
              <img src="//4pda.to/static/c/img/osmand_icon.png" />
              <b>Версия: 5.1.2</b><br/>
              <a href="https://4pda.to/stat/go?u=https%3A%2F%2Fplay.google.com%2Fstore%2Fapps%2Fdetails%3Fid%3Dnet.osmand.plus">Google Play</a><br/>
              Скачать: <a href="/forum/index.php?showtopic=184134&view=findpost&p=99001">OsmAnd 5.1.2 Mod</a><br/>
              <a href="/forum/dl/post/555002/OsmAnd_5.1.2.apk">OsmAnd_5.1.2.apk</a> (42.5 МБ)<br/>
              <div class="post-block spoil">
                <div class="block-title">Прошлые версии</div>
                <div class="block-body">
                  <a href="/forum/dl/post/555001/OsmAnd_4.0.0.apk">OsmAnd_4.0.0.apk</a> (30 МБ)
                </div>
              </div>
              <span class="edit">Сообщение отредактировал Author - 29.11.2026, 15:30</span>
            </div>
            </body>
            </html>
        """.trimIndent()

        val parsed = FourPdaTopicHtmlParser.parseTopicPage(topicHtml, 184134L)
        assertFalse(parsed.requiresAuth)
        assertFalse(parsed.isMissing)
        val topic = parsed.topic
        assertNotNull(topic)
        assertEquals("OsmAnd+", topic!!.title)
        assertEquals(237L, topic.forumId)
        assertEquals("5.1.2", topic.headerVersion)
        assertEquals(listOf("net.osmand.plus"), topic.packageNames)
        assertEquals("https://4pda.to/static/c/img/osmand_icon.png", topic.iconUrl)
        assertEquals(listOf(555002L), topic.attachments.map { it.attachId })
        assertEquals(listOf(99001L), topic.releaseLinks.map { it.postId })
        assertTrue(topic.releaseLinks.first().isMod)

        val postHtml = """
            <html><body>
            <div class="post_body" id="post-main-99001">
              Тип: Оригинал<br/>
              Версия: 5.1.2<br/>
              Краткое описание: Исправлены карты<br/>
              <a href="/forum/dl/post/555010/OsmAnd_5.1.2_arm64.apk">OsmAnd_5.1.2_arm64.apk</a> (40 МБ)
            </div>
            </body></html>
        """.trimIndent()
        val parsedPost = FourPdaTopicHtmlParser.parsePostPage(postHtml, 99001L)
        assertNotNull(parsedPost)
        assertEquals("5.1.2", parsedPost!!.version)
        assertEquals(1, parsedPost.attachments.size)
        assertEquals(555010L, parsedPost.attachments.first().attachId)
        assertEquals("arm64-v8a", parsedPost.attachments.first().abi)
        assertFalse(parsedPost.attachments.first().isMod)

        val authGateHtml = "<html><head><title>4PDA</title></head><body>У вас нет прав просмотра</body></html>"
        val gated = FourPdaTopicHtmlParser.parseTopicPage(authGateHtml, 184134L)
        assertNull(gated.topic)
        assertTrue(gated.requiresAuth)
    }

    @Test
    fun normalizesExcludedFourPdaBinding() {
        val excluded = com.apkupdateross.data.fourpda.FourPdaTopicBinding(
            packageName = " app.revanced.android.gms ",
            topicId = 123456L,
            topicTitle = "MicroG",
            fileFilter = "arm64",
            excluded = true
        ).normalized()
        assertEquals("app.revanced.android.gms", excluded.packageName)
        assertTrue(excluded.excluded)
        assertEquals(0L, excluded.topicId)
        assertEquals("", excluded.topicTitle)
        assertEquals("", excluded.fileFilter)

        val bound = com.apkupdateross.data.fourpda.FourPdaTopicBinding(
            packageName = " com.example.app ",
            topicId = 987654L,
            topicTitle = " Example ",
            fileFilter = " arm64 ",
            excluded = false
        ).normalized()
        assertEquals("com.example.app", bound.packageName)
        assertFalse(bound.excluded)
        assertEquals(987654L, bound.topicId)
        assertEquals("Example", bound.topicTitle)
        assertEquals("arm64", bound.fileFilter)
    }

    @Test
    fun appliesAndExpiresSetCookieHeadersForFourPdaRedirects() {
        val initial = "member_id=12345; pass_hash=abcdef123456; s=old_token"
        val updated = com.apkupdateross.util.applySetCookieHeaders(
            initial,
            listOf(
                "s=new_token; Path=/; Secure; HttpOnly",
                "dl_guard=xyz987; Path=/forum/dl/; Max-Age=300",
                "obsolete=1; Max-Age=0; Path=/"
            )
        )
        assertTrue(com.apkupdateross.util.hasValidFourPdaSession(updated))
        assertEquals("new_token", com.apkupdateross.util.extractCookieValue(updated, "s"))
        assertEquals("xyz987", com.apkupdateross.util.extractCookieValue(updated, "dl_guard"))
        assertNull(com.apkupdateross.util.extractCookieValue(updated, "obsolete"))

        val invalidated = com.apkupdateross.util.applySetCookieHeaders(
            updated,
            listOf("pass_hash=deleted; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
        )
        assertFalse(com.apkupdateross.util.hasValidFourPdaSession(invalidated))
        assertNull(com.apkupdateross.util.extractCookieValue(invalidated, "pass_hash"))
    }

    @Test
    fun keepsNewerUnverifiedAndShortNamedBuildsAlongsideOlderVerifiedUploadInMultiPackageTopic() {
        val topicPackages = listOf(
            "com.mxtech.videoplayer.ad",
            "com.mxtech.videoplayer.beta",
            "com.mxtech.videoplayer.pro",
            "com.mxtech.videoplayer.television"
        )
        val attachments = listOf(
            FourPdaCrawlerAttachment(
                attachId = 36873989L,
                fileName = "MX Player v3.8.0 (2001003610)(GP) arm64-v8a.apks",
                downloadUrl = "https://4pda.to/forum/dl/post/36873989/mx_380.apks",
                version = "3.8.0",
                isMod = false,
                abi = "arm64-v8a"
            ),
            FourPdaCrawlerAttachment(
                attachId = 36867424L,
                fileName = "MXP_3.8.0_arm8.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/36867424/MXP_3.8.0_arm8.apk",
                version = "3.8.0",
                isMod = true
            ),
            FourPdaCrawlerAttachment(
                attachId = 36732599L,
                fileName = "com.mxtech.videoplayer.television_1.56.0G.apks",
                downloadUrl = "https://4pda.to/forum/dl/post/36732599/tv.apks",
                version = "1.56.0G",
                isMod = true
            ),
            FourPdaCrawlerAttachment(
                attachId = 36609932L,
                fileName = "MX_Player-v3.5.3_arm64-v8a CleanMod.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/36609932/mx_353.apk",
                version = "3.5.3",
                isMod = true,
                packageName = "com.mxtech.videoplayer.ad",
                versionCode = 2001003563L
            ),
            FourPdaCrawlerAttachment(
                attachId = 36600001L,
                fileName = "MX_Player_Pro_3.7.0.apk",
                downloadUrl = "https://4pda.to/forum/dl/post/36600001/pro.apk",
                version = "3.7.0",
                isMod = false,
                packageName = "com.mxtech.videoplayer.pro"
            )
        )

        val scoped = com.apkupdateross.repository.scopeMultiPackageTopicAttachments(
            attachments = attachments,
            targetPackageName = "com.mxtech.videoplayer.ad",
            targetAppName = "MX Player",
            topicPackageNames = topicPackages,
            topicTitle = "MX Player"
        )
        val ids = scoped.map { it.attachId }
        assertTrue(36873989L in ids) // newer unverified 3.8.0 GP build
        assertTrue(36867424L in ids) // newer unverified MXP_3.8.0 mod
        assertTrue(36609932L in ids) // older verified build
        assertFalse(36732599L in ids) // foreign television package excluded
        assertFalse(36600001L in ids) // verified foreign pro package excluded

        val pickedOriginal = selectFourPdaCrawlerAttachment(scoped, listOf("arm64-v8a"), FourPdaBuildPreference.ASK)
        assertEquals("3.8.0", pickedOriginal?.version)
        val pickedMod = selectFourPdaCrawlerAttachment(scoped, listOf("arm64-v8a"), FourPdaBuildPreference.MODS)
        assertEquals(36867424L, pickedMod?.attachId)
    }
}
