package com.apkupdateross.repository

import com.apkupdateross.data.fourpda.FourPdaCrawlerAttachment
import com.apkupdateross.data.fourpda.FourPdaCrawlerReleaseLink
import com.apkupdateross.data.fourpda.FourPdaCrawlerTopic
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

internal data class FourPdaParsedHtmlTopic(
    val topic: FourPdaCrawlerTopic? = null,
    val requiresAuth: Boolean = false,
    val isMissing: Boolean = false
)

internal data class FourPdaParsedHtmlPost(
    val postId: Long,
    val version: String,
    val whatsNew: String,
    val attachments: List<FourPdaCrawlerAttachment>
)

internal object FourPdaTopicHtmlParser {

    fun parseTopicPage(html: String, topicId: Long): FourPdaParsedHtmlTopic {
        if (topicId <= 0L || html.isBlank()) return FourPdaParsedHtmlTopic()
        val doc = Jsoup.parse(html, "https://4pda.to/forum/")
        val rawTitle = doc.title().orEmpty().trim()
        val cleanTitle = TITLE_SUFFIX_RE.replace(rawTitle, "").trim()
        val bodyTextLower = doc.body().text().lowercase(Locale.ROOT)
        val firstPost = doc.selectFirst("div.post_body, div.postcolor")

        var forumId = 0L
        doc.selectFirst("#navstrip")?.select("a[href*=\"showforum=\"]")?.forEach { link ->
            FORUM_ID_RE.find(link.attr("href"))?.groupValues?.getOrNull(1)?.toLongOrNull()?.let {
                forumId = it
            }
        }

        val isMissing = rawTitle.equals("ошибка - 4pda", ignoreCase = true) ||
            "является «мертвой» или удаленной" in bodyTextLower ||
            "запрашиваемая вами тема не найдена" in bodyTextLower ||
            "тема не найдена" in bodyTextLower
        if (isMissing) {
            return FourPdaParsedHtmlTopic(isMissing = true)
        }

        val requiresAuth = firstPost == null && (
            rawTitle == "4PDA" ||
                "у вас нет прав просмотра" in bodyTextLower ||
                "авторизуйтесь" in bodyTextLower ||
                doc.selectFirst("form#auth") != null
            )
        if (firstPost == null) {
            return FourPdaParsedHtmlTopic(requiresAuth = requiresAuth)
        }

        val headerPostId = detectPostId(doc, firstPost)
        val packageNames = extractPackageNames(firstPost)
        val iconUrl = extractIconUrl(firstPost)

        val activePost = firstPost.clone()
        activePost.select("div.post-block.spoil").forEach { spoil ->
            val spoilTitle = spoil.selectFirst(".block-title")?.text()?.lowercase(Locale.ROOT).orEmpty()
            if (ARCHIVE_SPOILER_TITLES.any { it in spoilTitle }) {
                spoil.remove()
            }
        }

        val activeText = activePost.text()
        val headerVersion = extractVersionFromHeaderText(activeText)
            .ifBlank { extractVersionFromText(cleanTitle) }
        val directAttachments = extractInlineAttachments(activePost, headerPostId)
        val releaseLinks = extractReleaseLinks(activePost, topicId)

        val latestVersion = sequenceOf(
            headerVersion,
            releaseLinks.firstOrNull { it.version.isNotBlank() }?.version.orEmpty(),
            directAttachments.firstOrNull { it.version.isNotBlank() }?.version.orEmpty()
        ).firstOrNull { it.isNotBlank() }.orEmpty()

        return FourPdaParsedHtmlTopic(
            topic = FourPdaCrawlerTopic(
                topicId = topicId,
                forumId = forumId,
                title = cleanTitle.ifBlank { "4PDA #$topicId" },
                headerVersion = headerVersion,
                latestVersion = latestVersion,
                iconUrl = iconUrl,
                topicUrl = "https://4pda.to/forum/index.php?showtopic=$topicId",
                packageNames = packageNames,
                releaseLinks = releaseLinks,
                attachments = directAttachments,
                crawlSource = "crowdsource",
                status = "active",
                lastCheckedAt = System.currentTimeMillis() / 1000L,
                updatedAt = System.currentTimeMillis() / 1000L
            )
        )
    }

