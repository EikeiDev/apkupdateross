package com.apkupdateross.util

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

object LocaleHelper {
	const val LANG_SYSTEM = ""
	const val LANG_EN = "en"
	const val LANG_RU = "ru"
	const val LANG_ZH_HANS = "zh-Hans"
	const val LANG_ZH_HANT = "zh-Hant"

	fun currentTag(context: Context, fallback: String): String {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return fallback
		val manager = context.getSystemService(LocaleManager::class.java) ?: return fallback
		val locales = manager.applicationLocales
		return if (locales.isEmpty) LANG_SYSTEM else locales[0]?.toLanguageTag().orEmpty()
	}

	fun applyLanguage(context: Context, languageTag: String) {
		val normalized = normalizeTag(languageTag)
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
			val manager = context.getSystemService(LocaleManager::class.java)
			manager?.applicationLocales = if (normalized.isEmpty()) {
				LocaleList.getEmptyLocaleList()
			} else {
				LocaleList.forLanguageTags(normalized)
			}
		} else {
			val locale = if (normalized.isEmpty()) android.content.res.Resources.getSystem().configuration.locales[0]!! else Locale.forLanguageTag(normalized)
			Locale.setDefault(locale)
		}
	}

	fun wrapContext(base: Context, languageTag: String): Context {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
		val normalized = normalizeTag(languageTag)
		if (normalized.isEmpty()) return base
		val locale = Locale.forLanguageTag(normalized)
		Locale.setDefault(locale)
		val config = Configuration(base.resources.configuration)
		config.setLocale(locale)
		return base.createConfigurationContext(config)
	}

	fun normalizeTag(tag: String): String {
		val locale = Locale.forLanguageTag(tag.trim().replace('_', '-'))
		return when (locale.language) {
			LANG_EN -> LANG_EN
			LANG_RU -> LANG_RU
			"zh" -> when (locale.script) {
				"Hant" -> LANG_ZH_HANT
				"Hans" -> LANG_ZH_HANS
				else -> if (locale.country in setOf("TW", "HK", "MO")) LANG_ZH_HANT else LANG_ZH_HANS
			}
			else -> LANG_SYSTEM
		}
	}

	private val tags = listOf(LANG_SYSTEM, LANG_EN, LANG_RU, LANG_ZH_HANS, LANG_ZH_HANT)

	fun indexForTag(tag: String): Int = tags.indexOf(normalizeTag(tag)).coerceAtLeast(0)

	fun tagForIndex(index: Int): String = tags.getOrElse(index) { LANG_SYSTEM }
}
