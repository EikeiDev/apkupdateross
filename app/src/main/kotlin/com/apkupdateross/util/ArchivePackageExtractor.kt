package com.apkupdateross.util

import com.github.junrar.Archive
import com.github.junrar.exception.UnsupportedRarEncryptedException
import com.github.junrar.exception.UnsupportedRarVersionException
import com.github.junrar.exception.WrongPasswordException
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipFile as JdkZipFile

enum class ArchiveErrorReason {
    PASSWORD_PROTECTED,
    UNSUPPORTED_RAR5,
    NO_APK_FOUND,
    UNSUPPORTED_FORMAT,
    ARCHIVE_TOO_LARGE,
    CORRUPT_ARCHIVE
}

class ArchiveExtractionException(
    val reason: ArchiveErrorReason,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

sealed interface ExtractedPackage {
    data class SingleApk(val apk: File) : ExtractedPackage
    data class SplitArchive(val archive: File) : ExtractedPackage
    data class MultipleApks(val apks: List<File>) : ExtractedPackage
}

data class ArchivePartInput(
    val file: File,
    val originalName: String
)

/**
 * Reassembles multi-part downloads (.001/.002, .z01+.zip, .part1.rar+.part2.rar, .rar+.r00)
 * and extracts installable APK / split-APK payloads from ZIP and RAR archives safely.
 */
object ArchivePackageExtractor {
    private const val MAX_EXTRACTED_FILES = 256
    private const val MAX_EXTRACTED_BYTES = 2L * 1024L * 1024L * 1024L

    private val SPLIT_NUM_REGEX = Regex("""^(.+\.(?:apk|apks|xapk|apkm|zip|rar))\.(\d{3})$""", RegexOption.IGNORE_CASE)
    private val WINZIP_VOL_REGEX = Regex("""^(.+)\.z(\d{2})$""", RegexOption.IGNORE_CASE)
    private val RAR_PART_REGEX = Regex("""^(.+)\.part(\d+)\.rar$""", RegexOption.IGNORE_CASE)
    private val RAR_OLD_VOL_REGEX = Regex("""^(.+)\.r(\d{2})$""", RegexOption.IGNORE_CASE)
    private val SPLIT_APK_NAME_REGEX = Regex("""^(?:base|split_.*|config\..*)\.apk$""", RegexOption.IGNORE_CASE)

    fun fileNameFromUrl(url: String, fallback: String = "archive.bin"): String {
        val raw = url.substringBefore('?').substringBefore('#').substringAfterLast('/').trim()
        if (raw.isEmpty()) return fallback
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val sanitized = decoded.replace('\\', '/').substringAfterLast('/').trim()
        return sanitized.ifEmpty { fallback }
    }

    fun extract(
        parts: List<ArchivePartInput>,
        workDir: File,
        supportedAbis: List<String> = emptyList()
    ): ExtractedPackage {
        if (parts.isEmpty()) {
            throw ArchiveExtractionException(ArchiveErrorReason.NO_APK_FOUND, "No archive parts provided")
        }
        workDir.mkdirs()

        // 1. Byte-split numbered parts: *.001, *.002, ...
        if (parts.size > 1 && parts.all { SPLIT_NUM_REGEX.matches(sanitizeBaseName(it.originalName)) }) {
            val sorted = parts.sortedBy {
                SPLIT_NUM_REGEX.matchEntire(sanitizeBaseName(it.originalName))!!.groupValues[2].toInt()
            }
            val baseName = SPLIT_NUM_REGEX.matchEntire(sanitizeBaseName(sorted.first().originalName))!!.groupValues[1]
            val assembled = File(workDir, sanitizeBaseName(baseName))
            concatenateParts(sorted.map { it.file }, assembled)
            return inspectAndExtractSingleFile(assembled, baseName, workDir, supportedAbis)
        }

        // 2. WinZip split volume set (.z01, .z02, ..., .zip)
        if (parts.size > 1 && parts.any { WINZIP_VOL_REGEX.matches(sanitizeBaseName(it.originalName)) }) {
            val staged = stagePartsInDir(parts, File(workDir, "vols"))
            val mainZip = staged.firstOrNull { it.name.endsWith(".zip", ignoreCase = true) }
                ?: throw ArchiveExtractionException(
                    ArchiveErrorReason.CORRUPT_ARCHIVE,
                    "WinZip split archive is missing the final .zip part"
                )
            return extractZipArchive(mainZip, File(workDir, "out"), supportedAbis)
        }

        // 3. WinRAR multi-volume set (.part1.rar + .part2.rar, OR .rar + .r00/.r01)
        if (parts.size > 1 && parts.any { isRarVolumeName(sanitizeBaseName(it.originalName)) }) {
            val staged = stagePartsInDir(parts, File(workDir, "vols"))
            val firstVolume = findFirstRarVolume(staged)
                ?: throw ArchiveExtractionException(
                    ArchiveErrorReason.CORRUPT_ARCHIVE,
                    "RAR multi-volume archive is missing the first volume"
                )
            return extractRarArchive(firstVolume, File(workDir, "out"), supportedAbis)
        }

        // 4. Single file (APK, APKS/XAPK/APKM, ZIP, or RAR)
        val single = parts.first()
        return inspectAndExtractSingleFile(single.file, single.originalName, workDir, supportedAbis)
    }

    private fun inspectAndExtractSingleFile(
        file: File,
        originalName: String,
        workDir: File,
        supportedAbis: List<String>
    ): ExtractedPackage {
        val cleanName = sanitizeBaseName(originalName)
        val lower = cleanName.lowercase(Locale.ROOT)

        if (isRarFile(file) || lower.endsWith(".rar")) {
            val staged = if (file.parentFile?.canonicalFile == workDir.canonicalFile) {
                file
            } else {
                val copy = File(workDir, cleanName.ifBlank { "archive.rar" })
                file.copyTo(copy, overwrite = true)
                copy
            }
            return extractRarArchive(staged, File(workDir, "out"), supportedAbis)
        }

        if (lower.endsWith(".apks") || lower.endsWith(".xapk") || lower.endsWith(".apkm")) {
            return ExtractedPackage.SplitArchive(file)
        }

        if (lower.endsWith(".apk") && isDirectApk(file)) {
            return ExtractedPackage.SingleApk(file)
        }

        if (isZipFile(file) || lower.endsWith(".zip")) {
            if (isDirectApk(file)) {
                val apkFile = if (file.extension.equals("apk", ignoreCase = true)) {
                    file
                } else {
                    File(workDir, "payload.apk").also { target ->
                        file.copyTo(target, overwrite = true)
                    }
                }
                return ExtractedPackage.SingleApk(apkFile)
            }
            return extractZipArchive(file, File(workDir, "out"), supportedAbis)
        }

        throw ArchiveExtractionException(
            ArchiveErrorReason.UNSUPPORTED_FORMAT,
            "Unsupported archive format: $cleanName"
        )
    }

    private fun extractZipArchive(
        zipFile: File,
        outDir: File,
        supportedAbis: List<String>
    ): ExtractedPackage {
        outDir.mkdirs()
        val canonicalOut = outDir.canonicalPath
        val extractedFiles = mutableListOf<File>()
        try {
            ZipFile(zipFile).use { zip ->
                if (zip.isEncrypted) {
                    throw ArchiveExtractionException(
                        ArchiveErrorReason.PASSWORD_PROTECTED,
                        "Password-protected ZIP archives are not supported"
                    )
                }
                val headers = zip.fileHeaders.orEmpty()
                if (headers.any { !it.isDirectory && it.fileName.equals("AndroidManifest.xml", ignoreCase = true) }) {
                    val apkCopy = File(outDir, "payload.apk")
                    zipFile.copyTo(apkCopy, overwrite = true)
                    return ExtractedPackage.SingleApk(apkCopy)
                }

                val installableHeaders = headers.filter { header ->
                    !header.isDirectory &&
                        !isIgnoredArchiveEntry(header.fileName) &&
                        isInstallableEntryName(header.fileName)
                }
                if (installableHeaders.isEmpty()) {
                    throw ArchiveExtractionException(
                        ArchiveErrorReason.NO_APK_FOUND,
                        "No APK or split package found inside ZIP archive"
                    )
                }
                if (installableHeaders.size > MAX_EXTRACTED_FILES) {
                    throw ArchiveExtractionException(
                        ArchiveErrorReason.ARCHIVE_TOO_LARGE,
                        "Archive contains too many package files (${installableHeaders.size})"
                    )
                }

                var totalWritten = 0L
                val usedNames = HashSet<String>()
                for ((index, header) in installableHeaders.withIndex()) {
                    if (header.isEncrypted) {
                        throw ArchiveExtractionException(
                            ArchiveErrorReason.PASSWORD_PROTECTED,
                            "Password-protected ZIP archives are not supported"
                        )
                    }
                    validateZipSlipPath(header.fileName, outDir, canonicalOut)
                    val target = uniqueOutputFile(outDir, header.fileName, index, usedNames)
                    zip.getInputStream(header).use { input ->
                        FileOutputStream(target).use { fos ->
                            val written = copyBounded(input, fos, MAX_EXTRACTED_BYTES - totalWritten)
                            totalWritten += written
                        }
                    }
                    extractedFiles.add(target)
                }
            }
        } catch (error: ArchiveExtractionException) {
            throw error
        } catch (error: ZipException) {
            val msg = error.message.orEmpty().lowercase(Locale.ROOT)
            if (error.type == ZipException.Type.WRONG_PASSWORD || "password" in msg || "encrypt" in msg) {
                throw ArchiveExtractionException(
                    ArchiveErrorReason.PASSWORD_PROTECTED,
                    "Password-protected ZIP archives are not supported",
                    error
                )
            }
            throw ArchiveExtractionException(
                ArchiveErrorReason.CORRUPT_ARCHIVE,
                "Failed to unpack ZIP archive: ${error.message}",
                error
            )
        } catch (error: Exception) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.CORRUPT_ARCHIVE,
                "Failed to unpack ZIP archive: ${error.message}",
                error
            )
        }
        return classifyExtractedFiles(extractedFiles, supportedAbis)
    }

    private fun extractRarArchive(
        firstVolume: File,
        outDir: File,
        supportedAbis: List<String>
    ): ExtractedPackage {
        outDir.mkdirs()
        val canonicalOut = outDir.canonicalPath
        val extractedFiles = mutableListOf<File>()
        try {
            Archive(firstVolume).use { archive ->
                if (archive.isEncrypted || archive.isPasswordProtected) {
                    throw ArchiveExtractionException(
                        ArchiveErrorReason.PASSWORD_PROTECTED,
                        "Password-protected RAR archives are not supported"
                    )
                }
                var totalWritten = 0L
                val usedNames = HashSet<String>()
                var index = 0
                var header = archive.nextFileHeader()
                while (header != null) {
                    val entryName = header.fileName.orEmpty().replace('\\', '/')
                    if (!header.isDirectory && !isIgnoredArchiveEntry(entryName) && isInstallableEntryName(entryName)) {
                        if (header.isEncrypted) {
                            throw ArchiveExtractionException(
                                ArchiveErrorReason.PASSWORD_PROTECTED,
                                "Password-protected RAR archives are not supported"
                            )
                        }
                        if (extractedFiles.size >= MAX_EXTRACTED_FILES) {
                            throw ArchiveExtractionException(
                                ArchiveErrorReason.ARCHIVE_TOO_LARGE,
                                "Archive contains too many package files"
                            )
                        }
                        validateZipSlipPath(entryName, outDir, canonicalOut)
                        val target = uniqueOutputFile(outDir, entryName, index++, usedNames)
                        FileOutputStream(target).use { fos ->
                            val bounded = BoundedOutputStream(fos, MAX_EXTRACTED_BYTES - totalWritten)
                            archive.extractFile(header, bounded)
                            totalWritten += bounded.written
                        }
                        extractedFiles.add(target)
                    }
                    header = archive.nextFileHeader()
                }
            }
        } catch (error: ArchiveExtractionException) {
            throw error
        } catch (error: UnsupportedRarVersionException) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.UNSUPPORTED_RAR5,
                "Unsupported RAR archive version",
                error
            )
        } catch (error: UnsupportedRarEncryptedException) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.PASSWORD_PROTECTED,
                "Password-protected RAR archives are not supported",
                error
            )
        } catch (error: WrongPasswordException) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.PASSWORD_PROTECTED,
                "Password-protected RAR archives are not supported",
                error
            )
        } catch (error: Exception) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.CORRUPT_ARCHIVE,
                "Failed to unpack RAR archive: ${error.message}",
                error
            )
        }

        if (extractedFiles.isEmpty()) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.NO_APK_FOUND,
                "No APK or split package found inside RAR archive"
            )
        }
        return classifyExtractedFiles(extractedFiles, supportedAbis)
    }

    internal fun classifyExtractedFiles(
        files: List<File>,
        supportedAbis: List<String> = emptyList()
    ): ExtractedPackage {
        val apks = files.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val splitArchives = files.filter {
            val low = it.name.lowercase(Locale.ROOT)
            low.endsWith(".apks") || low.endsWith(".xapk") || low.endsWith(".apkm")
        }

        if (apks.isNotEmpty()) {
            if (apks.size == 1) {
                return ExtractedPackage.SingleApk(apks.first())
            }
            val looksLikeSplitBundle = apks.any { SPLIT_APK_NAME_REGEX.matches(it.name) }
            if (looksLikeSplitBundle) {
                val ordered = apks.sortedWith(
                    compareBy({ !it.name.equals("base.apk", ignoreCase = true) }, { it.name.lowercase(Locale.ROOT) })
                )
                return ExtractedPackage.MultipleApks(ordered)
            }
            val selected = AbiMatcher.selectCompatible(
                items = apks,
                supportedAbis = supportedAbis,
                nameSelector = File::getName,
                sizeSelector = File::length
            ) ?: apks.first()
            return ExtractedPackage.SingleApk(selected)
        }

        if (splitArchives.isNotEmpty()) {
            val selected = AbiMatcher.selectCompatible(
                items = splitArchives,
                supportedAbis = supportedAbis,
                nameSelector = File::getName,
                sizeSelector = File::length
            ) ?: splitArchives.first()
            return ExtractedPackage.SplitArchive(selected)
        }

        throw ArchiveExtractionException(
            ArchiveErrorReason.NO_APK_FOUND,
            "No APK or split package found inside archive"
        )
    }

    private fun concatenateParts(parts: List<File>, outputFile: File) {
        var total = 0L
        FileOutputStream(outputFile).use { fos ->
            for (part in parts) {
                FileInputStream(part).use { fis ->
                    total += copyBounded(fis, fos, MAX_EXTRACTED_BYTES - total)
                }
            }
        }
    }

    private fun stagePartsInDir(parts: List<ArchivePartInput>, volDir: File): List<File> {
        volDir.mkdirs()
        return parts.map { part ->
            val safeName = sanitizeBaseName(part.originalName)
            val target = File(volDir, safeName)
            if (part.file.canonicalFile != target.canonicalFile) {
                if (!part.file.renameTo(target)) {
                    part.file.copyTo(target, overwrite = true)
                }
            }
            target
        }
    }

    private fun findFirstRarVolume(staged: List<File>): File? {
        staged.minByOrNull { file ->
            val m = RAR_PART_REGEX.matchEntire(file.name)
            m?.groupValues?.getOrNull(2)?.toIntOrNull() ?: Int.MAX_VALUE
        }?.takeIf { RAR_PART_REGEX.matches(it.name) }?.let { return it }

        return staged.firstOrNull { it.name.endsWith(".rar", ignoreCase = true) }
    }

    private fun isRarVolumeName(name: String): Boolean =
        RAR_PART_REGEX.matches(name) || RAR_OLD_VOL_REGEX.matches(name) || name.endsWith(".rar", ignoreCase = true)

    private fun sanitizeBaseName(name: String): String {
        val base = name.replace('\\', '/').substringAfterLast('/').trim()
        return base.replace(Regex("""[<>:"/\\|?*\u0000-\u001F]"""), "_").ifBlank { "file.bin" }
    }

    private fun validateZipSlipPath(entryName: String, outDir: File, canonicalOut: String) {
        val normalized = entryName.replace('\\', '/')
        if (normalized.startsWith("/") || normalized.split('/').any { it == ".." }) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.CORRUPT_ARCHIVE,
                "Archive entry escapes target directory: $entryName"
            )
        }
        val probe = File(outDir, normalized).canonicalPath
        if (probe != canonicalOut && !probe.startsWith(canonicalOut + File.separator)) {
            throw ArchiveExtractionException(
                ArchiveErrorReason.CORRUPT_ARCHIVE,
                "Archive entry escapes target directory: $entryName"
            )
        }
    }

    private fun uniqueOutputFile(
        outDir: File,
        entryName: String,
        index: Int,
        usedNames: MutableSet<String>
    ): File {
        val base = sanitizeBaseName(entryName)
        val candidate = if (usedNames.add(base.lowercase(Locale.ROOT))) {
            base
        } else {
            val dot = base.lastIndexOf('.')
            val unique = if (dot > 0) "${base.substring(0, dot)}_$index${base.substring(dot)}" else "${base}_$index"
            usedNames.add(unique.lowercase(Locale.ROOT))
            unique
        }
        return File(outDir, candidate)
    }

    private fun isIgnoredArchiveEntry(entryName: String): Boolean {
        val normalized = entryName.replace('\\', '/')
        return normalized.startsWith("__MACOSX/", ignoreCase = true) ||
            normalized.contains("/__MACOSX/", ignoreCase = true) ||
            normalized.substringAfterLast('/').startsWith("._")
    }

    private fun isInstallableEntryName(entryName: String): Boolean {
        val lower = entryName.lowercase(Locale.ROOT)
        return lower.endsWith(".apk") ||
            lower.endsWith(".apks") ||
            lower.endsWith(".xapk") ||
            lower.endsWith(".apkm")
    }

    private fun isDirectApk(file: File): Boolean = runCatching {
        JdkZipFile(file).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
    }.getOrDefault(false)

    private fun isZipFile(file: File): Boolean = hasMagic(file, byteArrayOf(0x50, 0x4B, 0x03, 0x04)) ||
        hasMagic(file, byteArrayOf(0x50, 0x4B, 0x05, 0x06)) ||
        hasMagic(file, byteArrayOf(0x50, 0x4B, 0x07, 0x08))

    private fun isRarFile(file: File): Boolean = hasMagic(file, byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07))

    private fun hasMagic(file: File, magic: ByteArray): Boolean {
        if (!file.isFile || file.length() < magic.size) return false
        val header = ByteArray(magic.size)
        return runCatching {
            FileInputStream(file).use { fis ->
                fis.read(header) == magic.size && header.contentEquals(magic)
            }
        }.getOrDefault(false)
    }

    private fun copyBounded(input: java.io.InputStream, output: OutputStream, maxBytes: Long): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw ArchiveExtractionException(
                    ArchiveErrorReason.ARCHIVE_TOO_LARGE,
                    "Archive exceeds maximum allowed extracted size"
                )
            }
            output.write(buffer, 0, read)
        }
        return total
    }

    private class BoundedOutputStream(
        private val delegate: OutputStream,
        private val maxBytes: Long
    ) : OutputStream() {
        var written: Long = 0L
            private set

        override fun write(b: Int) {
            if (written + 1 > maxBytes) {
                throw ArchiveExtractionException(
                    ArchiveErrorReason.ARCHIVE_TOO_LARGE,
                    "Archive exceeds maximum allowed extracted size"
                )
            }
            delegate.write(b)
            written += 1
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (written + len > maxBytes) {
                throw ArchiveExtractionException(
                    ArchiveErrorReason.ARCHIVE_TOO_LARGE,
                    "Archive exceeds maximum allowed extracted size"
                )
            }
            delegate.write(b, off, len)
            written += len
        }

        override fun flush() = delegate.flush()
    }
}
