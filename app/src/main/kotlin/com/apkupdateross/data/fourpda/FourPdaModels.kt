package com.apkupdateross.data.fourpda

data class FourPdaTopicBinding(
    val packageName: String = "",
    val topicId: Long = 0L,
    val topicTitle: String = "",
    val fileFilter: String = "",
    val excluded: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun normalized(): FourPdaTopicBinding = if (excluded) {
        copy(
            packageName = packageName.trim(),
            topicId = 0L,
            topicTitle = "",
            fileFilter = "",
            excluded = true
        )
    } else {
        copy(
            packageName = packageName.trim(),
            topicTitle = topicTitle.trim(),
            fileFilter = fileFilter.trim(),
            excluded = false
        )
    }
}

enum class FourPdaBuildPreference {
    ASK,
    ORIGINALS,
    MODS;

    companion object {
        fun fromIndex(index: Int): FourPdaBuildPreference =
            entries.getOrElse(index) { ASK }
    }
}

data class FourPdaCrawlerAttachment(
    val attachId: Long = 0L,
    val fileName: String = "",
    val downloadUrl: String = "",
    val sizeBytes: Long = 0L,
    val uploadedAt: String = "",
    val postId: Long = 0L,
    val version: String = "",
    val isMod: Boolean = false,
    val abi: String = "",
    val partUrls: List<String> = emptyList(),
    val packageName: String = "",
    val versionCode: Long = 0L,
    val minSdk: Int = 0,
    val sha256: String = "",
    val verifiedReports: Int = 0,
    val releaseType: String = ""
)

data class FourPdaCrawlerReleaseLink(
    val postId: Long = 0L,
    val version: String = "",
    val label: String = "",
    val url: String = "",
    val isMod: Boolean = false
)

data class FourPdaCrawlerTopic(
    val topicId: Long = 0L,
    val forumId: Long = 0L,
    val title: String = "",
    val description: String = "",
    val headerVersion: String = "",
    val latestVersion: String = "",
    val iconUrl: String = "",
    val topicUrl: String = "",
    val packageNames: List<String> = emptyList(),
    val releaseLinks: List<FourPdaCrawlerReleaseLink> = emptyList(),
    val attachments: List<FourPdaCrawlerAttachment> = emptyList(),
    val crawlSource: String = "",
    val status: String = "",
    val lastCheckedAt: Long = 0L,
    val updatedAt: Long = 0L
)

data class FourPdaCrowdsourceReleaseLinkItem(
    val postId: Long,
    val version: String = "",
    val label: String = "",
    val isMod: Boolean = false
)

data class FourPdaCrowdsourceAttachmentItem(
    val attachId: Long,
    val fileName: String,
    val sizeBytes: Long = 0L,
    val uploadedAt: String = "",
    val postId: Long = 0L,
    val version: String = "",
    val isMod: Boolean = false,
    val abi: String = "",
    val partUrls: List<String> = emptyList()
)

data class FourPdaCrowdsourceTopicRequest(
    val topicId: Long,
    val forumId: Long = 0L,
    val title: String,
    val headerVersion: String = "",
    val latestVersion: String = "",
    val iconUrl: String = "",
    val packageNames: List<String> = emptyList(),
    val releaseLinks: List<FourPdaCrowdsourceReleaseLinkItem> = emptyList(),
    val attachments: List<FourPdaCrowdsourceAttachmentItem> = emptyList()
)

data class FourPdaCrowdsourceFileRequest(
    val attachId: Long,
    val packageName: String,
    val versionName: String = "",
    val versionCode: Long = 0L,
    val topicId: Long = 0L,
    val postId: Long = 0L,
    val minSdk: Int = 0,
    val fileSize: Long = 0L,
    val sha256: String = "",
    val abi: String = ""
)

data class FourPdaCrowdsourceLinkRequest(
    val packageName: String,
    val topicId: Long
)

data class FourPdaCrowdsourceExcludeRequest(
    val packageName: String
)

data class FourPdaUpdateAppItem(
    val packageName: String,
    val appName: String = "",
    val version: String = "",
    val versionCode: Long = 0L
)

data class FourPdaUpdatesRequest(
    val packages: List<String>,
    val apps: List<FourPdaUpdateAppItem> = emptyList()
)

data class FourPdaUpdatesResponse(
    val matches: Map<String, List<FourPdaCrawlerTopic>> = emptyMap(),
    val matchedCount: Int = 0
)

data class FourPdaSearchResponse(
    val query: String = "",
    val items: List<FourPdaCrawlerTopic> = emptyList(),
    val total: Int = 0
)

data class FourPdaMatchQueryItem(
    val packageName: String,
    val appName: String = ""
)

data class FourPdaMatchRequest(
    val items: List<FourPdaMatchQueryItem>,
    val autoBind: Boolean = true
)

data class FourPdaMatchResultItem(
    val packageName: String = "",
    val status: String = "",
    val alreadyIndexed: Boolean = false,
    val confidence: String = "",
    val matchedTopic: FourPdaCrawlerTopic? = null,
    val candidates: List<FourPdaCrawlerTopic> = emptyList()
)

data class FourPdaMatchResponse(
    val results: List<FourPdaMatchResultItem> = emptyList(),
    val matchedCount: Int = 0
)

data class FourPdaBindAllProgress(
    val phase: String = "checking_db", // checking_db | matching_4pda | done
    val totalApps: Int = 0,
    val checkedApps: Int = 0,
    val alreadyInDbCount: Int = 0,
    val newlyMatchedCount: Int = 0,
    val skippedCount: Int = 0,
    val currentAppName: String = ""
)

data class FourPdaPostResponse(
    val postId: Long = 0L,
    val version: String = "",
    val whatsNew: String = "",
    val attachments: List<FourPdaCrawlerAttachment> = emptyList(),
    val fetchedAt: Long = 0L
)

data class FourPdaHealthResponse(
    val status: String = "",
    val version: String = "",
    val index: FourPdaHealthIndex = FourPdaHealthIndex()
)

data class FourPdaHealthIndex(
    val activeTopics: Int = 0,
    val pendingTopics: Int = 0,
    val indexedPackages: Int = 0,
    val trackedForums: Int = 0,
    val crowdsourcedFiles: Int = 0,
    val crowdsourcedLinks: Int = 0
)

data class FourPdaAuthChallenge(
    val captchaTime: String,
    val captchaSig: String,
    val captchaImageUrl: String,
    val captchaImageBytes: ByteArray = ByteArray(0),
    val sessionCookies: String = ""
)

sealed interface FourPdaLoginResult {
    data class Success(val memberId: String) : FourPdaLoginResult
    data class Failure(
        val message: String,
        val refreshedChallenge: FourPdaAuthChallenge? = null
    ) : FourPdaLoginResult
}
