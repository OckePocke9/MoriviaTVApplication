package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import com.morivia.tv.design.Reveal
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.DolbyVision
import com.morivia.tv.data.Languages
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.StereoMix
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.design.TextEntryDialog

/** Every ISO 639-1 language, for the audio, subtitle and source language pickers. */
internal val PLAYBACK_LANGUAGES = listOf(
    "aa", "ab", "ae", "af", "ak", "am", "an", "ar", "as", "av", "ay", "az", "ba", "be", "bg", "bi", "bm", "bn", "bo", "br",
    "bs", "ca", "ce", "ch", "co", "cr", "cs", "cu", "cv", "cy", "da", "de", "dv", "dz", "ee", "el", "en", "eo", "es", "et",
    "eu", "fa", "ff", "fi", "fj", "fo", "fr", "fy", "ga", "gd", "gl", "gn", "gu", "gv", "ha", "he", "hi", "ho", "hr", "ht",
    "hu", "hy", "hz", "ia", "id", "ie", "ig", "ii", "ik", "io", "is", "it", "iu", "ja", "jv", "ka", "kg", "ki", "kj", "kk",
    "kl", "km", "kn", "ko", "kr", "ks", "ku", "kv", "kw", "ky", "la", "lb", "lg", "li", "ln", "lo", "lt", "lu", "lv", "mg",
    "mh", "mi", "mk", "ml", "mn", "mr", "ms", "mt", "my", "na", "nb", "nd", "ne", "ng", "nl", "nn", "no", "nr", "nv", "ny",
    "oc", "oj", "om", "or", "os", "pa", "pi", "pl", "ps", "pt", "qu", "rm", "rn", "ro", "ru", "rw", "sa", "sc", "sd", "se",
    "sg", "si", "sk", "sl", "sm", "sn", "so", "sq", "sr", "ss", "st", "su", "sv", "sw", "ta", "te", "tg", "th", "ti", "tk",
    "tl", "tn", "to", "tr", "ts", "tt", "tw", "ty", "ug", "uk", "ur", "uz", "ve", "vi", "vo", "wa", "wo", "xh", "yi", "yo",
    "za", "zh", "zu",
)

/** [PLAYBACK_LANGUAGES] as choices, named in the app's language and in its alphabetical order. */
internal fun languageChoices(unknown: String): List<Choice> {
    val order = java.text.Collator.getInstance(java.util.Locale.getDefault())
    return PLAYBACK_LANGUAGES.map { Choice(it, Languages.name(it, unknown)) }.sortedWith { a, b -> order.compare(a.label, b.label) }
}

/** Ready-made rules for Smart match: a name and the pattern a source's name and details must contain. */
internal val MATCH_PRESETS = listOf(
    "4K" to "2160p|\\b4k\\b|uhd",
    "1080p" to "1080p",
    "WEB" to "web[ .-]?(dl|rip)",
    "BluRay" to "blu-?ray|bdrip|remux",
    "English" to "\\b(eng|english)\\b",
)

private enum class PlaybackDialog { None, Autoplay, Rule, Wait, Player, Subtitles, SecondSubtitles, Audio, Size, CustomRule, Decoders, Channels, Dolby, UpNext, AnimePlayer }

