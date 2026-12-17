package com.morivia.tv.main

import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.Chapter
import com.morivia.tv.data.AddonSubtitle
import com.morivia.tv.data.Languages
import com.morivia.tv.data.MetaDetail
import com.morivia.tv.data.Stream
import com.morivia.tv.data.Video
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceRow
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SelectChip
import java.util.Locale

/** How far above the bottom edge subtitle words rest while the controls are hidden. */
internal val SUBTITLE_REST = 44.dp

/** Subtitles drawn by Morivia: white text with a dark outline above the bottom edge, and picture subtitles where the file puts them. */
@Composable
internal fun SubtitleLayer(cues: List<Cue>, lift: Dp, scale: Float = 1f, hdr: Boolean = false) {
    val settings = AppGraph.settings
    if (cues.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        for (cue in cues) {
            val bitmap = cue.bitmap ?: continue
            val width = if (cue.size != Cue.DIMEN_UNSET) maxWidth * cue.size else maxWidth * 0.5f
            val height = if (cue.bitmapHeight != Cue.DIMEN_UNSET) maxHeight * cue.bitmapHeight else width * (bitmap.height.toFloat() / bitmap.width)
            val position = if (cue.position != Cue.DIMEN_UNSET) cue.position else 0.5f
            val line = if (cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION) cue.line else 0.92f
            val left = maxWidth * position - when (cue.positionAnchor) {
                Cue.ANCHOR_TYPE_START -> 0.dp
                Cue.ANCHOR_TYPE_END -> width
                else -> width / 2
            }
            var top = maxHeight * line - when (cue.lineAnchor) {
                Cue.ANCHOR_TYPE_START -> 0.dp
                Cue.ANCHOR_TYPE_MIDDLE -> height / 2
                else -> height
            }
            // Pictures in the lower half move up with the words when the controls are shown.
            if (top > maxHeight / 2) top -= (lift - SUBTITLE_REST).coerceAtLeast(0.dp)
            Image(
                bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.offset(x = left, y = top).size(width, height),
            )
        }
        val text = cues.mapNotNull { cue ->
            val line = cue.text?.toString()?.trim().orEmpty()
            (if (settings.hideSoundDescriptions) withoutSoundDescriptions(line) else line).takeIf(String::isNotEmpty)
        }.joinToString("\n")
        if (text.isNotEmpty()) {
            val raise = (settings.subtitleRaise * 56).dp
            SubtitleText(text, scale, hdr, Modifier.align(Alignment.BottomCenter).padding(start = 80.dp, end = 80.dp, bottom = lift + raise))
        }
    }
}

private val SOUND_NOTES = Regex("\\[[^\\]]*]|\\([^)]*\\)|♪[^♪\\n]*♪")
private val SPEAKER_LABEL = Regex("^\\s*(-\\s*)?\\p{Lu}[\\p{Lu}0-9 .']{1,20}:\\s*")

/** Takes out what is written for those who cannot hear: [door slams], (sighs), music notes and NAME: labels. */
internal fun withoutSoundDescriptions(text: String): String = text
    .replace(SOUND_NOTES, "")
    .lines()
    .map { it.replace(SPEAKER_LABEL, "$1").trim() }
    .filter { line -> line.any { it.isLetterOrDigit() } }
    .joinToString("\n")

/** A group of rows in a side panel, with an optional small heading. */
internal data class PanelSection(val heading: String?, val choices: List<Choice>)

/**
 * A dark panel on the right side of the player with rows to pick from.
 * Focus starts on the chosen row and stays inside until Back closes it.
 */
