package com.morivia.tv.data

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/** The language Morivia is shown in: the device's own, or one chosen in Appearance. */
object AppLanguage {
    /** Morivia's languages: English and the languages of Europe. */
    val TAGS = listOf(
        "en", "sr-Latn", "be", "bg", "br", "bs", "ca", "cs", "cy", "da", "de", "el", "es", "et", "eu", "fi", "fo", "fr", "fy",
        "ga", "gd", "gl", "hr", "hu", "is", "it", "lb", "lt", "lv", "mk", "mt", "nl", "nn", "no", "pl", "pt-PT", "rm", "ro",
        "ru", "se", "sk", "sl", "sq", "sr", "sv", "uk",
    )

    /** The chosen language, or "" (the device's own) when it is not one Morivia has any more. */
    val chosen: String get() = AppPrefs.language.takeIf { it in TAGS }.orEmpty()

    /** A language's name in that language. */
    fun name(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }

    private var cached: Pair<String, Context>? = null

    /** [base], reading texts in the chosen language; dates and language names follow it too. */
    fun wrap(base: Context): Context {
        val tag = chosen
        if (tag.isEmpty()) {
            Locale.setDefault(Resources.getSystem().configuration.locales[0])
            return base
        }
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }

    /** Makes the chosen language the default locale again; Android resets it on configuration changes. */
    fun keepDefault() {
        val tag = chosen
        Locale.setDefault(if (tag.isEmpty()) Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(tag))
    }

    /** [wrap] for texts read outside the screen, made once per language. */
    fun texts(base: Context): Context {
        val tag = chosen
        if (tag.isEmpty()) return base
        cached?.let { if (it.first == tag) return it.second }
        return wrap(base).also { cached = tag to it }
    }
}