/** Settings → Playback: how a source is chosen, which player opens it, languages and subtitle size. */
@Composable
internal fun PlaybackPane() {
    val s = AppGraph.settings
    val d = AppGraph.defaults
    var dialog by remember { mutableStateOf(PlaybackDialog.None) }
    var consent by remember { mutableStateOf(false) }
    val essential = AppGraph.experience.essential
    val unknown = stringResource(R.string.player_unknown_language)

    val autoplayLabel = when (s.autoplay) {
        ProfileSettings.AUTOPLAY_FIRST -> stringResource(R.string.playback_autoplay_first)
        ProfileSettings.AUTOPLAY_MATCH -> stringResource(R.string.playback_autoplay_match)
        else -> stringResource(R.string.playback_autoplay_manual)
    }
    val playerLabel = when (s.playerChoice) {
        ProfileSettings.PLAYER_MPV -> stringResource(R.string.playback_player_mpv)
        ProfileSettings.PLAYER_EXTERNAL -> stringResource(R.string.playback_player_external)
        ProfileSettings.PLAYER_ASK -> stringResource(R.string.playback_player_ask)
        else -> stringResource(R.string.playback_player_internal)
    }
    val animeLabel = when (s.animePlayer) {
        ProfileSettings.PLAYER_MPV -> stringResource(R.string.playback_player_mpv)
        ProfileSettings.PLAYER_INTERNAL -> stringResource(R.string.playback_player_internal)
        else -> stringResource(R.string.playback_player_same)
    }
    val auto = stringResource(R.string.playback_language_auto)
    val off = stringResource(R.string.player_off)
    val device = stringResource(R.string.playback_language_device)
    fun languageLabel(code: String) = when (code) {
        ProfileSettings.LANGUAGE_AUTO -> auto
        ProfileSettings.LANGUAGE_OFF -> off
        ProfileSettings.LANGUAGE_DEVICE -> device
        else -> Languages.name(code, unknown)
    }
    val ruleLabel = MATCH_PRESETS.firstOrNull { it.second == s.autoplayRegex }?.first ?: s.autoplayRegex.ifBlank { "—" }
    val deviceDecoders = stringResource(R.string.playback_decoders_device)
    val autoDecoders = stringResource(R.string.playback_decoders_auto)
    val appDecoders = stringResource(R.string.playback_decoders_app)
    fun decoderLabel(value: String) = when (value) {
        ProfileSettings.DECODERS_DEVICE -> deviceDecoders
        ProfileSettings.DECODERS_APP -> appDecoders
        else -> autoDecoders
    }
    val dolbyNames = mapOf(
        DolbyVision.AUTO to stringResource(R.string.playback_dolby_auto),
        DolbyVision.BASE to stringResource(R.string.playback_dolby_base),
        DolbyVision.CONVERT to stringResource(R.string.playback_dolby_convert),
        DolbyVision.PASS to stringResource(R.string.playback_dolby_pass),
        DolbyVision.STRIP to stringResource(R.string.playback_dolby_strip),
    )
    fun dolbyLabel(value: String) = dolbyNames[value] ?: dolbyNames.getValue(DolbyVision.AUTO)
    val anyChannels = stringResource(R.string.playback_channels_any)
    fun channelLabel(count: Int) = when (count) {
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> anyChannels
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_playback))
        Heading(stringResource(R.string.playback_sources))
        SettingRow(stringResource(R.string.playback_autoplay), subtitle = autoplayLabel, isDefault = s.autoplay == d.autoplay, onClick = { dialog = PlaybackDialog.Autoplay })
        Reveal(s.autoplay == ProfileSettings.AUTOPLAY_MATCH) {
            SettingRow(stringResource(R.string.playback_rule), subtitle = ruleLabel, isDefault = s.autoplayRegex == MATCH_PRESETS[1].second, onClick = { dialog = PlaybackDialog.Rule })
        }
        Reveal(s.autoplay != ProfileSettings.AUTOPLAY_MANUAL) {
            SettingRow(
                stringResource(R.string.playback_wait),
                subtitle = stringResource(R.string.playback_seconds, s.sourceWaitSeconds),
                isDefault = s.sourceWaitSeconds == d.sourceWaitSeconds,
                onClick = { dialog = PlaybackDialog.Wait },
            )
        }
        Reveal(!essential) {
            AutoplayRules()
            SettingRow(stringResource(R.string.playback_player), subtitle = playerLabel, isDefault = s.playerChoice == d.playerChoice, onClick = { dialog = PlaybackDialog.Player })
            Reveal(com.morivia.tv.data.MpvEngine.supported) {
                SettingRow(stringResource(R.string.playback_anime_player), subtitle = animeLabel, isDefault = s.animePlayer == d.animePlayer, onClick = { dialog = PlaybackDialog.AnimePlayer })
                SettingToggle(
                    stringResource(R.string.playback_mpv_on_fail),
                    subtitle = stringResource(R.string.playback_mpv_on_fail_sub),
                    default = d.mpvOnFail, checked = s.mpvOnFail,
                    onChange = s::changeMpvOnFail,
                )
            }
        }
        SettingToggle(
            stringResource(R.string.playback_next_episode),
            subtitle = stringResource(R.string.playback_next_episode_sub),
            default = d.autoplayNext, checked = s.autoplayNext,
            onChange = s::changeAutoplayNext,
        )
        Reveal(s.autoplayNext) {
            SettingRow(stringResource(R.string.up_next_when), subtitle = upNextLabel(s.upNextAt), isDefault = s.upNextAt == d.upNextAt, onClick = { dialog = PlaybackDialog.UpNext })
        }
        SettingToggle(
            stringResource(R.string.playback_p2p),
            subtitle = stringResource(if (AppGraph.debrid.resolving) R.string.playback_p2p_debrid else R.string.playback_p2p_sub),
            default = d.p2pAllowed,
            checked = s.p2pAllowed,
            onChange = { on -> if (on) consent = true else s.changeP2pAllowed(false) },
        )
        Heading(stringResource(R.string.playback_languages))
        SettingRow(stringResource(R.string.player_subtitles), subtitle = languageLabel(s.subtitleLanguage), isDefault = s.subtitleLanguage == d.subtitleLanguage, onClick = { dialog = PlaybackDialog.Subtitles })
        SettingToggle(
            stringResource(R.string.playback_addon_subtitles),
            subtitle = stringResource(R.string.playback_addon_subtitles_sub),
            default = d.addonSubtitlesFirst, checked = s.addonSubtitlesFirst,
            onChange = s::changeAddonSubtitlesFirst,
        )
        SettingToggle(
            stringResource(R.string.playback_subtitles_preferred),
            subtitle = stringResource(R.string.playback_subtitles_preferred_sub),
            default = d.subtitlesPreferredOnly, checked = s.subtitlesPreferredOnly,
            onChange = s::changeSubtitlesPreferredOnly,
        )
        Reveal(!essential) {
            SettingRow(
                stringResource(R.string.playback_second_subtitles),
                subtitle = languageLabel(s.secondSubtitleLanguage),
                isDefault = s.secondSubtitleLanguage == d.secondSubtitleLanguage,
                onClick = { dialog = PlaybackDialog.SecondSubtitles },
            )
        }
        SettingRow(stringResource(R.string.player_audio), subtitle = languageLabel(s.audioLanguage), isDefault = s.audioLanguage == d.audioLanguage, onClick = { dialog = PlaybackDialog.Audio })
        SettingRow(stringResource(R.string.playback_subtitle_size), subtitle = java.text.NumberFormat.getPercentInstance().format(s.subtitleSize / 100.0), isDefault = s.subtitleSize == d.subtitleSize, onClick = { dialog = PlaybackDialog.Size })
        // The rest is for the Advanced experience.
        Reveal(!essential) {
        Heading(stringResource(R.string.playback_player_section))
        SettingToggle(stringResource(R.string.playback_skip_auto), default = d.skipIntroAuto, checked = s.skipIntroAuto, onChange = s::changeSkipIntroAuto)
        SettingToggle(stringResource(R.string.playback_skip_recap_auto), default = d.skipRecapAuto, checked = s.skipRecapAuto, onChange = s::changeSkipRecapAuto)
        SettingToggle(
            stringResource(R.string.playback_skip_credits_auto),
            subtitle = stringResource(R.string.playback_skip_credits_auto_sub),
            default = d.skipCreditsAuto, checked = s.skipCreditsAuto,
            onChange = s::changeSkipCreditsAuto,
        )
        SettingToggle(
            stringResource(R.string.playback_external_skips),
            subtitle = stringResource(R.string.playback_external_skips_sub),
            default = d.externalSkipTimes, checked = s.externalSkipTimes,
            onChange = s::changeExternalSkipTimes,
        )
        SettingToggle(stringResource(R.string.playback_frame_rate), subtitle = stringResource(R.string.playback_frame_rate_sub), default = d.matchFrameRate, checked = s.matchFrameRate, onChange = s::changeMatchFrameRate)
        SettingRow(
            stringResource(R.string.playback_boost),
            subtitle = if (s.volumeBoost == 0) off else "+${s.volumeBoost} dB",
            isDefault = s.volumeBoost == d.volumeBoost,
            onClick = { s.changeVolumeBoost(if (s.volumeBoost >= 9) 0 else s.volumeBoost + 3) },
        )
        SettingRow(
            stringResource(R.string.playback_still),
            subtitle = if (s.stillWatchingAfter == 0) off else stringResource(R.string.playback_still_after, s.stillWatchingAfter),
            isDefault = s.stillWatchingAfter == d.stillWatchingAfter,
            onClick = { s.changeStillWatchingAfter(when (s.stillWatchingAfter) { 0 -> 3; 3 -> 5; else -> 0 }) },
        )
        val decoding = listOf(ProfileSettings.MPV_AUTO, ProfileSettings.MPV_DIRECT, ProfileSettings.MPV_OFF)
        SettingRow(
            stringResource(R.string.playback_mpv_decoding),
            subtitle = when (s.mpvDecoding) {
                    ProfileSettings.MPV_DIRECT -> stringResource(R.string.playback_mpv_direct)
                    ProfileSettings.MPV_OFF -> off
                    else -> stringResource(R.string.playback_decoders_auto)
                },
            isDefault = s.mpvDecoding == d.mpvDecoding,
            onClick = { s.changeMpvDecoding(decoding[(decoding.indexOf(s.mpvDecoding) + 1) % decoding.size]) },
        )
        Heading(stringResource(R.string.buffer_title))
        BufferRows()
        Heading(stringResource(R.string.playback_picture))
        SettingToggle(stringResource(R.string.playback_resolution), subtitle = stringResource(R.string.playback_resolution_sub), default = d.matchResolution, checked = s.matchResolution, onChange = s::changeMatchResolution)
        SettingRow(stringResource(R.string.playback_dolby), subtitle = dolbyLabel(s.dolbyVision), isDefault = s.dolbyVision == d.dolbyVision, onClick = { dialog = PlaybackDialog.Dolby })
        SettingToggle(stringResource(R.string.playback_dolby_5), subtitle = stringResource(R.string.playback_dolby_5_sub), default = d.convertProfile5, checked = s.convertProfile5, onChange = s::changeConvertProfile5)
        SettingToggle(stringResource(R.string.playback_hdr10_plus), subtitle = stringResource(R.string.playback_hdr10_plus_sub), default = d.dropHdr10Plus, checked = s.dropHdr10Plus, onChange = s::changeDropHdr10Plus)
        SettingToggle(stringResource(R.string.playback_dim_hdr), subtitle = stringResource(R.string.playback_dim_hdr_sub), default = d.dimControlsOnHdr, checked = s.dimControlsOnHdr, onChange = s::changeDimControlsOnHdr)
        Heading(stringResource(R.string.playback_sound))
        SettingToggle(stringResource(R.string.playback_delay_per_output), subtitle = stringResource(R.string.playback_delay_per_output_sub), default = d.delayPerOutput, checked = s.delayPerOutput, onChange = s::changeDelayPerOutput)
        SettingRow(stringResource(R.string.playback_decoders), subtitle = decoderLabel(s.audioDecoders), isDefault = s.audioDecoders == d.audioDecoders, onClick = { dialog = PlaybackDialog.Decoders })
        SettingRow(stringResource(R.string.playback_channels), subtitle = channelLabel(s.maxAudioChannels), isDefault = s.maxAudioChannels == d.maxAudioChannels, onClick = { dialog = PlaybackDialog.Channels })
        Reveal(!s.downmix) {
            SettingToggle(stringResource(R.string.playback_passthrough), subtitle = stringResource(R.string.playback_passthrough_sub), default = d.passthrough, checked = s.passthrough, onChange = s::changePassthrough)
        }
        SettingToggle(stringResource(R.string.playback_downmix), subtitle = stringResource(R.string.playback_downmix_sub), default = d.downmix, checked = s.downmix, onChange = s::changeDownmix)
        Reveal(s.downmix) {
            SettingRow(
                stringResource(R.string.playback_center),
                subtitle = decibels(s.centerLevel),
                isDefault = s.centerLevel == d.centerLevel,
                onClick = { s.changeCenterLevel(next(CENTER_LEVELS, s.centerLevel)) },
            )
            SettingRow(
                stringResource(R.string.playback_lfe),
                subtitle = if (s.lfeLevel <= StereoMix.LFE_OFF) off else decibels(s.lfeLevel),
                isDefault = s.lfeLevel == d.lfeLevel,
                onClick = { s.changeLfeLevel(next(LFE_LEVELS, s.lfeLevel)) },
            )
            SettingToggle(stringResource(R.string.playback_keep_volume), subtitle = stringResource(R.string.playback_keep_volume_sub), default = d.keepMixVolume, checked = s.keepMixVolume, onChange = s::changeKeepMixVolume)
        }
        Heading(stringResource(R.string.playback_subtitle_look))
        SettingToggle(stringResource(R.string.playback_forced), subtitle = stringResource(R.string.playback_forced_sub), default = d.forcedSubtitles, checked = s.forcedSubtitles, onChange = s::changeForcedSubtitles)
        SettingToggle(stringResource(R.string.playback_only_preferred), subtitle = stringResource(R.string.playback_only_preferred_sub), default = d.onlyPreferredSubtitles, checked = s.onlyPreferredSubtitles, onChange = s::changeOnlyPreferredSubtitles)
        SettingToggle(stringResource(R.string.playback_hide_sdh), subtitle = stringResource(R.string.playback_hide_sdh_sub), default = d.hideSoundDescriptions, checked = s.hideSoundDescriptions, onChange = s::changeHideSoundDescriptions)
        SettingToggle(stringResource(R.string.playback_ass_styles), subtitle = stringResource(R.string.playback_ass_styles_sub), default = d.assStyles, checked = s.assStyles, onChange = s::changeAssStyles)
        SettingToggle(stringResource(R.string.playback_auto_sync), subtitle = stringResource(R.string.playback_auto_sync_sub), default = d.autoSyncSubtitles, checked = s.autoSyncSubtitles, onChange = s::changeAutoSyncSubtitles)
        Reveal(s.assStyles) {
            SettingToggle(stringResource(R.string.playback_ass_into_video), subtitle = stringResource(R.string.playback_ass_into_video_sub), default = d.assIntoVideo, checked = s.assIntoVideo, onChange = s::changeAssIntoVideo)
        }
        SubtitleStyleRows()
        }
    }

    if (consent) {
        P2pConsentDialog(onAllow = { consent = false; s.changeP2pAllowed(true) }, onDismiss = { consent = false })
    }
    val close = { dialog = PlaybackDialog.None }
    when (dialog) {
        PlaybackDialog.None -> Unit
        PlaybackDialog.Autoplay -> ChoiceDialog(
            stringResource(R.string.playback_autoplay),
            listOf(
                Choice(ProfileSettings.AUTOPLAY_MANUAL, stringResource(R.string.playback_autoplay_manual), stringResource(R.string.playback_autoplay_manual_sub)),
                Choice(ProfileSettings.AUTOPLAY_FIRST, stringResource(R.string.playback_autoplay_first), stringResource(R.string.playback_autoplay_first_sub)),
                Choice(ProfileSettings.AUTOPLAY_MATCH, stringResource(R.string.playback_autoplay_match), stringResource(R.string.playback_autoplay_match_sub)),
            ),
            s.autoplay,
            default = d.autoplay,
            onPick = {
                s.changeAutoplay(it, if (it == ProfileSettings.AUTOPLAY_MATCH && s.autoplayRegex.isBlank()) MATCH_PRESETS[1].second else s.autoplayRegex)
                close()
            },
            onDismiss = close,
        )
        PlaybackDialog.Rule -> ChoiceDialog(
            stringResource(R.string.playback_rule),
            MATCH_PRESETS.map { Choice(it.second, it.first) } + Choice("\u0000custom", stringResource(R.string.playback_rule_custom), s.autoplayRegex.takeIf { r -> MATCH_PRESETS.none { it.second == r } }),
            s.autoplayRegex.takeIf { r -> MATCH_PRESETS.any { it.second == r } } ?: "\u0000custom",
            default = MATCH_PRESETS[1].second,
            onPick = {
                if (it == "\u0000custom") dialog = PlaybackDialog.CustomRule else {
                    s.changeAutoplay(ProfileSettings.AUTOPLAY_MATCH, it)
                    close()
                }
            },
            onDismiss = close,
        )
        PlaybackDialog.CustomRule -> TextEntryDialog(
            title = stringResource(R.string.playback_rule_custom),
            initial = s.autoplayRegex,
            hint = stringResource(R.string.playback_rule_hint),
            confirmLabel = stringResource(R.string.playback_save),
            busy = false,
            error = null,
            onConfirm = { text ->
                if (runCatching { Regex(text) }.isSuccess && text.isNotBlank()) s.changeAutoplay(ProfileSettings.AUTOPLAY_MATCH, text.trim())
                close()
            },
            onDismiss = close,
        )
        PlaybackDialog.Wait -> ChoiceDialog(
            stringResource(R.string.playback_wait),
            listOf(5, 10, 15, 20, 30).map { Choice(it.toString(), stringResource(R.string.playback_seconds, it)) },
            s.sourceWaitSeconds.toString(),
            default = d.sourceWaitSeconds.toString(),
            onPick = { s.changeSourceWait(it.toInt()); close() },
            onDismiss = close,
        )
        PlaybackDialog.Player -> ChoiceDialog(
            stringResource(R.string.playback_player),
            listOfNotNull(
                Choice(ProfileSettings.PLAYER_INTERNAL, stringResource(R.string.playback_player_internal)),
                Choice(ProfileSettings.PLAYER_MPV, stringResource(R.string.playback_player_mpv)).takeIf { com.morivia.tv.data.MpvEngine.supported },
                Choice(ProfileSettings.PLAYER_EXTERNAL, stringResource(R.string.playback_player_external)),
                Choice(ProfileSettings.PLAYER_ASK, stringResource(R.string.playback_player_ask)),
            ),
            s.playerChoice,
            default = d.playerChoice,
            onPick = { s.changePlayer(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.AnimePlayer -> ChoiceDialog(
            stringResource(R.string.playback_anime_player),
            listOf(
                Choice(ProfileSettings.ANIME_PLAYER_SAME, stringResource(R.string.playback_player_same)),
                Choice(ProfileSettings.PLAYER_INTERNAL, stringResource(R.string.playback_player_internal)),
                Choice(ProfileSettings.PLAYER_MPV, stringResource(R.string.playback_player_mpv)),
            ),
            s.animePlayer,
            default = d.animePlayer,
            onPick = { s.changeAnimePlayer(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.Subtitles -> ChoiceDialog(
            stringResource(R.string.player_subtitles),
            listOf(
                Choice(ProfileSettings.LANGUAGE_AUTO, auto, stringResource(R.string.playback_language_auto_sub)),
                Choice(ProfileSettings.LANGUAGE_OFF, off),
                Choice(ProfileSettings.LANGUAGE_DEVICE, device),
            ) + languageChoices(unknown),
            s.subtitleLanguage,
            default = d.subtitleLanguage,
            onPick = { s.changeSubtitleLanguage(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.SecondSubtitles -> ChoiceDialog(
            stringResource(R.string.playback_second_subtitles),
            listOf(Choice(ProfileSettings.LANGUAGE_OFF, off), Choice(ProfileSettings.LANGUAGE_DEVICE, device)) +
                languageChoices(unknown),
            s.secondSubtitleLanguage,
            default = d.secondSubtitleLanguage,
            onPick = { s.changeSecondSubtitleLanguage(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.Audio -> ChoiceDialog(
            stringResource(R.string.player_audio),
            listOf(
                Choice(ProfileSettings.LANGUAGE_AUTO, auto, stringResource(R.string.playback_language_auto_sub)),
                Choice(ProfileSettings.LANGUAGE_DEVICE, device),
            ) + languageChoices(unknown),
            s.audioLanguage,
            default = d.audioLanguage,
            onPick = { s.changeAudioLanguage(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.Decoders -> ChoiceDialog(
            stringResource(R.string.playback_decoders),
            listOf(ProfileSettings.DECODERS_AUTO, ProfileSettings.DECODERS_DEVICE, ProfileSettings.DECODERS_APP).map { Choice(it, decoderLabel(it)) },
            s.audioDecoders,
            default = d.audioDecoders,
            onPick = { s.changeAudioDecoders(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.Dolby -> ChoiceDialog(
            stringResource(R.string.playback_dolby),
            listOf(DolbyVision.AUTO, DolbyVision.BASE, DolbyVision.CONVERT, DolbyVision.PASS, DolbyVision.STRIP).map { Choice(it, dolbyLabel(it)) },
            s.dolbyVision,
            default = d.dolbyVision,
            onPick = { s.changeDolbyVision(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.Channels -> ChoiceDialog(
            stringResource(R.string.playback_channels),
            listOf(0, 8, 6, 2).map { Choice(it.toString(), channelLabel(it)) },
            s.maxAudioChannels.toString(),
            default = d.maxAudioChannels.toString(),
            onPick = { s.changeMaxAudioChannels(it.toInt()); close() },
            onDismiss = close,
        )
        PlaybackDialog.UpNext -> ChoiceDialog(
            stringResource(R.string.up_next_when),
            UP_NEXT_CHOICES.map { Choice(it, upNextLabel(it)) },
            s.upNextAt,
            default = d.upNextAt,
            onPick = { s.changeUpNextAt(it); close() },
            onDismiss = close,
        )
        PlaybackDialog.Size -> ChoiceDialog(
            stringResource(R.string.playback_subtitle_size),
            listOf(75, 90, 100, 115, 130, 150).map { Choice(it.toString(), java.text.NumberFormat.getPercentInstance().format(it / 100.0)) },
            s.subtitleSize.toString(),
            default = d.subtitleSize.toString(),
            onPick = { s.changeSubtitleSize(it.toInt()); close() },
            onDismiss = close,
        )
    }
}

@Composable
internal fun Heading(text: String) {
    BasicText(
        text,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
        style = MoriviaText.RowTitle.copy(color = Color.White),
    )
}

/** The language code a setting asks for, or null when the video decides. */
internal fun wantedLanguage(setting: String): String? = when (setting) {
    ProfileSettings.LANGUAGE_AUTO, ProfileSettings.LANGUAGE_OFF -> null
    ProfileSettings.LANGUAGE_DEVICE -> java.util.Locale.getDefault().language
    else -> setting
}

private val CENTER_LEVELS = listOf(-6, -3, 0, 3)
private val LFE_LEVELS = listOf(StereoMix.LFE_OFF, -10, -3, 0)

private fun next(levels: List<Int>, current: Int): Int = levels[(levels.indexOf(current) + 1) % levels.size]

private fun decibels(db: Int): String = if (db > 0) "+$db dB" else "$db dB"