@Composable
internal fun SidePanel(
    title: String,
    sections: List<PanelSection>,
    selected: String?,
    onPick: (String) -> Unit,
    note: String? = null,
    top: (@Composable () -> Unit)? = null,
    /** The row that gets the focus when it is not the selected one, such as a safe row ahead of a harmful one. */
    focusOn: String? = null,
) {
    // Flat list positions: a heading takes one place, every row one.
    val flat = remember(sections) {
        buildList {
            sections.forEach { s ->
                if (s.heading != null) add(null to s.heading)
                s.choices.forEach { add(it to null) }
            }
        }
    }
    // Headings have no choice, so they must not match when nothing is selected.
    val start = flat.indexOfFirst { it.first != null && it.first?.key == (focusOn ?: selected) }.let { if (it < 0) flat.indexOfFirst { e -> e.first != null } else it }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (start - 3).coerceAtLeast(0))
    val requester = remember { FocusRequester() }
    LaunchedEffect(sections.isNotEmpty()) {
        runCatching { requester.requestFocus() }
        // Again a moment later: rows that were just replaced give up the focus after the first try.
        withFrameNanos { }
        withFrameNanos { }
        runCatching { requester.requestFocus() }
    }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))) {
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .width(430.dp)
                .fillMaxHeight()
                .background(MoriviaColors.Dialog, RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp))
                .padding(start = 26.dp, end = 26.dp, top = 36.dp)
                .focusProperties { onExit = { cancelFocusChange() } }
                .focusGroup(),
        ) {
            BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(14.dp))
            top?.let {
                it()
                Spacer(Modifier.height(12.dp))
            }
            if (note != null) {
                BasicText(note, style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                Spacer(Modifier.height(10.dp))
            }
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                flat.forEachIndexed { index, (choice, heading) ->
                    if (choice == null) {
                        item("h$index") {
                            BasicText(
                                heading.orEmpty(),
                                modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp),
                                style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary),
                            )
                        }
                    } else {
                        item("c$index/${choice.key}") {
                            ChoiceRow(
                                choice,
                                chosen = choice.key == selected,
                                modifier = if (index == start) Modifier.focusRequester(requester) else Modifier,
                                onClick = { onPick(choice.key) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val OFF = "off"

/** Subtitles: off, the video's own tracks, and every add-on's files sorted with the profile's languages first. */
@OptIn(UnstableApi::class)
@Composable
internal fun SubtitlePanel(
    tracks: Tracks,
    addonSubtitles: List<AddonSubtitle>,
    loading: Boolean,
    chosenAddon: AddonSubtitle?,
    onOff: () -> Unit,
    onTrack: (Tracks.Group, Int) -> Unit,
    onAddon: (AddonSubtitle) -> Unit,
    onDismiss: () -> Unit,
) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val unknown = stringResource(R.string.player_unknown_language)
    val builtIn = stringResource(R.string.player_built_in)
    val forced = stringResource(R.string.player_forced)
    val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    val embedded = buildList {
        textGroups.forEachIndexed { g, group ->
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                if (format.id?.contains("morivia-sub-") == true || !group.isTrackSupported(i)) continue
                add(Triple("t$g/$i", group, i))
            }
        }
    }
    val selectedEmbedded = embedded.firstOrNull { (_, g, i) -> g.isTrackSelected(i) }?.first
    val listed = embedded.filter { (key, g, i) -> key == selectedEmbedded || listsSubtitle(g.getTrackFormat(i).language) }
    val anySelected = textGroups.any { it.isSelected }
    val selected = when {
        chosenAddon != null && anySelected -> "a${chosenAddon.url}"
        selectedEmbedded != null -> selectedEmbedded
        else -> OFF
    }

    val sections = buildList {
        add(PanelSection(null, listOf(Choice(OFF, stringResource(R.string.player_off)))))
        if (listed.isNotEmpty()) {
            add(
                PanelSection(
                    builtIn,
                    listed.map { (key, group, i) ->
                        val f = group.getTrackFormat(i)
                        Choice(key, trackName(f, unknown, i), listOfNotNull(f.label?.takeIf { it.isNotBlank() && it != f.language && !it.equals(Languages.name(f.language, unknown), true) }, forced.takeIf { f.selectionFlags and C.SELECTION_FLAG_FORCED != 0 }, codecName(f)).joinToString(" · ").ifBlank { null })
                    },
                ),
            )
        }
        addAll(addonSubtitleSections(addonSubtitles, unknown, chosenAddon))
    }
    SidePanel(
        title = stringResource(R.string.player_subtitles),
        sections = sections,
        selected = selected,
        note = if (loading) stringResource(R.string.player_looking_subtitles) else null,
        onPick = { key ->
            when {
                key == OFF -> onOff()
                key.startsWith("a") -> addonSubtitles.firstOrNull { "a${it.url}" == key }?.let(onAddon)
                else -> embedded.firstOrNull { it.first == key }?.let { (_, g, i) -> onTrack(g, i) }
            }
        },
    )
}

/** Whether the player's list shows a subtitle in [language]. */
internal fun listsSubtitle(language: String?): Boolean {
    val settings = AppGraph.settings
    if (!settings.onlyPreferredSubtitles) return true
    val wanted = listOfNotNull(wantedLanguage(settings.subtitleLanguage), wantedLanguage(settings.secondSubtitleLanguage))
    return wanted.isEmpty() || wanted.any { Languages.matches(language.orEmpty(), it) }
}

/** Add-on subtitle files by language, the profile's languages first so the wanted ones are a few presses away. */
internal fun addonSubtitleSections(files: List<AddonSubtitle>, unknown: String, chosen: AddonSubtitle? = null): List<PanelSection> {
    val settings = AppGraph.settings
    val preferred = listOfNotNull(
        wantedLanguage(settings.subtitleLanguage),
        wantedLanguage(settings.secondSubtitleLanguage),
        Locale.getDefault().language,
        "en",
    )
    return files
        .filter { it == chosen || listsSubtitle(it.lang) }
        .groupBy { Languages.name(it.lang, unknown) }
        .entries
        .sortedWith(
            compareBy(
                { entry -> preferred.indexOfFirst { Languages.matches(entry.value.first().lang, it) }.let { if (it < 0) preferred.size else it } },
                { it.key },
            ),
        )
        .map { (language, subs) ->
            PanelSection(language, subs.mapIndexed { n, s -> Choice("a${s.url}", "$language ${n + 1}", s.addon) })
        }
}

/** Audio: the video's languages with codec and channels. */
@OptIn(UnstableApi::class)
@Composable
internal fun AudioPanel(tracks: Tracks, onTrack: (Tracks.Group, Int) -> Unit, onDismiss: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val unknown = stringResource(R.string.player_unknown_language)
    val audio = buildList {
        tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.forEachIndexed { g, group ->
            for (i in 0 until group.length) if (group.isTrackSupported(i)) add(Triple("t$g/$i", group, i))
        }
    }
    val selected = audio.firstOrNull { (_, g, i) -> g.isTrackSelected(i) }?.first
    SidePanel(
        title = stringResource(R.string.player_audio),
        sections = listOf(
            PanelSection(
                null,
                audio.mapIndexed { n, (key, group, i) ->
                    val f = group.getTrackFormat(i)
                    Choice(key, trackName(f, unknown, n), listOfNotNull(f.label?.takeIf { it.isNotBlank() && it != f.language && !it.equals(Languages.name(f.language, unknown), true) }, *listOfNotNull(codecName(f), channels(f.channelCount)).filterNot { part -> f.label.orEmpty().contains(part, ignoreCase = true) }.toTypedArray()).joinToString(" · ").ifBlank { null })
                },
            ),
        ),
        selected = selected,
        note = if (audio.size <= 1) stringResource(R.string.player_no_tracks) else null,
        onPick = { key -> audio.firstOrNull { it.first == key }?.let { (_, g, i) -> onTrack(g, i) } },
    )
}

@Composable
internal fun SpeedPanel(speed: Float, onPick: (Float) -> Unit, onDismiss: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val normal = stringResource(R.string.player_normal)
    SidePanel(
        title = stringResource(R.string.player_speed),
        sections = listOf(PanelSection(null, SPEEDS.map { Choice(it.toString(), if (it == 1f) "${speedLabel(it)}  ·  $normal" else speedLabel(it)) })),
        selected = speed.toString(),
        onPick = { onPick(it.toFloat()) },
    )
}
/** The file's chapters; choosing one jumps there. */
@Composable
internal fun ChaptersPanel(chapters: List<Chapter>, positionMs: Long, onPick: (Chapter) -> Unit, onDismiss: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val numbered = stringResource(R.string.player_chapter_number)
    SidePanel(
        title = stringResource(R.string.player_chapters),
        sections = listOf(
            PanelSection(null, chapters.mapIndexed { i, c -> Choice(i.toString(), c.title ?: numbered.format(i + 1), chapterTime(c.startMs)) }),
        ),
        selected = chapters.indexOfLast { it.startMs <= positionMs }.coerceAtLeast(0).toString(),
        onPick = { onPick(chapters[it.toInt()]) },
    )
}

private fun chapterTime(ms: Long): String {
    val seconds = ms / 1000
    val minutes = seconds / 60 % 60
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, minutes, seconds % 60) else "%d:%02d".format(minutes, seconds % 60)
}


@Composable
internal fun AspectPanel(aspect: AspectMode, onPick: (AspectMode) -> Unit, onDismiss: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    SidePanel(
        title = stringResource(R.string.player_aspect),
        sections = listOf(PanelSection(null, AspectMode.entries.map { Choice(it.name, stringResource(it.label)) })),
        selected = aspect.name,
        onPick = { onPick(AspectMode.valueOf(it)) },
    )
}

/** Switch source without leaving the player; the video goes on from the same place. */
@Composable
internal fun SourcesPanel(sources: List<Stream>, current: Stream, onPick: (Stream) -> Unit, onDismiss: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val playingNow = stringResource(R.string.player_playing_now)
    val keyed = sources.mapIndexed { i, s -> "s$i" to s }
    SidePanel(
        title = stringResource(R.string.player_sources),
        sections = keyed.groupBy { it.second.addon }.map { (addon, list) ->
            PanelSection(
                addon,
                list.map { (key, s) ->
                    val name = listOfNotNull(s.quality, s.hdr, s.name.replace('\n', ' ').takeIf { it.isNotBlank() }).distinct().joinToString(" · ")
                    val detail = if (s == current) playingNow else listOfNotNull(s.description.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }, s.size).joinToString(" · ")
                    Choice(key, name.ifBlank { addon }, detail.ifBlank { null })
                },
            )
        },
        selected = keyed.firstOrNull { it.second == current }?.first,
        onPick = { key -> keyed.firstOrNull { it.first == key }?.let { onPick(it.second) } },
    )
}

