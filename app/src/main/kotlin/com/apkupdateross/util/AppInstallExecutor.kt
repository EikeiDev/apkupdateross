package com.apkupdateross.util

import android.os.Build
import com.apkupdateross.R
import com.apkupdateross.data.fourpda.FourPdaCrowdsourceFileRequest
import com.apkupdateross.data.ui.AppInstallProgress
import com.apkupdateross.data.ui.InstallFailureReason
import com.apkupdateross.data.ui.Link
import com.apkupdateross.data.ui.classifyInstallFailure
import com.apkupdateross.data.ui.isMultiPartOrArchive
import com.apkupdateross.data.ui.isSplitPackageDownloadUrl
import com.apkupdateross.data.ui.resolvedUrl
import com.apkupdateross.data.ui.totalSize
import com.apkupdateross.data.ui.validationPackageName
import com.apkupdateross.data.ui.validationSize
import com.apkupdateross.repository.FourPdaRepository
import com.apkupdateross.repository.parseFourPdaAttachId
import com.aurora.gplayapi.model.AppFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

enum class InstallMethod {
	SESSION,
	ROOT,
	SHIZUKU;

	companion object {
		fun fromMode(mode: Int): InstallMethod = when (mode) {
			1 -> ROOT
			2 -> SHIZUKU
			else -> SESSION
		}
	}
}

sealed interface InstallExecutionResult {
	data object Dispatched : InstallExecutionResult
	data object Succeeded : InstallExecutionResult
	data class Failed(
		val reason: InstallFailureReason = InstallFailureReason.UNKNOWN,
		val details: String = ""
	) : InstallExecutionResult
	data class Unavailable(val message: String) : InstallExecutionResult
}

/**
 * Coordinates download, verification, and installation across Session, Root, and Shizuku modes
 * so foreground ViewModels and background Workers share one implementation.
 */
