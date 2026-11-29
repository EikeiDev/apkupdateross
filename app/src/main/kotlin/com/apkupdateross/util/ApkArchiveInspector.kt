package com.apkupdateross.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

data class ApkArchiveMetadata(
    val packageName: String,
    val appName: String,
    val versionName: String?,
    val versionCode: Long = 0L,
    val minSdk: Int = 0,
    val abi: String = "",
    val fileSize: Long = 0L,
    val sha256: String = ""
)

class ApkArchiveInspector(private val context: Context) {

    fun inspect(file: File, includeSha256: Boolean = false): ApkArchiveMetadata? {
        if (!file.isFile || file.length() == 0L) return null

        val packageManager = context.packageManager
        val packageInfo = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_META_DATA)
        } ?: return null

        val packageName = packageInfo.packageName?.takeIf { it.isNotBlank() } ?: return null
        val applicationInfo = packageInfo.applicationInfo
        applicationInfo?.sourceDir = file.absolutePath
        applicationInfo?.publicSourceDir = file.absolutePath
        val appName = runCatching {
            applicationInfo?.loadLabel(packageManager)?.toString()?.trim()
        }.getOrNull().takeUnless { it.isNullOrBlank() } ?: packageName

        val versionCode = runCatching { PackageInfoCompat.getLongVersionCode(packageInfo) }.getOrDefault(0L)
        val minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            applicationInfo?.minSdkVersion ?: 0
        } else {
            0
        }
        val abi = detectApkAbi(file)
        val sha256 = if (includeSha256) computeSha256(file) else ""

        return ApkArchiveMetadata(
            packageName = packageName,
            appName = appName,
            versionName = packageInfo.versionName,
            versionCode = versionCode,
            minSdk = minSdk,
            abi = abi,
            fileSize = file.length(),
            sha256 = sha256
        )
    }

    fun inspectSplitArchive(archiveFile: File, includeSha256: Boolean = false): ApkArchiveMetadata? {
        if (!archiveFile.isFile || archiveFile.length() == 0L) return null
        val tempDir = File(context.cacheDir, "inspect_split_${System.nanoTime()}").apply { mkdirs() }
        return try {
            var baseMeta: ApkArchiveMetadata? = null
            val detectedAbis = linkedSetOf<String>()
            ZipFile(archiveFile).use { zip ->
                val apkEntries = zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.lowercase(Locale.ROOT).endsWith(".apk") }
                    .toList()
                val sorted = apkEntries.sortedBy { entry ->
                    val name = entry.name.substringAfterLast('/').lowercase(Locale.ROOT)
                    when {
                        name == "base.apk" -> 0
                        name.startsWith("base") -> 1
                        !name.startsWith("config.") && !name.contains("split_config") -> 2
                        else -> 3
                    }
                }
                for (entry in sorted) {
                    val lower = entry.name.lowercase(Locale.ROOT)
                    when {
                        "arm64_v8a" in lower || "arm64-v8a" in lower -> detectedAbis.add("arm64-v8a")
                        "armeabi_v7a" in lower || "armeabi-v7a" in lower -> detectedAbis.add("armeabi-v7a")
                        "x86_64" in lower -> detectedAbis.add("x86_64")
                        "x86" in lower -> detectedAbis.add("x86")
                    }
                    if (baseMeta == null) {
                        val tmpApk = File(tempDir, "candidate_${System.nanoTime()}.apk")
                        zip.getInputStream(entry).use { input ->
                            tmpApk.outputStream().use { output -> input.copyTo(output) }
                        }
                        val meta = inspect(tmpApk, includeSha256 = false)
                        tmpApk.delete()
                        if (meta != null && meta.versionCode > 0L) {
                            baseMeta = meta
                        }
                    }
                }
            }
            val meta = baseMeta ?: return null
            val abi = when {
                detectedAbis.size == 1 -> detectedAbis.first()
                detectedAbis.size > 1 -> "universal"
                else -> meta.abi
            }
            meta.copy(
                abi = abi,
                fileSize = archiveFile.length(),
                sha256 = if (includeSha256) computeSha256(archiveFile) else ""
            )
        } catch (_: Throwable) {
            null
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun detectApkAbi(apkFile: File): String = runCatching {
        val abis = linkedSetOf<String>()
        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val name = entries.nextElement().name
                if (name.startsWith("lib/") && name.endsWith(".so")) {
                    val abi = name.removePrefix("lib/").substringBefore('/')
                    if (abi.isNotBlank() && !abi.contains('/')) {
                        abis.add(abi)
                    }
                }
            }
        }
        when {
            abis.isEmpty() -> "noarch"
            abis.size == 1 -> abis.first()
            else -> "universal"
        }
    }.getOrDefault("")

    private fun computeSha256(file: File): String = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")
}