    fun parsePostPage(html: String, postId: Long): FourPdaParsedHtmlPost? {
        if (postId <= 0L || html.isBlank()) return null
        val doc = Jsoup.parse(html, "https://4pda.to/forum/")
        val postBody = doc.getElementById("post-main-$postId")
            ?: doc.getElementById("post-$postId")
            ?: doc.selectFirst("[data-post=\"$postId\"] div.post_body, [data-post=\"$postId\"] div.postcolor")
            ?: doc.selectFirst("a[name=\"entry$postId\"]")?.parents()?.firstOrNull { it.tagName() == "table" }
                ?.selectFirst("div.postcolor, div.post_body")
            ?: return null

        val plainNotes = extractPostNotes(postBody)
        val postMod = detectModFromPostNotes(plainNotes)
        val explicitVersion = POST_VERSION_LINE_RE.find(plainNotes)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            .let { raw ->
                if (raw.isNotBlank()) extractVersionFromHeaderText("Версия: $raw").ifBlank { extractVersionFromText(raw) }
                else ""
            }
        val attachments = extractInlineAttachments(postBody, postId).map { att ->
            att.copy(
                postId = postId,
                isMod = postMod ?: att.isMod,
                version = explicitVersion.ifBlank { att.version }
            )
        }
        val version = explicitVersion
            .ifBlank { extractVersionFromHeaderText(plainNotes) }
            .ifBlank { attachments.firstOrNull { it.version.isNotBlank() }?.version.orEmpty() }

        return FourPdaParsedHtmlPost(
            postId = postId,
            version = version,
            whatsNew = plainNotes,
            attachments = attachments
        )
    }

    private fun detectPostId(doc: org.jsoup.nodes.Document, firstPost: Element): Long {
        val rawId = firstPost.id()
        if (rawId.startsWith("post-main-")) {
            rawId.removePrefix("post-main-").toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        doc.selectFirst("[data-post]")?.attr("data-post")?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        return 0L
    }

    private fun extractPackageNames(firstPost: Element): List<String> {
        val result = mutableListOf<String>()
        val seen = HashSet<String>()

        fun addPkg(raw: String?) {
            val clean = raw?.trim().orEmpty()
            if (PACKAGE_NAME_RE.matches(clean) && seen.add(clean.lowercase(Locale.ROOT))) {
                result.add(clean)
            }
        }

        fun scan(src: String) {
            for (rx in STORE_PACKAGE_REGEXES) {
                rx.findAll(src).forEach { m -> addPkg(m.groupValues.getOrNull(1)) }
            }
        }

        scan(firstPost.outerHtml())
        firstPost.select("a[href*=\"/stat/go\"]").forEach { a ->
            val m = STAT_GO_PARAM_RE.find(a.attr("href")) ?: return@forEach
            val decoded = runCatching { URLDecoder.decode(m.groupValues[1], "UTF-8") }.getOrDefault(m.groupValues[1])
            scan(decoded)
        }
        LABELED_PKG_RE.findAll(firstPost.text()).forEach { m -> addPkg(m.groupValues.getOrNull(1)) }
        return result
    }

    private fun extractIconUrl(firstPost: Element): String {
        val clone = firstPost.clone()
        clone.select("div.post-block.spoil").remove()
        for (img in clone.select("img.linked-image[src], img[src]")) {
            val url = normalizeUrl(img.absUrl("src").ifBlank { img.attr("src") })
            val low = url.lowercase(Locale.ROOT)
            if (url.startsWith("https://") &&
                ("4pda." in low) &&
                "style_emoticons" !in low &&
                !low.endsWith(".gif")
            ) {
                return url
            }
        }
        return ""
    }

    private fun extractInlineAttachments(container: Element, postId: Long): List<FourPdaCrawlerAttachment> {
        val out = mutableListOf<FourPdaCrawlerAttachment>()
        val seen = HashSet<Long>()
        for (a in container.select("a[href*=\"/dl/post/\"]")) {
            val rawHref = normalizeUrl(a.absUrl("href").ifBlank { a.attr("href") })
            val aid = ATTACH_ID_RE.find(rawHref)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: continue
            if (aid <= 0L || !seen.add(aid)) continue

            val textName = a.text().trim()
            val urlName = runCatching {
                URLDecoder.decode(rawHref.substringAfterLast('/').substringBefore('?'), "UTF-8")
            }.getOrDefault(rawHref.substringAfterLast('/').substringBefore('?'))
            val fileName = when {
                isInstallableFileName(textName) -> textName
                isInstallableFileName(urlName) -> urlName
                else -> continue
            }

            val siblingText = a.nextSibling()?.toString().orEmpty()
            val sizeBytes = parseSizeBytes(siblingText)
            val safeDownloadUrl = "https://4pda.to/forum/dl/post/$aid/" +
                URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")

            out.add(
                FourPdaCrawlerAttachment(
                    attachId = aid,
                    fileName = fileName,
                    downloadUrl = safeDownloadUrl,
                    sizeBytes = sizeBytes,
                    postId = postId,
                    version = extractVersionFromText(fileName),
                    isMod = MOD_HINT_RE.containsMatchIn(fileName),
                    abi = detectAbi(fileName)
                )
            )
        }
        return out
    }

    private fun extractReleaseLinks(activePost: Element, topicId: Long): List<FourPdaCrawlerReleaseLink> {
        val out = mutableListOf<FourPdaCrawlerReleaseLink>()
        val seen = HashSet<Long>()
        for (a in activePost.select("a[href*=\"findpost\"]")) {
            val href = normalizeUrl(a.absUrl("href").ifBlank { a.attr("href") })
            val pid = POST_ID_RE.find(href)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: continue
            if (pid <= 0L || !seen.add(pid)) continue

            val label = a.text().trim().take(140)
            val prevNode: org.jsoup.nodes.Node? = a.previousSibling()
            val prevText = prevNode?.let { Jsoup.parse(it.toString()).text().trim() }.orEmpty()
            val ctx = "$prevText $label".trim()
            val ver = extractVersionFromText(ctx)
            out.add(
                FourPdaCrawlerReleaseLink(
                    postId = pid,
                    version = ver,
                    label = label,
                    url = "https://4pda.to/forum/index.php?showtopic=$topicId&view=findpost&p=$pid",
                    isMod = MOD_HINT_RE.containsMatchIn(ctx)
                )
            )
        }
        return out
    }

    private fun extractPostNotes(postBody: Element): String {
        val clone = postBody.clone()
        clone.select("a.attach-file, a[href*=\"/dl/post/\"], span.edit, div.post-block.quote, img").remove()
        clone.select("br").forEach { it.replaceWith(org.jsoup.nodes.TextNode("\n")) }
        clone.select("p, div, li, tr").forEach { el ->
            el.prependText("\n")
            el.appendText("\n")
        }
        return clone.text()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .take(2500)
    }

    private fun detectModFromPostNotes(text: String): Boolean? {
        if (text.isBlank()) return null
        if (POST_BODY_MOD_RE.containsMatchIn(text)) return true
        val typeVal = POST_TYPE_LINE_RE.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (typeVal.isEmpty()) return null
        return !POST_ORIGINAL_TYPE_RE.containsMatchIn(typeVal)
    }

    private fun extractVersionFromHeaderText(text: String): String =
        HEADER_VERSION_RE.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()

    private fun extractVersionFromText(text: String): String =
        INLINE_VERSION_RE.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()

    private fun isInstallableFileName(raw: String): Boolean {
        val low = raw.substringBefore('?').substringAfterLast('/').trim().lowercase(Locale.ROOT)
        if (low.isEmpty()) return false
        if (low.endsWith(".apk") || low.endsWith(".apks") || low.endsWith(".xapk") || low.endsWith(".apkm")) {
            return true
        }
        if (low.endsWith(".zip") || low.endsWith(".rar") || SPLIT_ARCHIVE_PART_RE.containsMatchIn(low)) {
            return !NON_APK_ARCHIVE_RE.containsMatchIn(low)
        }
        return false
    }

    private fun detectAbi(fileName: String): String {
        val m = ABI_HINT_RE.find(fileName)?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT).orEmpty()
        return when (m) {
            "arm64" -> "arm64-v8a"
            "armeabi" -> "armeabi-v7a"
            else -> m
        }
    }

