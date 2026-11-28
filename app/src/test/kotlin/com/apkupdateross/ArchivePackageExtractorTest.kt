package com.apkupdateross

import com.apkupdateross.data.ui.Link
import com.apkupdateross.data.ui.isArchiveDownloadUrl
import com.apkupdateross.data.ui.isMultiPartOrArchive
import com.apkupdateross.util.ArchiveErrorReason
import com.apkupdateross.util.ArchiveExtractionException
import com.apkupdateross.util.ArchivePackageExtractor
import com.apkupdateross.util.ArchivePartInput
import com.apkupdateross.util.ExtractedPackage
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchivePackageExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsSingleApkFromZip() {
        val fakeApk = createFakeApk(tempFolder.newFile("demo.apk"), "apk-payload")
        val zipFile = tempFolder.newFile("release.zip")
        createZip(zipFile, mapOf("nested/App_1.0.apk" to fakeApk.readBytes(), "readme.txt" to "hi".toByteArray()))

        val workDir = tempFolder.newFolder("work_single")
        val extracted = ArchivePackageExtractor.extract(
            parts = listOf(ArchivePartInput(zipFile, "release.zip")),
            workDir = workDir
        )
        assertTrue(extracted is ExtractedPackage.SingleApk)
        val apk = (extracted as ExtractedPackage.SingleApk).apk
        assertEquals("App_1.0.apk", apk.name)
        assertEquals(fakeApk.length(), apk.length())
    }

    @Test
    fun extractsSplitApkBundleWithBaseFirst() {
        val baseBytes = createFakeApk(tempFolder.newFile("base.apk"), "base").readBytes()
        val abiBytes = createFakeApk(tempFolder.newFile("config.arm64_v8a.apk"), "abi").readBytes()
        val zipFile = tempFolder.newFile("bundle.zip")
        createZip(zipFile, mapOf("config.arm64_v8a.apk" to abiBytes, "base.apk" to baseBytes))

        val extracted = ArchivePackageExtractor.extract(
            parts = listOf(ArchivePartInput(zipFile, "bundle.zip")),
            workDir = tempFolder.newFolder("work_bundle")
        )
        assertTrue(extracted is ExtractedPackage.MultipleApks)
        val apks = (extracted as ExtractedPackage.MultipleApks).apks
        assertEquals(listOf("base.apk", "config.arm64_v8a.apk"), apks.map { it.name })
    }

    @Test
    fun selectsCompatibleAbiFromMultiStandaloneApkZip() {
        val v7Bytes = createFakeApk(tempFolder.newFile("App_armeabi-v7a.apk"), "v7").readBytes()
        val v8Bytes = createFakeApk(tempFolder.newFile("App_arm64-v8a.apk"), "v8").readBytes()
        val zipFile = tempFolder.newFile("multi_abi.zip")
        createZip(zipFile, mapOf("App_armeabi-v7a.apk" to v7Bytes, "App_arm64-v8a.apk" to v8Bytes))

        val extracted = ArchivePackageExtractor.extract(
            parts = listOf(ArchivePartInput(zipFile, "multi_abi.zip")),
            workDir = tempFolder.newFolder("work_abi"),
            supportedAbis = listOf("arm64-v8a", "armeabi-v7a")
        )
        assertTrue(extracted is ExtractedPackage.SingleApk)
        assertEquals("App_arm64-v8a.apk", (extracted as ExtractedPackage.SingleApk).apk.name)
    }

    @Test
    fun reassemblesNumberedByteSplitZipAndApk() {
        val fakeApk = createFakeApk(tempFolder.newFile("big.apk"), "X".repeat(20_000))
        val zipFile = tempFolder.newFile("big.zip")
        createZip(zipFile, mapOf("BigApp_2.0.apk" to fakeApk.readBytes()))

        val allZipBytes = zipFile.readBytes()
        val mid = allZipBytes.size / 2
        val part1 = tempFolder.newFile("p1").apply { writeBytes(allZipBytes.copyOfRange(0, mid)) }
        val part2 = tempFolder.newFile("p2").apply { writeBytes(allZipBytes.copyOfRange(mid, allZipBytes.size)) }

        val extractedZip = ArchivePackageExtractor.extract(
            parts = listOf(
                ArchivePartInput(part2, "BigApp_2.0.zip.002"),
                ArchivePartInput(part1, "BigApp_2.0.zip.001")
            ),
            workDir = tempFolder.newFolder("work_split_zip")
        )
        assertTrue(extractedZip is ExtractedPackage.SingleApk)
        assertEquals(fakeApk.length(), (extractedZip as ExtractedPackage.SingleApk).apk.length())

        val allApkBytes = fakeApk.readBytes()
        val apkMid = allApkBytes.size / 2
        val apkP1 = tempFolder.newFile("ap1").apply { writeBytes(allApkBytes.copyOfRange(0, apkMid)) }
        val apkP2 = tempFolder.newFile("ap2").apply { writeBytes(allApkBytes.copyOfRange(apkMid, allApkBytes.size)) }
        val extractedApk = ArchivePackageExtractor.extract(
            parts = listOf(
                ArchivePartInput(apkP1, "Direct_1.0.apk.001"),
                ArchivePartInput(apkP2, "Direct_1.0.apk.002")
            ),
            workDir = tempFolder.newFolder("work_split_apk")
        )
        assertTrue(extractedApk is ExtractedPackage.SingleApk)
        assertEquals(fakeApk.length(), (extractedApk as ExtractedPackage.SingleApk).apk.length())
    }

    @Test
    fun extractsWinZipSplitVolumes() {
        // Create incompressible-ish payload > 64KB so zip4j splits across .z01 + .zip
        val payloadDir = tempFolder.newFolder("winzip_src")
        val bigApk = File(payloadDir, "WinZipApp.apk")
        val randomBytes = ByteArray(140_000) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
        ZipOutputStream(FileOutputStream(bigApk)).use { zos ->
            zos.setLevel(0)
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("manifest".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("assets/blob.bin"))
            zos.write(randomBytes)
            zos.closeEntry()
        }

        val splitDir = tempFolder.newFolder("winzip_parts")
        val splitMain = File(splitDir, "WinZipApp.zip")
        ZipFile(splitMain).use { zf ->
            val params = ZipParameters().apply {
                compressionMethod = net.lingala.zip4j.model.enums.CompressionMethod.STORE
            }
            zf.createSplitZipFile(listOf(bigApk), params, true, 65_536L)
        }
        val volumeFiles = splitDir.listFiles()?.sortedBy { it.name }.orEmpty()
        assertTrue("Expected split .z01 and .zip files, got: ${volumeFiles.map { it.name }}", volumeFiles.size >= 2)

        val extracted = ArchivePackageExtractor.extract(
            parts = volumeFiles.map { ArchivePartInput(it, it.name) },
            workDir = tempFolder.newFolder("work_winzip")
        )
        assertTrue(extracted is ExtractedPackage.SingleApk)
        assertEquals("WinZipApp.apk", (extracted as ExtractedPackage.SingleApk).apk.name)
        assertEquals(bigApk.length(), extracted.apk.length())
    }

    @Test
    fun rejectsZipSlipAndEmptyArchive() {
        val evilZip = tempFolder.newFile("evil.zip")
        createZip(evilZip, mapOf("../escape.apk" to "bad".toByteArray()))
        val slipError = runCatching {
            ArchivePackageExtractor.extract(
                parts = listOf(ArchivePartInput(evilZip, "evil.zip")),
                workDir = tempFolder.newFolder("work_slip")
            )
        }.exceptionOrNull()
        assertTrue(slipError is ArchiveExtractionException)
        assertEquals(ArchiveErrorReason.CORRUPT_ARCHIVE, (slipError as ArchiveExtractionException).reason)

        val noApkZip = tempFolder.newFile("docs.zip")
        createZip(noApkZip, mapOf("readme.txt" to "hello".toByteArray()))
        val emptyError = runCatching {
            ArchivePackageExtractor.extract(
                parts = listOf(ArchivePartInput(noApkZip, "docs.zip")),
                workDir = tempFolder.newFolder("work_no_apk")
            )
        }.exceptionOrNull()
        assertTrue(emptyError is ArchiveExtractionException)
        assertEquals(ArchiveErrorReason.NO_APK_FOUND, (emptyError as ArchiveExtractionException).reason)
    }

    @Test
    fun detectsArchiveAndMultiPartUrls() {
        assertTrue("https://4pda.to/forum/dl/post/1/app.zip".isArchiveDownloadUrl())
        assertTrue("https://4pda.to/forum/dl/post/1/app.rar".isArchiveDownloadUrl())
        assertTrue("https://4pda.to/forum/dl/post/1/app.zip.001".isArchiveDownloadUrl())
        assertTrue("https://4pda.to/forum/dl/post/1/app.part1.rar".isArchiveDownloadUrl())
        assertTrue("https://4pda.to/forum/dl/post/1/app.z01".isArchiveDownloadUrl())
        assertFalse("https://4pda.to/forum/dl/post/1/app.apk".isArchiveDownloadUrl())
        assertFalse("https://4pda.to/forum/dl/post/1/app.apks".isArchiveDownloadUrl())

        val multiLink = Link.Url(
            link = "https://4pda.to/forum/dl/post/1/app.apk.001",
            partUrls = listOf(
                "https://4pda.to/forum/dl/post/1/app.apk.001",
                "https://4pda.to/forum/dl/post/2/app.apk.002"
            )
        )
        assertTrue(multiLink.isMultiPartOrArchive())
    }

    private fun createFakeApk(target: File, marker: String): File {
        createZip(target, mapOf("AndroidManifest.xml" to marker.toByteArray()))
        return target
    }

    private fun createZip(target: File, entries: Map<String, ByteArray>) {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
    }
}
