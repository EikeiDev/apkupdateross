package com.apkupdateross.repository

import android.util.Log
import com.apkupdateross.data.apkpure.AppInfoForUpdate
import com.apkupdateross.data.apkpure.AppUpdateResponse
import com.apkupdateross.data.apkpure.DeviceHeader
import com.apkupdateross.data.apkpure.GetAppUpdate
import com.apkupdateross.data.apkpure.toAppUpdate
import com.apkupdateross.data.ui.AppInstalled
import com.apkupdateross.data.ui.ReleaseType
import com.apkupdateross.prefs.Prefs
import com.apkupdateross.service.ApkPureService
import com.google.gson.Gson
import io.github.g00fy2.versioncompare.Version
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow


class ApkPureRepository(
    gson: Gson,
    private val service: ApkPureService,
    private val prefs: Prefs
) {

    private val header = gson.toJson(DeviceHeader())

    suspend fun updates(apps: List<AppInstalled>) = flow {
        val allowDowngrade = prefs.installMode.get() > 0
        val appsByPackage = apps.associateBy { it.packageName }
        val info = apps.map { app ->
            val requestCode = if (allowDowngrade && app.versionCode > Int.MAX_VALUE.toLong()) 1L else app.versionCode
            AppInfoForUpdate(app.packageName, requestCode)
        }
        val r = service.getAppUpdate(header, GetAppUpdate(info))
        val updates = r.app_update_response
            .mapNotNull { item ->
                val installed = appsByPackage[item.package_name] ?: return@mapNotNull null
                if (!filterSignature(item.sign, installed.signature)) return@mapNotNull null
                if (!filterRelease(item)) return@mapNotNull null
                if (isUnsupportedPlatformVariant(
                        versionName = item.version_name,
                        label = item.label,
                        versionCode = item.version_code,
                        installedVersionName = installed.version,
                        installedVersionCode = installed.versionCode
                    )
                ) return@mapNotNull null
                val isNewer = when {
                    item.version_code > installed.versionCode -> true
                    allowDowngrade && installed.versionCode > Int.MAX_VALUE.toLong() ->
                        runCatching { Version(item.version_name) > Version(installed.version) }.getOrDefault(false)
                    else -> false
                }
                if (!isNewer) return@mapNotNull null
                item.toAppUpdate(installed)
            }
        emit(updates)
    }

    suspend fun search(text: String) = flow {
        val response = service.search(header, text)
        val info = response.data.data.mapNotNull { d ->
            d.data.firstOrNull()?.takeIf { !it.ad }?.app_info?.let {
                AppInfoForUpdate(it.package_name, 0L, false)
            }
        }
        val r = service.getAppUpdate(header, GetAppUpdate(info))
        val updates = r.app_update_response
            .filter(::filterRelease)
            .filterNot { item ->
                isUnsupportedPlatformVariant(
                    versionName = item.version_name,
                    label = item.label,
                    versionCode = item.version_code
                )
            }
            .map { it.toAppUpdate(null) }
        emit(Result.success(updates))
    }.catch {
        Log.e("ApkPureRepository", it.message, it)
        emit(Result.failure(it))
    }

    private fun filterRelease(update: AppUpdateResponse): Boolean =
        ReleaseType.from(update.version_name, update.label).isAllowed(
            ignoreAlpha = prefs.ignoreAlpha.get(),
            ignoreBeta = prefs.ignoreBeta.get(),
            ignorePreRelease = prefs.ignorePreRelease.get()
        )

    private fun filterSignature(signatures: List<String>, signature: String) = when {
        signatures.isEmpty() -> true
        signatures.contains(signature) -> true
        else -> false
    }

}

private val CHROME_OS_VARIANT_REGEX = Regex(
    """(?:^|[\s._\-(\[/])(?:cros|chrome\s*os)(?=$|[\s._\-)\]/])""",
    RegexOption.IGNORE_CASE
)
private val WEAR_OS_VARIANT_REGEX = Regex(
    """(?:^|[\s._\-(\[/])wear\s*os(?=$|[\s._\-)\]/])""",
    RegexOption.IGNORE_CASE
)
private const val CROS_STUB_VERSION_CODE = 2_000_000_000L

/**
 * Filters out ChromeOS TWA/PWA stub APKs (such as `2000000000.0.0-CrOS` with versionCode 2000000000)
 * and standalone Wear OS builds that stores like APKPure occasionally serve as the "latest" update
 * for regular Android phone apps.
 */
internal fun isUnsupportedPlatformVariant(
    versionName: String,
    label: String = "",
    versionCode: Long = 0L,
    installedVersionName: String = "",
    installedVersionCode: Long = 0L
): Boolean {
    val installedIsCros = CHROME_OS_VARIANT_REGEX.containsMatchIn(installedVersionName) ||
        installedVersionCode >= CROS_STUB_VERSION_CODE
    if (!installedIsCros) {
        if (CHROME_OS_VARIANT_REGEX.containsMatchIn(versionName) ||
            CHROME_OS_VARIANT_REGEX.containsMatchIn(label)
        ) {
            return true
        }
        if (versionCode == CROS_STUB_VERSION_CODE &&
            (installedVersionCode == 0L || installedVersionCode < 1_900_000_000L)
        ) {
            return true
        }
        if (versionName.trim().startsWith("2000000000.")) {
            return true
        }
    }

    val installedIsWear = WEAR_OS_VARIANT_REGEX.containsMatchIn(installedVersionName)
    if (!installedIsWear && WEAR_OS_VARIANT_REGEX.containsMatchIn(versionName)) {
        return true
    }

    return false
}