/** Episodes by season; picking one looks for its sources. */
@Composable
internal fun EpisodesPanel(meta: MetaDetail, current: Video?, onPick: (Video) -> Unit, onDismiss: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val seasons = meta.seasons
    var season by rememberSaveable { mutableIntStateOf(current?.season ?: seasons.firstOrNull() ?: 1) }
    val episodes = meta.videos.filter { it.season == season }.sortedBy { it.episode ?: 0 }
    val specials = stringResource(R.string.detail_specials)
    Keyed(season) {
        SidePanel(
            title = stringResource(R.string.player_episodes),
            top = if (seasons.size > 1) {
                {
                    val entry423 = androidx.compose.foundation.lazy.rememberLazyListState()
                    LazyRow(state = entry423, modifier = Modifier.enterAtStart(entry423), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(seasons, key = { it }) { s ->
                            SelectChip(
                                if (s == 0) specials else stringResource(R.string.detail_season, s),
                                selected = s == season,
                                onClick = { season = s },
                            )
                        }
                    }
                }
            } else {
                null
            },
            sections = listOf(
                PanelSection(
                    null,
                    episodes.map { v ->
                        val number = v.episode?.let { stringResource(R.string.detail_episode, it) }
                        Choice(v.id, listOfNotNull(number, v.title.takeIf { it.isNotBlank() }).joinToString("  ·  "), v.released)
                    },
                ),
            ),
            selected = current?.id?.takeIf { id -> episodes.any { it.id == id } },
            onPick = { id -> episodes.firstOrNull { it.id == id }?.let(onPick) },
        )
    }
}