class AppInstallExecutor(
	private val downloader: Downloader,
	private val installer: SessionInstaller,
	private val installLog: InstallLog,
	private val stringer: Stringer,
	private val apkArchiveInspector: ApkArchiveInspector? = null,
	private val fourPdaRepository: FourPdaRepository? = null
) {

	suspend fun execute(
		id: Int,
		packageName: String,
		link: Link,
		method: InstallMethod,
		emitProgress: Boolean = true
	): InstallExecutionResult {
		if (method == InstallMethod.SHIZUKU && !installer.isShizukuAvailable()) {
			return InstallExecutionResult.Unavailable(stringer.get(R.string.shizuku_not_running))
		}

		return try {
			when (link) {
				Link.Empty -> InstallExecutionResult.Unavailable(
					if (method == InstallMethod.ROOT) {
						stringer.get(R.string.root_install_not_supported)
					} else {
						stringer.get(R.string.download_not_supported_for_source)
					}
				)
				is Link.BrowserDownload -> InstallExecutionResult.Unavailable(
					if (method == InstallMethod.ROOT) {
						stringer.get(R.string.root_install_not_supported)
					} else {
						stringer.get(R.string.browser_download_required)
					}
				)
				is Link.Play -> executePlayInstall(id, packageName, link, method, emitProgress)
				is Link.Url -> executeUrlInstall(id, packageName, link, method, emitProgress)
				is Link.Xapk -> executeXapkInstall(id, packageName, link, method, emitProgress)
			}
		} catch (cancelled: CancellationException) {
			throw cancelled
		} finally {
			downloader.cleanup(id)
		}
	}

	fun downloadPlayFiles(
		id: Int,
		packageName: String,
		files: List<AppFile>,
		emitProgress: Boolean = true
	): List<Downloader.FileDownloadResult> {
		val baseCount = files.count { it.type == AppFile.Type.BASE }
		if (baseCount != 1) throw Exception("Google Play APK set must contain exactly one base APK")
		val total = files.sumOf { it.size.coerceAtLeast(0L) }
		var offset = 0L
		return files.map { file ->
			val result = downloader.downloadFileWithSize(
				id = id,
				url = file.url,
				onProgress = if (emitProgress) {
					progressCallback(id, expectedTotal = file.size, offset = offset, aggregateTotal = total)
				} else {
					null
				}
			) ?: throw Exception("Failed to download ${file.name}")

			val expectedSize = file.size.coerceAtLeast(0L)
			val expectedPackage = packageName.takeIf { it.isNotBlank() && file.type == AppFile.Type.BASE }
			val expectedSha256 = file.sha256.takeIf { it.isNotBlank() }
			installer.validateApkFile(result.file, expectedPackage, expectedSha256, expectedSize)
			offset += result.file.length()
			result
		}
	}

	fun progressCallback(
		id: Int,
		expectedTotal: Long = 0L,
		offset: Long = 0L,
		aggregateTotal: Long = 0L
	): (Long, Long) -> Unit = { downloaded, responseTotal ->
		val total = aggregateTotal.takeIf { it > 0L }
			?: expectedTotal.takeIf { it > 0L }
			?: responseTotal.coerceAtLeast(0L)
		installLog.emitProgress(AppInstallProgress(id, offset + downloaded, total))
	}

	private suspend fun executePlayInstall(
		id: Int,
		packageName: String,
		link: Link.Play,
		method: InstallMethod,
		emitProgress: Boolean
	): InstallExecutionResult {
		val files = link.getInstallFiles()
		val total = files.sumOf { it.size.coerceAtLeast(0L) }
		if (emitProgress && method != InstallMethod.ROOT) {
			installLog.emitProgress(AppInstallProgress(id, 0L, total))
		}
		val results = downloadPlayFiles(id, packageName, files, emitProgress)
		return when (method) {
			InstallMethod.ROOT -> {
				val (ok, output) = installer.rootInstallApksDetailed(results.map { it.file }, packageName)
				if (ok) InstallExecutionResult.Succeeded
				else InstallExecutionResult.Failed(classifyInstallFailure(-1, output), output)
			}
			InstallMethod.SHIZUKU -> {
				installer.shizukuInstall(id, packageName, results.map { it.file.inputStream() }, total)
				InstallExecutionResult.Succeeded
			}
			InstallMethod.SESSION -> {
				installer.playInstall(id, packageName, results.map { it.file.inputStream() }, total)
				InstallExecutionResult.Dispatched
			}
		}
	}

	private suspend fun executeUrlInstall(
		id: Int,
		packageName: String,
		link: Link.Url,
		method: InstallMethod,
		emitProgress: Boolean
	): InstallExecutionResult {
		val url = link.resolvedUrl()
		if (link.isMultiPartOrArchive(url)) {
			return executeArchiveUrlInstall(id, packageName, link, url, method, emitProgress)
		}

		val result = downloader.downloadFileWithSize(
			id = id,
			url = url,
			onProgress = if (emitProgress) progressCallback(id, link.size) else null,
			requestHeaders = link.requestHeaders
		) ?: throw Exception("Download failed")

		val isSplitPackage = link.isSplitPackage(url, result.url) || installer.isSplitPackageFile(result.file)
		val validationPackage = link.validationPackageName(packageName) ?: packageName
		val validationSize = link.validationSize()
		if (isSplitPackage) {
			installer.validateSplitPackageFile(result.file, validationPackage, link.sha256, validationSize)
		} else {
			installer.validateApkFile(result.file, validationPackage, link.sha256, validationSize)
		}
		reportFourPdaApkIfNeeded(
			link = link,
			url = url,
			file = result.file,
			isSplitArchive = isSplitPackage,
			isDirectAttachmentFile = true
		)

		val total = link.totalSize(result.contentLength, result.file.length())
		if (emitProgress && method != InstallMethod.ROOT) {
			installLog.emitProgress(AppInstallProgress(id, 0L, total))
		}

		return when (method) {
			InstallMethod.ROOT -> {
				val (ok, output) = if (isSplitPackage) {
					installer.rootInstallXapkDetailed(result.file, packageName)
				} else {
					installer.rootInstallDetailed(result.file, packageName)
				}
				if (ok) InstallExecutionResult.Succeeded
				else InstallExecutionResult.Failed(classifyInstallFailure(-1, output), output)
			}
			InstallMethod.SHIZUKU -> {
				if (isSplitPackage) {
					installer.shizukuInstallXapk(id, packageName, result.file, total)
				} else {
					installer.shizukuInstall(id, packageName, result.file.inputStream(), total)
				}
				InstallExecutionResult.Succeeded
			}
			InstallMethod.SESSION -> {
				if (isSplitPackage) {
					installer.installXapk(id, packageName, result.file, total)
				} else {
					installer.install(id, packageName, result.file.inputStream(), total)
				}
				InstallExecutionResult.Dispatched
			}
		}
	}

	private suspend fun executeArchiveUrlInstall(
		id: Int,
		packageName: String,
		link: Link.Url,
		resolvedUrl: String,
		method: InstallMethod,
		emitProgress: Boolean
	): InstallExecutionResult {
		val partUrls = link.partUrls.takeIf { it.size > 1 } ?: listOf(resolvedUrl)
		val aggregateTotal = link.size.coerceAtLeast(0L)
		val downloadedParts = mutableListOf<ArchivePartInput>()
		var offset = 0L

		for ((index, partUrl) in partUrls.withIndex()) {
			currentCoroutineContext().ensureActive()
			val partResult = downloader.downloadFileWithSize(
				id = id,
				url = partUrl,
				onProgress = if (emitProgress) {
					progressCallback(
						id = id,
						expectedTotal = if (partUrls.size == 1) aggregateTotal else 0L,
						offset = offset,
						aggregateTotal = aggregateTotal
					)
				} else null,
				requestHeaders = link.requestHeaders
			) ?: throw Exception("Failed to download archive part ${index + 1}/${partUrls.size}")
			val name = ArchivePackageExtractor.fileNameFromUrl(
				partResult.url.ifBlank { partUrl },
				fallback = ArchivePackageExtractor.fileNameFromUrl(partUrl, "part_${index + 1}.bin")
			)
			downloadedParts.add(ArchivePartInput(partResult.file, name))
			offset += partResult.file.length()
		}

		val workDir = downloader.createTempDir(id, "archive")
		return try {
			val extracted = try {
				ArchivePackageExtractor.extract(
					parts = downloadedParts,
					workDir = workDir,
					supportedAbis = Build.SUPPORTED_ABIS.toList()
				)
			} catch (error: ArchiveExtractionException) {
				return InstallExecutionResult.Failed(
					InstallFailureReason.UNKNOWN,
					localizeArchiveError(error.reason)
				)
			}

			val validationPackage = link.validationPackageName(packageName) ?: packageName
			when (extracted) {
				is ExtractedPackage.SingleApk -> {
					installer.validateApkFile(extracted.apk, validationPackage, null, 0L)
					reportFourPdaApkIfNeeded(
						link = link,
						url = resolvedUrl,
						file = extracted.apk,
						isSplitArchive = false,
						isDirectAttachmentFile = false
					)
					val total = extracted.apk.length()
					if (emitProgress && method != InstallMethod.ROOT) {
						installLog.emitProgress(AppInstallProgress(id, 0L, total))
					}
					when (method) {
						InstallMethod.ROOT -> {
							val (ok, output) = installer.rootInstallDetailed(extracted.apk, packageName)
							if (ok) InstallExecutionResult.Succeeded
							else InstallExecutionResult.Failed(classifyInstallFailure(-1, output), output)
						}
						InstallMethod.SHIZUKU -> {
							installer.shizukuInstall(id, packageName, extracted.apk.inputStream(), total)
							InstallExecutionResult.Succeeded
						}
						InstallMethod.SESSION -> {
							installer.install(id, packageName, extracted.apk.inputStream(), total)
							InstallExecutionResult.Dispatched
						}
					}
				}
				is ExtractedPackage.SplitArchive -> {
					installer.validateSplitPackageFile(extracted.archive, validationPackage)
					reportFourPdaApkIfNeeded(
						link = link,
						url = resolvedUrl,
						file = extracted.archive,
						isSplitArchive = true,
						isDirectAttachmentFile = false
					)
					val total = extracted.archive.length()
					if (emitProgress && method != InstallMethod.ROOT) {
						installLog.emitProgress(AppInstallProgress(id, 0L, total))
					}
					when (method) {
						InstallMethod.ROOT -> {
							val (ok, output) = installer.rootInstallXapkDetailed(extracted.archive, packageName)
							if (ok) InstallExecutionResult.Succeeded
							else InstallExecutionResult.Failed(classifyInstallFailure(-1, output), output)
						}
						InstallMethod.SHIZUKU -> {
							installer.shizukuInstallXapk(id, packageName, extracted.archive, total)
							InstallExecutionResult.Succeeded
						}
						InstallMethod.SESSION -> {
							installer.installXapk(id, packageName, extracted.archive, total)
							InstallExecutionResult.Dispatched
						}
					}
				}
				is ExtractedPackage.MultipleApks -> {
					installer.validateApkSet(extracted.apks, validationPackage)
					val baseApk = extracted.apks.firstOrNull {
						it.name.contains("base", ignoreCase = true)
					} ?: extracted.apks.firstOrNull()
					if (baseApk != null) {
						reportFourPdaApkIfNeeded(
							link = link,
							url = resolvedUrl,
							file = baseApk,
							isSplitArchive = false,
							isDirectAttachmentFile = false
						)
					}
					val total = extracted.apks.sumOf { it.length() }
					if (emitProgress && method != InstallMethod.ROOT) {
						installLog.emitProgress(AppInstallProgress(id, 0L, total))
					}
					when (method) {
						InstallMethod.ROOT -> {
							val (ok, output) = installer.rootInstallApksDetailed(extracted.apks, packageName)
							if (ok) InstallExecutionResult.Succeeded
							else InstallExecutionResult.Failed(classifyInstallFailure(-1, output), output)
						}
						InstallMethod.SHIZUKU -> {
							installer.shizukuInstall(id, packageName, extracted.apks.map { it.inputStream() }, total)
							InstallExecutionResult.Succeeded
						}
						InstallMethod.SESSION -> {
							installer.playInstall(id, packageName, extracted.apks.map { it.inputStream() }, total)
							InstallExecutionResult.Dispatched
						}
					}
				}
			}
		} finally {
			workDir.deleteRecursively()
		}
	}

	private fun reportFourPdaApkIfNeeded(
		link: Link.Url,
		url: String,
		file: File,
		isSplitArchive: Boolean,
		isDirectAttachmentFile: Boolean
	) {
		val repo = fourPdaRepository ?: return
		val inspector = apkArchiveInspector ?: return
		if (!repo.isMetadataSharingEnabled()) return
		val attachId = link.fourPdaAttachId.takeIf { it > 0L }
			?: parseFourPdaAttachId(url).takeIf { it > 0L }
			?: parseFourPdaAttachId(link.link)
		if (attachId <= 0L) return

		// Inspect synchronously while the temporary file is still on disk, then send asynchronously
		val meta = runCatching {
			if (isSplitArchive) {
				inspector.inspectSplitArchive(file, includeSha256 = isDirectAttachmentFile)
			} else {
				inspector.inspect(file, includeSha256 = isDirectAttachmentFile)
			}
		}.getOrNull() ?: return

		repo.submitCrowdsourcedFileAsync(
			FourPdaCrowdsourceFileRequest(
				attachId = attachId,
				packageName = meta.packageName,
				versionName = meta.versionName.orEmpty(),
				versionCode = meta.versionCode,
				topicId = link.fourPdaTopicId,
				postId = link.fourPdaPostId,
				minSdk = meta.minSdk,
				fileSize = if (isDirectAttachmentFile) meta.fileSize else link.size.coerceAtLeast(0L),
				sha256 = if (isDirectAttachmentFile) meta.sha256 else "",
				abi = meta.abi
			)
		)
	}

	fun localizeArchiveError(reason: ArchiveErrorReason): String = when (reason) {
		ArchiveErrorReason.PASSWORD_PROTECTED -> stringer.get(R.string.archive_error_password_protected)
		ArchiveErrorReason.UNSUPPORTED_RAR5 -> stringer.get(R.string.archive_error_rar5_unsupported)
		ArchiveErrorReason.NO_APK_FOUND -> stringer.get(R.string.archive_error_no_apk)
		ArchiveErrorReason.ARCHIVE_TOO_LARGE -> stringer.get(R.string.archive_error_too_large)
		ArchiveErrorReason.UNSUPPORTED_FORMAT,
		ArchiveErrorReason.CORRUPT_ARCHIVE -> stringer.get(R.string.archive_error_corrupt)
	}

	private suspend fun executeXapkInstall(
		id: Int,
		packageName: String,
		link: Link.Xapk,
		method: InstallMethod,
		emitProgress: Boolean
	): InstallExecutionResult {
		val result = downloader.downloadFileWithSize(
			id = id,
			url = link.link,
			onProgress = if (emitProgress) progressCallback(id) else null
		) ?: throw Exception("Download failed")

		installer.validateSplitPackageFile(result.file, packageName)
		val total = result.file.length()
		if (emitProgress && method != InstallMethod.ROOT) {
			installLog.emitProgress(AppInstallProgress(id, 0L, total))
		}

		return when (method) {
			InstallMethod.ROOT -> {
				val (ok, output) = installer.rootInstallXapkDetailed(result.file, packageName)
				if (ok) InstallExecutionResult.Succeeded
				else InstallExecutionResult.Failed(classifyInstallFailure(-1, output), output)
			}
			InstallMethod.SHIZUKU -> {
				installer.shizukuInstallXapk(id, packageName, result.file, total)
				InstallExecutionResult.Succeeded
			}
			InstallMethod.SESSION -> {
				installer.installXapk(id, packageName, result.file, total)
				InstallExecutionResult.Dispatched
			}
		}
	}
}

private fun Link.Url.isSplitPackage(requestUrl: String, resolvedUrl: String): Boolean =
	link.isSplitPackageDownloadUrl() ||
		requestUrl.isSplitPackageDownloadUrl() ||
		resolvedUrl.isSplitPackageDownloadUrl()
