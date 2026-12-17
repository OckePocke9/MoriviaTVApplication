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
        "ru", "se", "sk", "sl", "sq", "sr", "sv", "uk", "smn", "an", "smj", "sms", "cv", "ba", "kw", "gv", "csb", "wa", "sma", "li", "yi", "ka", "hy", "fur", "la", "dsb", "hsb", "ast", "sc", "gsw", "nds", "co", "oc", "tt", "kk", "az", "tr",
    )

    /** The chosen language, or "" (the device's own) when it is not one Morivia has any more. */
    val chosen: String get() = AppPrefs.language.takeIf { it in TAGS }.orEmpty()

    /** A language's name in that language. */
    fun name(tag: String): String {
        OWN_NAMES[tag]?.let { return it }
        val locale = Locale.forLanguageTag(tag)
        return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }

    /** Names the device may not know in their own language (it would show the code or the English name). */
    private val OWN_NAMES = mapOf<String, String>(
        "smn" to "Anarâškielâ",
        "an" to "Aragonés",
        "smj" to "Julevsámegiella",
        "sms" to "Sääʹmǩiõll",
        "cv" to "Чӑвашла",
        "ba" to "Башҡорт теле",
        "kw" to "Kernewek",
        "gv" to "Gaelg",
        "csb" to "Kaszëbsczi",
        "wa" to "Walon",
        "sma" to "Åarjelsaemien gïele",
        "li" to "Limburgs",
        "yi" to "ייִדיש",
        "ka" to "ქართული",
        "hy" to "Հայերեն",
        "fur" to "Furlan",
        "la" to "Latina",
        "dsb" to "Dolnoserbšćina",
        "hsb" to "Hornjoserbšćina",
        "ast" to "Asturianu",
        "sc" to "Sardu",
        "gsw" to "Schwiizertüütsch",
        "nds" to "Plattdüütsch",
        "co" to "Corsu",
        "oc" to "Occitan",
        "tt" to "Татар теле",
        "kk" to "Қазақ тілі",
        "az" to "Azərbaycan dili",
        "tr" to "Türkçe",
    )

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
