package com.morivia.tv.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The names of services, sites, players and formats stand as they are in every language: never translated or respelled.
 * Morivia's own name may be bent (Morivii, Moriviju), in its own letters.
 */
class NamesInLanguagesTest {
    private val names = listOf(
        "Trakt", "Simkl", "MDBList", "TMDB", "IMDb", "TVDB", "Rotten Tomatoes", "Metacritic", "Letterboxd", "MyAnimeList",
        "Kitsu", "AniList", "TorBox", "Real-Debrid", "AllDebrid", "Premiumize", "Debrid-Link", "Jellyfin", "Emby", "Plex",
        "YouTube", "GitHub", "Google TV", "Android TV", "Dolby Vision", "Dolby Digital", "Dolby", "Atmos", "MPV", "M3U",
        "Xtream Codes", "XMLTV", "IntroDB", "Anime-Skip", "HDR10", "Quick Connect", "Morivi",
    )

    /** A hyphen may stand for a space, as where German joins words (Quick-Connect-Code). */
    private fun count(text: String, name: String) = text.replace('-', ' ').split(name.replace('-', ' ')).size - 1

    private fun texts(file: File): Map<String, String> =
        Regex("<string name=\"([^\"]*)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(file.readText())
            .associate { it.groupValues[1] to it.groupValues[2] }

    @Test
    fun everyNameStandsUnchangedInEveryLanguage() {
        val res = File("src/main/res")
        val english = texts(File(res, "values/strings.xml"))
        val languages = res.listFiles().orEmpty().filter { it.name.startsWith("values-") && File(it, "strings.xml").exists() }
        assertTrue("languages: ${languages.size}", languages.size >= 75)
        val changed = languages.flatMap { language ->
            val own = texts(File(language, "strings.xml"))
            english.flatMap { (key, text) ->
                val translated = own[key] ?: return@flatMap emptyList()
                names.filter { count(translated, it) < count(text, it) }.map { "${language.name} $key: $it" }
            }
        }
        assertEquals(emptyList<String>(), changed)
    }
}
