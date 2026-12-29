package com.apkupdateross.repository

import android.net.Uri
import android.os.Build
import android.util.Log
import com.apkupdateross.data.fourpda.FourPdaBindAllProgress
import com.apkupdateross.data.fourpda.FourPdaBuildPreference
import com.apkupdateross.data.fourpda.FourPdaCrawlerAttachment
import com.apkupdateross.data.fourpda.FourPdaCrawlerReleaseLink
import com.apkupdateross.data.fourpda.FourPdaCrawlerTopic
import com.apkupdateross.data.fourpda.FourPdaCrowdsourceAttachmentItem
import com.apkupdateross.data.fourpda.FourPdaCrowdsourceExcludeRequest
import com.apkupdateross.data.fourpda.FourPdaCrowdsourceFileRequest
import com.apkupdateross.data.fourpda.FourPdaCrowdsourceLinkRequest
import com.apkupdateross.data.fourpda.FourPdaCrowdsourceReleaseLinkItem
import com.apkupdateross.data.fourpda.FourPdaCrowdsourceTopicRequest
import com.apkupdateross.data.fourpda.FourPdaHealthResponse
import com.apkupdateross.data.fourpda.FourPdaMatchQueryItem
import com.apkupdateross.data.fourpda.FourPdaMatchRequest
import com.apkupdateross.data.fourpda.FourPdaMatchResponse
import com.apkupdateross.data.fourpda.FourPdaMatchResultItem
import com.apkupdateross.data.fourpda.FourPdaPostResponse
import com.apkupdateross.data.fourpda.FourPdaSearchResponse
import com.apkupdateross.data.fourpda.FourPdaTopicBinding
import com.apkupdateross.data.fourpda.FourPdaUpdateAppItem
import com.apkupdateross.data.fourpda.FourPdaUpdatesRequest
import com.apkupdateross.data.fourpda.FourPdaUpdatesResponse
import com.apkupdateross.data.ui.AppInstalled
import com.apkupdateross.data.ui.AppUpdate
import com.apkupdateross.data.ui.DownloadChoice
import com.apkupdateross.data.ui.FourPdaSource
import com.apkupdateross.data.ui.Link
import com.apkupdateross.data.ui.ReleaseType
import com.apkupdateross.prefs.Prefs
import com.apkupdateross.util.AbiMatcher
import com.apkupdateross.util.AppUserAgent
import com.apkupdateross.util.FourPdaSession
import com.apkupdateross.util.filterVersionTag
import com.google.gson.Gson
import io.github.g00fy2.versioncompare.Version
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class FourPdaRepository(
    client: OkHttpClient,
    private val gson: Gson,
    private val prefs: Prefs,
    private val session: FourPdaSession
) {
    private val apiClient = client.newBuilder()
        .cache(null)
        .build()

    private val matchClient = client.newBuilder()
        .cache(null)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .build()

    private val postNotesCache = ConcurrentHashMap<Long, String>()
    private val directTopicCache = ConcurrentHashMap<Long, Pair<Long, FourPdaCrawlerTopic>>()
    private val directTopicLimiter = Semaphore(1)
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isMetadataSharingEnabled(): Boolean = prefs.fourPdaShareMetadata.get()

    private fun isCrowdsourcedTopicStale(topic: FourPdaCrawlerTopic): Boolean {
        if (!topic.crawlSource.equals("crowdsource", ignoreCase = true)) return false
        if (topic.lastCheckedAt <= 0L) return true
        val nowSec = System.currentTimeMillis() / 1000L
        return (nowSec - topic.lastCheckedAt) > CROWDSOURCE_TOPIC_REFRESH_SEC
    }

    suspend fun updates(apps: List<AppInstalled>) = flow {
        val baseUrl = DEFAULT_SERVER_URL
        if (apps.isEmpty()) {
            emit(emptyList())
            return@flow
        }

        val manualBindings = prefs.fourPdaTopicBindings.get()
        val eligibleApps = apps.filter { manualBindings[it.packageName]?.excluded != true }
        if (eligibleApps.isEmpty()) {
            emit(emptyList())
            return@flow
        }
        val preference = FourPdaBuildPreference.fromIndex(prefs.fourPdaBuildPreference.get())
        val loggedIn = session.isLoggedIn()

        val bulkMatches: Map<String, List<FourPdaCrawlerTopic>> = withContext(Dispatchers.IO) {
            fetchBulkUpdates(baseUrl, eligibleApps)
        }

        // Fetch any manually bound topics that weren't already present in bulkMatches
        val manualTopicsByPkg = mutableMapOf<String, FourPdaCrawlerTopic>()
        val manualEntries = eligibleApps.mapNotNull { app ->
            val binding = manualBindings[app.packageName]
            if (binding != null && !binding.excluded && binding.topicId > 0L) app to binding else null
        }
        if (manualEntries.isNotEmpty()) {
            val limiter = Semaphore(4)
            coroutineScope {
                manualEntries.map { (app, binding) ->
                    async(Dispatchers.IO) {
                        val fromBulk = bulkMatches[app.packageName.lowercase(Locale.ROOT)]
                            ?.firstOrNull { it.topicId == binding.topicId }
                        val candidate = if (fromBulk != null && fromBulk.status == "active") {
                            200 to fromBulk
                        } else {
                            limiter.withPermit { fetchTopicWithStatus(baseUrl, binding.topicId, refresh = false) }
                        }
                        val (code, serverTopic) = candidate
                        val resolved = when {
                            serverTopic != null && serverTopic.status == "active" && !isCrowdsourcedTopicStale(serverTopic) ->
                                serverTopic
                            loggedIn && (
                                serverTopic == null ||
                                    serverTopic.status == "auth_required" ||
                                    code == 403 ||
                                    code == 404 ||
                                    isCrowdsourcedTopicStale(serverTopic)
                                ) ->
                                directTopicLimiter.withPermit {
                                    fetchTopicDirectFromFourPda(binding.topicId) ?: serverTopic
                                }
                            serverTopic != null && serverTopic.status == "active" -> serverTopic
                            else -> null
                        }
                        if (resolved != null && resolved.status == "active") app.packageName to resolved else null
                    }
                }.awaitAll().filterNotNull().forEach { (pkg, topic) ->
                    manualTopicsByPkg[pkg] = topic
                }
            }
        }

        val abis = Build.SUPPORTED_ABIS.toList()
        val appNamesByPackage = eligibleApps.associate { it.packageName.lowercase(Locale.ROOT) to it.name }
        val updates = mutableListOf<AppUpdate>()

        for (app in eligibleApps) {
            val binding = manualBindings[app.packageName]
            val topic = manualTopicsByPkg[app.packageName]
                ?: bulkMatches[app.packageName.lowercase(Locale.ROOT)]?.firstOrNull()
                ?: continue

            val fileFilter = binding?.fileFilter.orEmpty()
            val isMultiPackageTopic = topic.packageNames
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() }
                .distinct()
                .size > 1
            val scopedAttachments = if (fileFilter.isBlank() && isMultiPackageTopic) {
                scopeMultiPackageTopicAttachments(
                    attachments = topic.attachments,
                    targetPackageName = app.packageName,
                    targetAppName = app.name,
                    topicPackageNames = topic.packageNames,
                    topicTitle = topic.title,
                    knownAppNamesByPackage = appNamesByPackage
                )
            } else {
                topic.attachments
            }

            val attachment = selectFourPdaCrawlerAttachment(
                attachments = scopedAttachments,
                supportedAbis = abis,
                preference = preference,
                fileFilter = fileFilter
            ) ?: continue

            val candidateVersion = if (isMultiPackageTopic) {
                attachment.version.trim()
            } else {
                sequenceOf(
                    attachment.version,
                    topic.latestVersion,
                    topic.headerVersion
                ).firstOrNull { it.isNotBlank() }.orEmpty()
            }

            val matchedVersion = evaluateFourPdaUpdateCandidate(
                candidateVersion = candidateVersion,
                installedVersion = app.version,
                remoteVersionCode = attachment.versionCode,
                installedVersionCode = app.versionCode
            ) ?: continue

            val matchingLink = if (attachment.postId > 0L) {
                topic.releaseLinks.firstOrNull { it.postId == attachment.postId }
            } else null

            val releaseType = detectFourPdaReleaseType(
                version = candidateVersion,
                fileName = attachment.fileName,
                releaseLabel = matchingLink?.label.orEmpty(),
                releaseVersion = matchingLink?.version.orEmpty(),
                serverReleaseType = attachment.releaseType
            )
            if (!shouldInclude(releaseType)) continue

            val link: Link = if (loggedIn && attachment.downloadUrl.startsWith("https://", ignoreCase = true)) {
                Link.Url(
                    link = attachment.downloadUrl,
                    size = attachment.sizeBytes,
                    expectedPackageName = app.packageName,
                    sha256 = attachment.sha256.takeIf { it.isNotBlank() },
                    partUrls = attachment.partUrls.orEmpty(),
                    fourPdaTopicId = topic.topicId,
                    fourPdaAttachId = attachment.attachId,
                    fourPdaPostId = attachment.postId
                )
            } else {
                Link.Empty
            }

            val releaseUrl = if (attachment.postId > 0L) {
                "https://4pda.to/forum/index.php?showtopic=${topic.topicId}&view=findpost&p=${attachment.postId}"
            } else {
                topic.topicUrl.ifBlank { "https://4pda.to/forum/index.php?showtopic=${topic.topicId}" }
            }

            val choices = if (loggedIn && preference == FourPdaBuildPreference.ASK) {
                buildFourPdaDownloadChoices(
                    attachments = scopedAttachments,
                    supportedAbis = abis,
                    expectedPackageName = app.packageName,
                    topicId = topic.topicId,
                    fileFilter = fileFilter
                )
            } else {
                emptyList()
            }

            val update = AppUpdate(
                name = app.name.ifBlank { topic.title },
                packageName = app.packageName,
                version = matchedVersion,
                oldVersion = app.version,
                versionCode = attachment.versionCode,
                oldVersionCode = app.versionCode,
                source = FourPdaSource,
                iconUri = topic.iconUrl.takeIf(String::isNotBlank)?.let(Uri::parse) ?: app.iconUri,
                link = link,
                sourceUrl = topic.topicUrl.ifBlank { "https://4pda.to/forum/index.php?showtopic=${topic.topicId}" },
                releaseUrl = releaseUrl,
                whatsNew = "",
                total = attachment.sizeBytes,
                releaseType = releaseType,
                downloadChoices = choices
            )
            updates.add(update)
        }

        emit(updates)
    }.catch { error ->
        if (error is CancellationException) throw error
        Log.e(TAG, "Error checking 4PDA updates", error)
        throw error
    }

    suspend fun search(text: String) = flow {
        val query = text.trim()
        val baseUrl = DEFAULT_SERVER_URL
        if (query.isEmpty()) {
            emit(Result.success(emptyList()))
            return@flow
        }

        val preference = FourPdaBuildPreference.fromIndex(prefs.fourPdaBuildPreference.get())
        val loggedIn = session.isLoggedIn()
        val abis = Build.SUPPORTED_ABIS.toList()

        val topics = withContext(Dispatchers.IO) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val body = getJson("$baseUrl/api/v1/search?q=$encoded&limit=$MAX_SEARCH_RESULTS")
            val fromServer = gson.fromJson(body, FourPdaSearchResponse::class.java)?.items.orEmpty()
            if (fromServer.isEmpty() && parseFourPdaTopicId(query) != null) {
                listOfNotNull(detectTopic(query))
            } else {
                fromServer
            }
        }

        val results = topics.mapNotNull { topic ->
            val attachment = selectFourPdaCrawlerAttachment(
                attachments = topic.attachments,
                supportedAbis = abis,
                preference = preference
            )
            val version = sequenceOf(
                attachment?.version.orEmpty(),
                topic.latestVersion,
                topic.headerVersion
            ).firstOrNull { it.isNotBlank() }.orEmpty()

            val matchingLink = if (attachment != null && attachment.postId > 0L) {
                topic.releaseLinks.firstOrNull { it.postId == attachment.postId }
            } else null
            val releaseType = detectFourPdaReleaseType(
                version = version,
                fileName = attachment?.fileName.orEmpty(),
                releaseLabel = matchingLink?.label.orEmpty(),
                releaseVersion = matchingLink?.version.orEmpty(),
                serverReleaseType = attachment?.releaseType.orEmpty()
            )
            if (!shouldInclude(releaseType)) return@mapNotNull null

            val packageName = topic.packageNames.firstOrNull() ?: "fourpda.topic.${topic.topicId}"
            val link: Link = if (loggedIn && attachment != null && attachment.downloadUrl.startsWith("https://", ignoreCase = true)) {
                Link.Url(
                    link = attachment.downloadUrl,
                    size = attachment.sizeBytes,
                    expectedPackageName = attachment.packageName.ifBlank { topic.packageNames.firstOrNull().orEmpty() }.takeIf { it.isNotBlank() },
                    sha256 = attachment.sha256.takeIf { it.isNotBlank() },
                    partUrls = attachment.partUrls.orEmpty(),
                    fourPdaTopicId = topic.topicId,
                    fourPdaAttachId = attachment.attachId,
                    fourPdaPostId = attachment.postId
                )
            } else {
                Link.Empty
            }

            val topicUrl = topic.topicUrl.ifBlank { "https://4pda.to/forum/index.php?showtopic=${topic.topicId}" }
            val releaseUrl = if (attachment != null && attachment.postId > 0L) {
                "https://4pda.to/forum/index.php?showtopic=${topic.topicId}&view=findpost&p=${attachment.postId}"
            } else {
                topicUrl
            }

            val choices = if (loggedIn && preference == FourPdaBuildPreference.ASK) {
                buildFourPdaDownloadChoices(
                    attachments = topic.attachments,
                    supportedAbis = abis,
                    expectedPackageName = topic.packageNames.firstOrNull(),
                    topicId = topic.topicId
                )
            } else {
                emptyList()
            }

            AppUpdate(
                name = topic.title.ifBlank { "4PDA #${topic.topicId}" },
                packageName = packageName,
                version = version.ifBlank { "4PDA" },
                oldVersion = "?",
                versionCode = attachment?.versionCode ?: 0L,
                oldVersionCode = 0L,
                source = FourPdaSource,
                iconUri = topic.iconUrl.takeIf(String::isNotBlank)?.let(Uri::parse) ?: Uri.EMPTY,
                link = link,
                sourceUrl = topicUrl,
                releaseUrl = releaseUrl,
                whatsNew = "",
                total = attachment?.sizeBytes ?: 0L,
                releaseType = releaseType,
                downloadChoices = choices
            )
        }

        emit(Result.success(results.distinctBy { it.packageName.lowercase(Locale.ROOT) }))
    }.catch { error ->
        if (error is CancellationException) throw error
        Log.e(TAG, "Error searching 4PDA crawler", error)
        emit(Result.failure(error))
    }

    suspend fun loadPostNotes(postId: Long): String? = withContext(Dispatchers.IO) {
        if (postId <= 0L) return@withContext null
        postNotesCache[postId]?.let { cached ->
            return@withContext cached.takeIf { it.isNotBlank() }
        }
        val notes = runCatching { fetchPost(DEFAULT_SERVER_URL, postId)?.whatsNew?.trim().orEmpty() }.getOrDefault("")
        if (notes.isNotBlank()) {
            postNotesCache[postId] = notes
            notes
        } else {
            null
        }
    }

    suspend fun detectTopic(input: String): FourPdaCrawlerTopic? = withContext(Dispatchers.IO) {
        val topicId = parseFourPdaTopicId(input) ?: return@withContext null
        val (code, serverTopic) = fetchTopicWithStatus(DEFAULT_SERVER_URL, topicId, refresh = false)
        if (serverTopic != null && serverTopic.status == "active" && !isCrowdsourcedTopicStale(serverTopic)) {
            return@withContext serverTopic
        }
        val shouldTryDirect = session.isLoggedIn() || code == 404 || code == 0
        if (shouldTryDirect) {
            directTopicLimiter.withPermit {
                fetchTopicDirectFromFourPda(topicId)
            }?.let { return@withContext it }
        }
        serverTopic?.takeIf { it.status == "active" }
    }

    suspend fun searchTopics(query: String, limit: Int = 15): List<FourPdaCrawlerTopic> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext emptyList()
        runCatching {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val body = getJson("$DEFAULT_SERVER_URL/api/v1/search?q=$encoded&limit=${limit.coerceIn(1, 30)}")
            gson.fromJson(body, FourPdaSearchResponse::class.java)?.items.orEmpty()
        }.getOrDefault(emptyList())
    }

    suspend fun matchSinglePackage(
        packageName: String,
        appName: String
    ): FourPdaMatchResultItem? = withContext(Dispatchers.IO) {
        val pkg = packageName.trim()
        if (pkg.isBlank()) return@withContext null
        runCatching {
            val resp = callMatchEndpoint(
                items = listOf(FourPdaMatchQueryItem(packageName = pkg, appName = appName.trim())),
                autoBind = false
            )
            resp.results.firstOrNull()
        }.getOrNull()
    }

    suspend fun bindAllApps(
        apps: List<AppInstalled>,
        existingBindings: Map<String, FourPdaTopicBinding>,
        onProgress: (FourPdaBindAllProgress) -> Unit
    ): FourPdaBindAllProgress = withContext(Dispatchers.IO) {
        val uniqueApps = apps
            .filter { !it.ignored && it.packageName.isNotBlank() }
            .distinctBy { it.packageName.lowercase(Locale.ROOT) }
        val total = uniqueApps.size
        if (total == 0) {
            val emptyDone = FourPdaBindAllProgress(phase = "done")
            onProgress(emptyDone)
            return@withContext emptyDone
        }

        onProgress(FourPdaBindAllProgress(phase = "checking_db", totalApps = total))

        val excludedCount = uniqueApps.count { existingBindings[it.packageName]?.excluded == true }
        val nonExcludedApps = uniqueApps.filter { existingBindings[it.packageName]?.excluded != true }

        // Phase 1: check all non-excluded package names against crawler DB in bulk (0 4PDA requests)
        val dbMatches = if (nonExcludedApps.isNotEmpty()) {
            fetchBulkUpdates(DEFAULT_SERVER_URL, nonExcludedApps)
        } else {
            emptyMap()
        }

        var alreadyInDb = 0
        var newlyMatched = 0
        var skipped = excludedCount
        val missingForSearch = mutableListOf<AppInstalled>()

        for (app in nonExcludedApps) {
            currentCoroutineContext().ensureActive()
            val pkgLow = app.packageName.lowercase(Locale.ROOT)
            if (!dbMatches[pkgLow].isNullOrEmpty()) {
                alreadyInDb++
                continue
            }
            val localBinding = existingBindings[app.packageName]
            if (localBinding != null && !localBinding.excluded && localBinding.topicId > 0L) {
                val linkedOk = submitManualLinkSync(app.packageName, localBinding.topicId)
                if (linkedOk) {
                    newlyMatched++
                } else {
                    skipped++
                }
            } else {
                missingForSearch.add(app)
            }
        }

        var checked = alreadyInDb + newlyMatched + skipped
        onProgress(
            FourPdaBindAllProgress(
                phase = if (missingForSearch.isEmpty()) "done" else "matching_4pda",
                totalApps = total,
                checkedApps = checked,
                alreadyInDbCount = alreadyInDb,
                newlyMatchedCount = newlyMatched,
                skippedCount = skipped,
                currentAppName = missingForSearch.firstOrNull()?.name.orEmpty()
            )
        )

        // Phase 2: live 4PDA search & auto-bind ONLY for packages absent from crawler DB
        missingForSearch.chunked(6).forEach { chunk ->
            currentCoroutineContext().ensureActive()
            onProgress(
                FourPdaBindAllProgress(
                    phase = "matching_4pda",
                    totalApps = total,
                    checkedApps = checked,
                    alreadyInDbCount = alreadyInDb,
                    newlyMatchedCount = newlyMatched,
                    skippedCount = skipped,
                    currentAppName = chunk.first().name
                )
            )
            val resp = runCatching {
                callMatchEndpoint(
                    items = chunk.map { FourPdaMatchQueryItem(packageName = it.packageName, appName = it.name) },
                    autoBind = true
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                Log.w(TAG, "Batch /api/v1/match chunk failed: ${err.message}")
            }.getOrNull()

            if (resp == null) {
                skipped += chunk.size
            } else {
                val byPkg = resp.results.associateBy { it.packageName.lowercase(Locale.ROOT) }
                for (app in chunk) {
                    val item = byPkg[app.packageName.lowercase(Locale.ROOT)]
                    if (item == null || item.matchedTopic == null) {
                        skipped++
                    } else if (item.alreadyIndexed) {
                        alreadyInDb++
                    } else if (item.status == "matched") {
                        newlyMatched++
                    } else {
                        skipped++
                    }
                }
            }
            checked += chunk.size
            onProgress(
                FourPdaBindAllProgress(
                    phase = "matching_4pda",
                    totalApps = total,
                    checkedApps = checked,
                    alreadyInDbCount = alreadyInDb,
                    newlyMatchedCount = newlyMatched,
                    skippedCount = skipped,
                    currentAppName = chunk.last().name
                )
            )
        }

        val finalState = FourPdaBindAllProgress(
            phase = "done",
            totalApps = total,
            checkedApps = total,
            alreadyInDbCount = alreadyInDb,
            newlyMatchedCount = newlyMatched,
            skippedCount = skipped
        )
        onProgress(finalState)
        finalState
    }

    private fun callMatchEndpoint(
        items: List<FourPdaMatchQueryItem>,
        autoBind: Boolean
    ): FourPdaMatchResponse {
        val payload = gson.toJson(FourPdaMatchRequest(items = items, autoBind = autoBind))
        val httpRequest = Request.Builder()
            .url("$DEFAULT_SERVER_URL/api/v1/match")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()
        matchClient.newCall(httpRequest).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("4PDA crawler match returned HTTP ${resp.code}")
            }
            val body = resp.body.string()
            return gson.fromJson(body, FourPdaMatchResponse::class.java) ?: FourPdaMatchResponse()
        }
    }

    private fun submitManualLinkSync(packageName: String, topicId: Long): Boolean {
        val pkg = packageName.trim()
        if (pkg.isBlank() || topicId <= 0L) return false
        return runCatching {
            val payload = gson.toJson(FourPdaCrowdsourceLinkRequest(packageName = pkg, topicId = topicId))
            val httpRequest = Request.Builder()
                .url("$DEFAULT_SERVER_URL/api/v1/crowdsource/link")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .build()
            apiClient.newCall(httpRequest).execute().use { resp -> resp.isSuccessful }
        }.getOrDefault(false)
    }

    fun submitCrowdsourcedFileAsync(request: FourPdaCrowdsourceFileRequest) {
        if (!prefs.fourPdaShareMetadata.get()) return
        if (request.attachId <= 0L || request.packageName.isBlank()) return
        backgroundScope.launch {
            runCatching {
                val payload = gson.toJson(request)
                val httpRequest = Request.Builder()
                    .url("$DEFAULT_SERVER_URL/api/v1/crowdsource/file")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .build()
                apiClient.newCall(httpRequest).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.d(TAG, "Crowdsource file report returned HTTP ${resp.code}")
                    }
                }
            }.onFailure { err ->
                Log.d(TAG, "Crowdsource file report skipped: ${err.message}")
            }
        }
    }

    fun submitManualLinkAsync(packageName: String, topicId: Long) {
        if (!prefs.fourPdaShareMetadata.get()) return
        val pkg = packageName.trim()
        if (pkg.isBlank() || topicId <= 0L) return
        backgroundScope.launch {
            runCatching {
                val payload = gson.toJson(FourPdaCrowdsourceLinkRequest(packageName = pkg, topicId = topicId))
                val httpRequest = Request.Builder()
                    .url("$DEFAULT_SERVER_URL/api/v1/crowdsource/link")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .build()
                apiClient.newCall(httpRequest).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.d(TAG, "Crowdsource link report returned HTTP ${resp.code}")
                    }
                }
            }.onFailure { err ->
                Log.d(TAG, "Crowdsource link report skipped: ${err.message}")
            }
        }
    }

    fun submitExcludedPackageAsync(packageName: String) {
        if (!prefs.fourPdaShareMetadata.get()) return
        val pkg = packageName.trim()
        if (pkg.isBlank()) return
        backgroundScope.launch {
            runCatching {
                val payload = gson.toJson(FourPdaCrowdsourceExcludeRequest(packageName = pkg))
                val httpRequest = Request.Builder()
                    .url("$DEFAULT_SERVER_URL/api/v1/crowdsource/exclude")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .build()
                apiClient.newCall(httpRequest).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.d(TAG, "Crowdsource exclude report returned HTTP ${resp.code}")
                    }
                }
            }.onFailure { err ->
                Log.d(TAG, "Crowdsource exclude report skipped: ${err.message}")
            }
        }
    }

    fun submitCrowdsourcedTopicAsync(topic: FourPdaCrawlerTopic) {
        if (!prefs.fourPdaShareMetadata.get()) return
        if (topic.topicId <= 0L || topic.title.isBlank()) return
        if (topic.attachments.isEmpty() && topic.releaseLinks.isEmpty()) return
        backgroundScope.launch {
            runCatching {
                val req = FourPdaCrowdsourceTopicRequest(
                    topicId = topic.topicId,
                    forumId = topic.forumId,
                    title = topic.title,
                    headerVersion = topic.headerVersion,
                    latestVersion = topic.latestVersion,
                    iconUrl = topic.iconUrl,
                    packageNames = topic.packageNames,
                    releaseLinks = topic.releaseLinks.map {
                        FourPdaCrowdsourceReleaseLinkItem(
                            postId = it.postId,
                            version = it.version,
                            label = it.label,
                            isMod = it.isMod
                        )
                    },
                    attachments = topic.attachments.map {
                        FourPdaCrowdsourceAttachmentItem(
                            attachId = it.attachId,
                            fileName = it.fileName,
                            sizeBytes = it.sizeBytes,
                            uploadedAt = it.uploadedAt,
                            postId = it.postId,
                            version = it.version,
                            isMod = it.isMod,
                            abi = it.abi,
                            partUrls = it.partUrls
                        )
                    }
                )
                val payload = gson.toJson(req)
                val httpRequest = Request.Builder()
                    .url("$DEFAULT_SERVER_URL/api/v1/crowdsource/topic")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .build()
                apiClient.newCall(httpRequest).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.d(TAG, "Crowdsource topic report returned HTTP ${resp.code}")
                    }
                }
            }.onFailure { err ->
                Log.d(TAG, "Crowdsource topic report skipped: ${err.message}")
            }
        }
    }

    suspend fun checkServerHealth(): Result<FourPdaHealthResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = getJson("$DEFAULT_SERVER_URL/health")
                gson.fromJson(body, FourPdaHealthResponse::class.java)
                    ?: throw IOException("Empty response")
            }
        }

    private fun fetchBulkUpdates(baseUrl: String, apps: List<AppInstalled>): Map<String, List<FourPdaCrawlerTopic>> {
        val result = LinkedHashMap<String, List<FourPdaCrawlerTopic>>()
        apps.distinctBy { it.packageName.lowercase(Locale.ROOT) }.chunked(400).forEach { chunk ->
            val payload = gson.toJson(
                FourPdaUpdatesRequest(
                    packages = chunk.map { it.packageName },
                    apps = chunk.map {
                        FourPdaUpdateAppItem(
                            packageName = it.packageName,
                            appName = it.name,
                            version = it.version,
                            versionCode = it.versionCode
                        )
                    }
                )
            )
            val request = Request.Builder()
                .url("$baseUrl/api/v1/updates")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .build()
            apiClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("4PDA crawler returned HTTP ${response.code}")
                }
                val body = response.body.string()
                val parsed = gson.fromJson(body, FourPdaUpdatesResponse::class.java)
                parsed?.matches?.forEach { (pkg, topics) ->
                    result[pkg.lowercase(Locale.ROOT)] = topics
                }
            }
        }
        return result
    }

    private fun fetchTopicWithStatus(baseUrl: String, topicId: Long, refresh: Boolean): Pair<Int, FourPdaCrawlerTopic?> {
        val url = "$baseUrl/api/v1/topics/$topicId" + if (refresh) "?refresh=true" else ""
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            apiClient.newCall(request).execute().use { response ->
                val code = response.code
                if (!response.isSuccessful) return@use code to null
                val body = response.body.string()
                code to gson.fromJson(body, FourPdaCrawlerTopic::class.java)
            }
        }.getOrElse { 0 to null }
    }

    private fun fetchTopicDirectFromFourPda(topicId: Long): FourPdaCrawlerTopic? {
        val nowMs = System.currentTimeMillis()
        directTopicCache[topicId]?.let { (cachedAt, cachedTopic) ->
            if (nowMs - cachedAt < DIRECT_TOPIC_CACHE_TTL_MS) {
                return cachedTopic
            }
        }

        val topicUrl = "https://4pda.to/forum/index.php?showtopic=$topicId"
        val html = fetchFourPdaHtml(topicUrl) ?: return null
        val parsed = FourPdaTopicHtmlParser.parseTopicPage(html, topicId)
        var topic = parsed.topic ?: return null

        // If header links to a release post rather than listing inline APK attachments,
        // fetch the newest release post (max 1 extra request) so direct closed-section bindings have APK links.
        if (topic.attachments.isEmpty() && topic.releaseLinks.isNotEmpty()) {
            val latestLink = topic.releaseLinks.maxByOrNull { it.postId }
            if (latestLink != null && latestLink.postId > 0L) {
                val postHtml = fetchFourPdaHtml(
                    "https://4pda.to/forum/index.php?act=findpost&pid=${latestLink.postId}"
                )
                val post = postHtml?.let { FourPdaTopicHtmlParser.parsePostPage(it, latestLink.postId) }
                if (post != null && post.attachments.isNotEmpty()) {
                    val bestVer = post.version.ifBlank { topic.latestVersion }.ifBlank { topic.headerVersion }
                    topic = topic.copy(
                        latestVersion = bestVer,
                        attachments = post.attachments
                    )
                    if (post.whatsNew.isNotBlank()) {
                        postNotesCache[post.postId] = post.whatsNew
                    }
                }
            }
        }

        directTopicCache[topicId] = nowMs to topic
        submitCrowdsourcedTopicAsync(topic)
        return topic
    }

    private fun fetchFourPdaHtml(url: String): String? {
        val cookies = session.cookieHeaderFor(url)
        val ua = session.userAgentOr(AppUserAgent.value)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", ua)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.5")
            .header("Referer", "https://4pda.to/forum/")
            .apply { if (!cookies.isNullOrBlank()) header("Cookie", cookies) }
            .get()
            .build()
        return runCatching {
            apiClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val bytes = response.body.bytes()
                val charset = response.body.contentType()?.charset(WINDOWS_1251) ?: WINDOWS_1251
                String(bytes, charset)
            }
        }.getOrNull()
    }

    private fun fetchPost(baseUrl: String, postId: Long): FourPdaPostResponse? {
        val body = getJson("$baseUrl/api/v1/posts/$postId")
        return gson.fromJson(body, FourPdaPostResponse::class.java)
    }

    private fun getJson(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        apiClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }
            return response.body.string()
        }
    }

    private fun shouldInclude(type: ReleaseType): Boolean = when (type) {
        ReleaseType.Alpha -> !prefs.ignoreAlpha.get()
        ReleaseType.Beta -> !prefs.ignoreBeta.get()
        ReleaseType.PreRelease -> !prefs.ignorePreRelease.get()
        ReleaseType.Stable -> true
    }

    companion object {
        const val DEFAULT_SERVER_URL = "https://4pda-api2.notdev.top"
        private const val TAG = "FourPdaRepository"
        private const val MAX_SEARCH_RESULTS = 20
        private const val DIRECT_TOPIC_CACHE_TTL_MS = 20L * 60L * 1000L
        private const val CROWDSOURCE_TOPIC_REFRESH_SEC = 6L * 60L * 60L
        private val WINDOWS_1251: Charset = Charset.forName("windows-1251")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private val TOPIC_ID_URL_REGEX = Regex("""showtopic=(\d+)""", RegexOption.IGNORE_CASE)
private val ATTACH_ID_URL_REGEX = Regex("""/dl/post/(\d+)/""", RegexOption.IGNORE_CASE)
private val FOURPDA_POST_TYPE_LINE_REGEX = Regex(
    """^\s*тип\s*:\s*(.+?)\s*$""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)
)
private val FOURPDA_ALPHA_RU_REGEX = Regex(
    """(?:^|[^\p{L}0-9])(?:альфа|alpha)(?=$|[^\p{L}]|\d)""",
    RegexOption.IGNORE_CASE
)
private val FOURPDA_BETA_RU_REGEX = Regex(
    """(?:^|[^\p{L}0-9])(?:бета|beta|тестовая)(?=$|[^\p{L}]|\d)""",
    RegexOption.IGNORE_CASE
)
private val FOURPDA_PRERELEASE_RU_REGEX = Regex(
    """(?:^|[^\p{L}0-9])(?:pre[\s_-]?release|prerelease|preview|rc\d*|canary|nightly)(?=$|[^\p{L}0-9])""",
    RegexOption.IGNORE_CASE
)

internal fun parseFourPdaTopicId(input: String): Long? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    trimmed.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
    return TOPIC_ID_URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
}

internal fun parseFourPdaAttachId(url: String): Long =
    ATTACH_ID_URL_REGEX.find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L } ?: 0L

internal fun isFourPdaUpdate(remoteVersion: String, installedVersion: String): Boolean {
    val remoteClean = filterVersionTag(remoteVersion.trim())
    val installedClean = filterVersionTag(installedVersion.trim())
    if (remoteClean.isBlank() || installedClean.isBlank()) return false
    return runCatching { Version(remoteClean) > Version(installedClean) }.getOrDefault(false)
}

internal fun evaluateFourPdaUpdateCandidate(
    candidateVersion: String,
    installedVersion: String,
    remoteVersionCode: Long = 0L,
    installedVersionCode: Long = 0L
): String? {
    val trimmedCandidate = candidateVersion.trim()

    // 1. Authoritative versionCode comparison from crowdsourced APK metadata
    if (remoteVersionCode > 0L && installedVersionCode > 0L) {
        if (remoteVersionCode > installedVersionCode) {
            return trimmedCandidate.ifBlank { installedVersion.ifBlank { remoteVersionCode.toString() } }
        }
        if (remoteVersionCode < installedVersionCode) {
            return null
        }
    }

    // 2. Standard semantic version comparison
    if (trimmedCandidate.isNotBlank() && isFourPdaUpdate(trimmedCandidate, installedVersion)) {
        return trimmedCandidate
    }

    return null
}

internal fun selectFourPdaCrawlerAttachment(
    attachments: List<FourPdaCrawlerAttachment>,
    supportedAbis: List<String>,
    preference: FourPdaBuildPreference = FourPdaBuildPreference.ASK,
    fileFilter: String = ""
): FourPdaCrawlerAttachment? {
    val installables = filterInstallableAttachments(attachments, fileFilter)
    if (installables.isEmpty()) return null

    val afterPreference = if (fileFilter.trim().isNotEmpty()) {
        installables
    } else {
        when (preference) {
            FourPdaBuildPreference.ORIGINALS, FourPdaBuildPreference.ASK ->
                installables.filter { !it.isMod }.ifEmpty { installables }
            FourPdaBuildPreference.MODS ->
                installables.filter { it.isMod }.ifEmpty { installables }
        }
    }

    val newestVersion = afterPreference.firstNotNullOfOrNull { filterVersionTag(it.version).takeIf(String::isNotBlank) }
    val latestPool = if (!newestVersion.isNullOrBlank()) {
        afterPreference.filter { item ->
            val v = filterVersionTag(item.version)
            v.isBlank() || v.equals(newestVersion, ignoreCase = true)
        }.ifEmpty { afterPreference }
    } else {
        afterPreference.take(6)
    }

    return AbiMatcher.selectCompatible(
        items = latestPool,
        supportedAbis = supportedAbis,
        nameSelector = FourPdaCrawlerAttachment::fileName,
        sizeSelector = FourPdaCrawlerAttachment::sizeBytes
    ) ?: latestPool.firstOrNull()
}

internal fun buildFourPdaDownloadChoices(
    attachments: List<FourPdaCrawlerAttachment>,
    supportedAbis: List<String>,
    expectedPackageName: String?,
    topicId: Long = 0L,
    fileFilter: String = "",
    maxChoices: Int = 30
): List<DownloadChoice> {
    val installables = filterInstallableAttachments(attachments, fileFilter)
        .filter { it.downloadUrl.startsWith("https://", ignoreCase = true) }
    if (installables.size < 2) return emptyList()

    val selected = installables
        .distinctBy { it.downloadUrl }
        .sortedByDescending { it.attachId }
        .take(maxChoices)

    if (selected.size < 2) return emptyList()

    return selected.map { item ->
        val postUrl = if (item.postId > 0L && topicId > 0L) {
            "https://4pda.to/forum/index.php?showtopic=$topicId&view=findpost&p=${item.postId}"
        } else {
            ""
        }
        DownloadChoice(
            label = item.fileName,
            link = Link.Url(
                link = item.downloadUrl,
                size = item.sizeBytes,
                expectedPackageName = item.packageName.ifBlank { expectedPackageName.orEmpty() }.takeIf { it.isNotBlank() },
                sha256 = item.sha256.takeIf { it.isNotBlank() },
                partUrls = item.partUrls.orEmpty(),
                fourPdaTopicId = topicId,
                fourPdaAttachId = item.attachId,
                fourPdaPostId = item.postId
            ),
            version = item.version,
            sizeBytes = item.sizeBytes,
            uploadedAt = item.uploadedAt,
            abi = item.abi,
            isMod = item.isMod,
            postId = item.postId,
            postUrl = postUrl
        )
    }
}

internal fun detectFourPdaReleaseType(
    version: String = "",
    fileName: String = "",
    releaseLabel: String = "",
    releaseVersion: String = "",
    postNotes: String = "",
    serverReleaseType: String = ""
): ReleaseType {
    when (serverReleaseType.trim().lowercase(Locale.ROOT)) {
        "alpha" -> return ReleaseType.Alpha
        "beta" -> return ReleaseType.Beta
        "prerelease" -> return ReleaseType.PreRelease
    }
    val typeLine = FOURPDA_POST_TYPE_LINE_REGEX.find(postNotes)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    if (typeLine.isNotEmpty()) {
        when {
            FOURPDA_ALPHA_RU_REGEX.containsMatchIn(typeLine) -> return ReleaseType.Alpha
            FOURPDA_BETA_RU_REGEX.containsMatchIn(typeLine) -> return ReleaseType.Beta
            FOURPDA_PRERELEASE_RU_REGEX.containsMatchIn(typeLine) -> return ReleaseType.PreRelease
        }
    }
    val combined = listOf(version, fileName, releaseLabel, releaseVersion)
        .filter { it.isNotBlank() }
        .joinToString(" ")
    if (combined.isBlank()) return ReleaseType.Stable
    val fromBase = ReleaseType.from(version, "$fileName $releaseLabel $releaseVersion")
    if (fromBase != ReleaseType.Stable) return fromBase
    return when {
        FOURPDA_ALPHA_RU_REGEX.containsMatchIn(combined) -> ReleaseType.Alpha
        FOURPDA_BETA_RU_REGEX.containsMatchIn(combined) -> ReleaseType.Beta
        FOURPDA_PRERELEASE_RU_REGEX.containsMatchIn(combined) -> ReleaseType.PreRelease
        else -> ReleaseType.Stable
    }
}

private fun filterInstallableAttachments(
    attachments: List<FourPdaCrawlerAttachment>,
    fileFilter: String
): List<FourPdaCrawlerAttachment> {
    val installables = attachments.filter { item ->
        val clean = item.fileName.substringBefore('?').lowercase(Locale.ROOT)
        clean.endsWith(".apk") ||
            clean.endsWith(".apks") ||
            clean.endsWith(".xapk") ||
            clean.endsWith(".apkm") ||
            clean.endsWith(".zip") ||
            clean.endsWith(".rar") ||
            item.partUrls.orEmpty().size > 1
    }
    val trimmedFilter = fileFilter.trim()
    if (trimmedFilter.isEmpty()) return installables
    val regex = runCatching { Regex(trimmedFilter, RegexOption.IGNORE_CASE) }.getOrNull()
    return installables.filter { item ->
        item.fileName.contains(trimmedFilter, ignoreCase = true) ||
            (regex != null && regex.containsMatchIn(item.fileName))
    }.ifEmpty { installables }
}

private val MULTI_APP_STOP_WORDS = setOf(
    "com", "org", "net", "app", "apps", "android", "mobile", "client", "free",
    "pro", "mod", "lite", "beta", "alpha", "new", "official", "plus", "mini",
    "for", "the", "and", "base", "split", "universal", "noarch", "arm64", "v8a",
    "v7a", "armeabi", "x86", "apk", "apks", "xapk", "apkm", "zip", "rar"
)

private val WORD_SPLIT_REGEX = Regex("""[^\p{L}0-9]+""")

/**
 * Combines crowdsourced package-verified attachments with heuristic filtering for newer unverified
 * uploads in multi-package 4PDA topics, so an older verified upload never hides newer versions.
 */
internal fun scopeMultiPackageTopicAttachments(
    attachments: List<FourPdaCrawlerAttachment>,
    targetPackageName: String,
    targetAppName: String,
    topicPackageNames: List<String>,
    topicTitle: String = "",
    knownAppNamesByPackage: Map<String, String> = emptyMap()
): List<FourPdaCrawlerAttachment> {
    if (attachments.isEmpty()) return emptyList()
    val verifiedForPkg = attachments.filter {
        it.packageName.equals(targetPackageName, ignoreCase = true)
    }
    val unverified = attachments.filter { it.packageName.isBlank() }
    val matchedUnverified = filterAttachmentsForPackageInMultiAppTopic(
        attachments = unverified,
        targetPackageName = targetPackageName,
        targetAppName = targetAppName,
        topicPackageNames = topicPackageNames,
        topicTitle = topicTitle,
        knownAppNamesByPackage = knownAppNamesByPackage
    )
    val allowedKeys = (verifiedForPkg + matchedUnverified)
        .map { it.attachId to it.downloadUrl }
        .toSet()
    return attachments.filter { (it.attachId to it.downloadUrl) in allowedKeys }
}

/**
 * Splits attachments belonging to a shared multi-package 4PDA topic (e.g. AppGallery + HMS Core
 * in one thread) so each installed app only sees and compares its own APK uploads.
 */
internal fun filterAttachmentsForPackageInMultiAppTopic(
    attachments: List<FourPdaCrawlerAttachment>,
    targetPackageName: String,
    targetAppName: String,
    topicPackageNames: List<String>,
    topicTitle: String = "",
    knownAppNamesByPackage: Map<String, String> = emptyMap()
): List<FourPdaCrawlerAttachment> {
    if (attachments.isEmpty()) return emptyList()
    val targetPkg = targetPackageName.trim().lowercase(Locale.ROOT)
    val otherPkgs = topicPackageNames
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() && it != targetPkg }
        .distinct()
    if (otherPkgs.isEmpty()) return attachments

    val targetPkgSegments = targetPkg.split('.').filter { it.length >= 3 && it !in MULTI_APP_STOP_WORDS }.toSet()
    val otherPkgSegmentsAll = otherPkgs.flatMap { it.split('.') }.filter { it.length >= 3 && it !in MULTI_APP_STOP_WORDS }.toSet()

    val targetUniquePkgTokens = targetPkgSegments - otherPkgSegmentsAll
    val otherUniquePkgTokens = otherPkgSegmentsAll - targetPkgSegments

    val targetNamePhrase = normalizeAppLabel(targetAppName)
    val targetNameWords = targetNamePhrase.split(' ').filter { it.length >= 3 && it !in MULTI_APP_STOP_WORDS }
    val primaryTitle = normalizeAppLabel(topicTitle.substringBefore('(').substringBefore('['))
    val isPrimaryTopicApp = primaryTitle.length >= 3 && targetNamePhrase.length >= 3 && (
        primaryTitle == targetNamePhrase ||
            primaryTitle.contains(targetNamePhrase) ||
            targetNamePhrase.contains(primaryTitle)
    )

    val otherNamePhrases = buildList {
        otherPkgs.forEach { otherPkg ->
            knownAppNamesByPackage[otherPkg]?.let { add(normalizeAppLabel(it)) }
        }
        // If topicTitle names a different primary app (e.g. "AppGallery (Huawei)" while target is "HMS Core"),
        // include its main title before parentheses as a foreign hint.
        if (primaryTitle.length >= 3 && !isPrimaryTopicApp) {
            add(primaryTitle)
        }
    }.filter { it.length >= 3 && it != targetNamePhrase }.distinct()

    fun matchesPackageExact(fileName: String, pkg: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        var start = 0
        while (true) {
            val idx = lower.indexOf(pkg, start)
            if (idx < 0) return false
            val beforeOk = idx == 0 || !lower[idx - 1].isLetterOrDigit() && lower[idx - 1] != '_' && lower[idx - 1] != '.'
            val end = idx + pkg.length
            val afterOk = end == lower.length || !lower[end].isLetterOrDigit() && lower[end] != '_' && lower[end] != '.'
            if (beforeOk && afterOk) return true
            start = idx + 1
        }
    }

    fun matchesPhraseOrTokens(
        fileWords: Set<String>,
        fileCompact: String,
        phrase: String,
        words: List<String>,
        uniquePkgTokens: Set<String>
    ): Boolean {
        val compact = phrase.replace(" ", "")
        if (compact.length >= 4 && fileCompact.contains(compact)) return true
        if (words.isNotEmpty() && words.all { it in fileWords }) return true
        if (uniquePkgTokens.any { token -> token in fileWords || (token.length >= 4 && fileCompact.contains(token)) }) {
            return true
        }
        return false
    }

    val matchedTarget = mutableListOf<FourPdaCrawlerAttachment>()
    val neutralAttachments = mutableListOf<FourPdaCrawlerAttachment>()
    var anyForeign = false

    for (att in attachments) {
        val rawName = att.fileName
        if (matchesPackageExact(rawName, targetPkg)) {
            matchedTarget.add(att)
            continue
        }
        if (otherPkgs.any { matchesPackageExact(rawName, it) }) {
            anyForeign = true
            continue
        }

        val stem = rawName.substringBeforeLast('.')
        val normFile = WORD_SPLIT_REGEX.replace(stem.lowercase(Locale.ROOT), " ").trim()
        val fileWords = normFile.split(' ').filter { it.isNotEmpty() }.toSet()
        val fileCompact = normFile.replace(" ", "")

        val isTarget = matchesPhraseOrTokens(fileWords, fileCompact, targetNamePhrase, targetNameWords, targetUniquePkgTokens)
        val isForeign = otherNamePhrases.any { otherPhrase ->
            val otherWords = otherPhrase.split(' ').filter { it.length >= 3 && it !in MULTI_APP_STOP_WORDS }
            matchesPhraseOrTokens(fileWords, fileCompact, otherPhrase, otherWords, emptySet())
        } || otherUniquePkgTokens.any { token ->
            token in fileWords || (token.length >= 4 && fileCompact.contains(token))
        }

        when {
            isTarget && !isForeign -> matchedTarget.add(att)
            isForeign && !isTarget -> anyForeign = true
            isTarget -> matchedTarget.add(att)
            else -> neutralAttachments.add(att)
        }
    }

    if (matchedTarget.isNotEmpty()) {
        if (isPrimaryTopicApp && neutralAttachments.isNotEmpty()) {
            val allowedKeys = (matchedTarget + neutralAttachments).map { it.attachId to it.downloadUrl }.toSet()
            return attachments.filter { (it.attachId to it.downloadUrl) in allowedKeys }
        }
        return matchedTarget
    }

    return when {
        anyForeign -> emptyList()
        else -> attachments
    }
}

private fun normalizeAppLabel(raw: String): String =
    WORD_SPLIT_REGEX.replace(raw.lowercase(Locale.ROOT), " ").trim()