@Composable
private fun Keyed(value: Any, content: @Composable () -> Unit) = androidx.compose.runtime.key(value) { content() }

/** "Swedish", the track's label, or "Track 2". */
@Composable
private fun trackName(format: Format, unknown: String, index: Int): String {
    val language = format.language
    val label = format.label
    return when {
        language != null && !language.equals("und", true) -> Languages.name(language, unknown)
        !label.isNullOrBlank() -> label
        else -> stringResource(R.string.player_track, index + 1)
    }
}

private fun codecName(format: Format): String? = when (format.sampleMimeType) {
    MimeTypes.AUDIO_AAC -> "AAC"
    MimeTypes.AUDIO_AC3 -> "Dolby Digital"
    MimeTypes.AUDIO_E_AC3 -> "Dolby Digital Plus"
    MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Atmos"
    MimeTypes.AUDIO_AC4 -> "Dolby AC-4"
    MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
    MimeTypes.AUDIO_DTS -> "DTS"
    MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
    MimeTypes.AUDIO_DTS_EXPRESS -> "DTS Express"
    MimeTypes.AUDIO_OPUS -> "Opus"
    MimeTypes.AUDIO_VORBIS -> "Vorbis"
    MimeTypes.AUDIO_FLAC -> "FLAC"
    MimeTypes.AUDIO_MPEG -> "MP3"
    MimeTypes.TEXT_VTT -> "WebVTT"
    MimeTypes.APPLICATION_SUBRIP -> "SRT"
    MimeTypes.TEXT_SSA -> "ASS"
    MimeTypes.APPLICATION_PGS -> "PGS"
    MimeTypes.APPLICATION_TTML -> "TTML"
    MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_CEA708 -> "CC"
    else -> null
}

@Composable
private fun channels(count: Int): String? = when (count) {
    Format.NO_VALUE, 0 -> null
    1 -> stringResource(R.string.player_channels_mono)
    2 -> stringResource(R.string.player_channels_stereo)
    6 -> "5.1"
    8 -> "7.1"
    else -> stringResource(R.string.player_channels_count, count)
}