    private fun parseSizeBytes(raw: String): Long {
        val m = SIZE_RE.find(raw) ?: return 0L
        val num = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0L
        val unit = m.groupValues[2].uppercase(Locale.ROOT)
        val mul = when (unit) {
            "Б", "B" -> 1L
            "КБ", "KB" -> 1024L
            "МБ", "MB" -> 1024L * 1024L
            "ГБ", "GB" -> 1024L * 1024L * 1024L
            else -> 1L
        }
        return (num * mul).toLong().coerceAtLeast(0L)
    }

    private fun normalizeUrl(raw: String): String {
        val u = raw.trim()
        if (u.isEmpty()) return ""
        return when {
            u.startsWith("//") -> "https:$u"
            u.startsWith("/") -> "https://4pda.to$u"
            else -> u
                .replace(Regex("^https?://4pda\\.ru/", RegexOption.IGNORE_CASE), "https://4pda.to/")
                .replace(Regex("^http://4pda\\.to/", RegexOption.IGNORE_CASE), "https://4pda.to/")
        }
    }

    private val TITLE_SUFFIX_RE = Regex("""\s*-\s*4PDA\s*$""", RegexOption.IGNORE_CASE)
    private val FORUM_ID_RE = Regex("""showforum=(\d+)""", RegexOption.IGNORE_CASE)
    private val ATTACH_ID_RE = Regex("""/dl/post/(\d+)/""", RegexOption.IGNORE_CASE)
    private val POST_ID_RE = Regex("""(?:view=findpost&(?:amp;)?p=|act=findpost&(?:amp;)?pid=)(\d+)""", RegexOption.IGNORE_CASE)
    private val PACKAGE_NAME_RE = Regex("""^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+$""")
    private val STAT_GO_PARAM_RE = Regex("""[?&]u=([^&"'<>\s]+)""", RegexOption.IGNORE_CASE)
    private val LABELED_PKG_RE = Regex(
        """(?:имя\s+пакета|пакет|package\s*name|package\s*id|application\s*id|package)\s*:?\s*([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""",
        RegexOption.IGNORE_CASE
    )
    private val STORE_PACKAGE_REGEXES = listOf(
        Regex("""(?:play\.google\.com/store/apps/details|market://details)\?[^"'<>\s]*?\bid=([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""", RegexOption.IGNORE_CASE),
        Regex("""rustore\.ru/catalog/app/([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""", RegexOption.IGNORE_CASE),
        Regex("""f-droid\.org/(?:[a-z-]+/)?packages/([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""", RegexOption.IGNORE_CASE),
        Regex("""apt\.izzysoft\.de/fdroid/index/apk/([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""", RegexOption.IGNORE_CASE),
        Regex("""galaxystore\.samsung\.com/(?:detail|prepost)/([A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+)""", RegexOption.IGNORE_CASE)
    )
    private val HEADER_VERSION_RE = Regex(
        """(?:версия|version)\s*[:\-]?\s*([0-9][0-9A-Za-z._+\-]*(?:\s*(?:beta|alpha|rc|mod|fix|lite|pro)[0-9A-Za-z._\-]*)?)""",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_VERSION_RE = Regex(
        """(?<![A-Za-z0-9])(?:v\.?\s*)?(\d+(?:\.\d+){1,4}(?:[._\-]?(?:alpha|beta|rc|prod)\d*)?)(?![0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val MOD_HINT_RE = Regex(
        """(?:(?<![A-Za-z])mod(?![A-Za-z])|мод|модификация|patch|патч|patched|crack|(?<![A-Za-z])pro(?![A-Za-z])|premium|unlocked|(?<![A-Za-z])lite(?![A-Za-z])|clone|клон|revanced|adfree|noads|repack|репак|(?<![A-Za-z])vip(?![A-Za-z]))""",
        RegexOption.IGNORE_CASE
    )
    private val POST_TYPE_LINE_RE = Regex("""^\s*тип\s*:\s*(.+?)\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    private val POST_VERSION_LINE_RE = Regex("""^\s*версия\s*:\s*(.+?)\s*$""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    private val POST_ORIGINAL_TYPE_RE = Regex(
        """^(?:новая\s+версия|оригинал|официальная|релиз|обновление|new\s+version|original|official|beta|бета|alpha|альфа|тестовая|test|pre[\s-]?release|prerelease|rc|canary|nightly)(?=$|[\s.,;:/(\-])""",
        RegexOption.IGNORE_CASE
    )
    private val POST_BODY_MOD_RE = Regex(
        """(?:(?<![A-Za-z])unlock(?:ed)?(?![A-Za-z])|(?<![A-Za-z])patched(?![A-Za-z])|(?<![A-Za-z])revanced(?![A-Za-z])|(?<![A-Za-z])adfree(?![A-Za-z])|(?<![A-Za-z])noads(?![A-Za-z])|(?<![A-Za-z])mod\s+by\b|автор\s+мода|мод\s+от|особенности\s+мода|описание\s+мода|информация\s+о\s+моде|разблокирован\w*|удалена\s+реклама|вырезана\s+реклама|без\s+рекламы)""",
        RegexOption.IGNORE_CASE
    )
    private val ABI_HINT_RE = Regex("""(arm64-v8a|arm64|armeabi-v7a|armeabi|x86_64|x86|universal|noarch)""", RegexOption.IGNORE_CASE)
    private val SIZE_RE = Regex("""([\d.,]+)\s*(Б|КБ|МБ|ГБ|B|KB|MB|GB)\b""", RegexOption.IGNORE_CASE)
    private val SPLIT_ARCHIVE_PART_RE = Regex("""(?:\.part\d+\.rar|\.(?:apk|apks|xapk|apkm|zip|rar)\.\d{3}|\.(?:z|r)\d{2})$""", RegexOption.IGNORE_CASE)
    private val NON_APK_ARCHIVE_RE = Regex("""(?:^|[._\-\s(])(?:obb|cache|кэш|кеш|backup|бэкап|themes?|icons?|fonts?|configs?|presets?|logs?|crash|dump|screenshots?|docs?|manual|twrp|magisk|recovery|firmware|kernel)(?=$|[._\-\s)])""", RegexOption.IGNORE_CASE)
    private val ARCHIVE_SPOILER_TITLES = listOf(
        "прошлые версии", "предыдущие версии", "старые версии", "архив",
        "скриншоты", "история версий", "old versions", "previous versions",
        "screenshots", "changelog"
    )
}
