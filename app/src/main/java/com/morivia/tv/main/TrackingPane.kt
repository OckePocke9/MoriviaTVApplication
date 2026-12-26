package com.morivia.tv.main

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.imageResource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.MdblistCode
import com.morivia.tv.data.SimklPin
import com.morivia.tv.data.TrackingSources
import com.morivia.tv.data.WatchCounts
import com.morivia.tv.data.TrackingRefused
import com.morivia.tv.data.TraktCode
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MultiChoiceDialog
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.data.ProfileSettings
import com.morivia.tv.data.TrackList
import com.morivia.tv.design.LocalMoriviaSurfaces
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaIcons
import com.morivia.tv.design.MoriviaDialog
import com.morivia.tv.design.MoriviaSpinner
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.QrCode
import kotlinx.coroutines.delay

/** One tracking service as the Tracking page shows it. */
private class TrackedService(
    val key: String,
    val label: String,
    val available: Boolean,
    val connected: Boolean,
    val user: String,
    val about: Int,
    /** The service's own mark on its card: a letter on its colour. */
    val mark: ServiceMark,
    val expired: Boolean = false,
    /** Morivia's own card: always there, Sync now only, and its own line under the name. */
    val own: Boolean = false,
    val disconnect: () -> Unit,
)

/**
 * A service's own look, taken from its own site: its logo, the colour its card and connect dialog
 * are edged with, and the tint its card fades in from.
 */
internal class ServiceMark(@androidx.annotation.DrawableRes val logo: Int, val color: Color, val glow: Color, val tile: Color? = null)

internal val TraktMark = ServiceMark(R.drawable.logo_trakt, Color(0xFF6438D0), Color(0x596438D0))
// Simkl's own colour is near black, so its edge is light and its card a soft grey.
internal val SimklMark = ServiceMark(R.drawable.logo_simkl, Color(0xB3FFFFFF), Color(0x26FFFFFF))
internal val MoriviaMark = ServiceMark(R.drawable.morivia_mark, Color(0xFF4F6BFF), Color(0x594F6BFF), tile = Color(0xFF0D1024))
internal val MdblistMark = ServiceMark(R.drawable.logo_mdblist, Color(0xFF4284CA), Color(0x594284CA))

/** The service logos, decoded once away from the main thread by [warmBadges]; the large Morivia mark above all. */
private val decodedBadges = java.util.concurrent.ConcurrentHashMap<Int, androidx.compose.ui.graphics.ImageBitmap>()

/** Decodes every service logo once in the background, so a card's first build draws its logo at once. */
internal suspend fun warmBadges(context: android.content.Context) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        listOf(TraktMark, SimklMark, MoriviaMark, MdblistMark).forEach { mark ->
            if (!decodedBadges.containsKey(mark.logo)) runCatching {
                decodedBadges[mark.logo] = androidx.compose.ui.graphics.ImageBitmap.imageResource(context.resources, mark.logo)
            }
        }
    }
}

/** The logo's picture: the one decoded ahead when there is one, otherwise read as before. */
@Composable
private fun badgePainter(logo: Int): androidx.compose.ui.graphics.painter.Painter {
    val ready = decodedBadges[logo] ?: return androidx.compose.ui.res.painterResource(logo)
    return remember(ready) { androidx.compose.ui.graphics.painter.BitmapPainter(ready) }
}

/** The service's logo, at the start of its card and in its connect dialog. */
@Composable
internal fun ServiceBadge(mark: ServiceMark) {
    val shape = RoundedCornerShape(12.dp)
    if (mark.tile == null) {
        Image(badgePainter(mark.logo), null, Modifier.size(48.dp).clip(shape))
    } else {
        // A logo without its own square sits on a tile, so every card's badge has the same shape.
        Box(Modifier.size(48.dp).clip(shape).background(mark.tile, shape), contentAlignment = Alignment.Center) {
            Image(badgePainter(mark.logo), null, Modifier.size(36.dp))
        }
    }
}

/**
 * Settings → Tracking: the accounts that keep track of what this profile watches (each opens to
 * Connect, or to Sync now and Disconnect), where the Library, Continue Watching and "More like this"
 * come from, and how much has been watched on Morivia and on each service.
 */
@Composable
internal fun TrackingPane() {
    val simkl = AppGraph.simkl
    val trakt = AppGraph.trakt
    val mdblist = AppGraph.mdblist
    val sources = AppGraph.sources
    val services = listOf(
        TrackedService(TrackingSources.TRAKT, trakt.label, trakt.available, trakt.connected, trakt.userName, R.string.tracking_about_trakt, TraktMark, trakt.expired) { trakt.disconnect() },
        TrackedService(TrackingSources.SIMKL, simkl.label, simkl.available, simkl.connected, simkl.userName, R.string.tracking_about_simkl, SimklMark) { simkl.disconnect() },
        TrackedService(TrackingSources.MDBLIST, mdblist.label, mdblist.available, mdblist.connected, mdblist.userName, R.string.tracking_about_mdblist, MdblistMark) { mdblist.disconnect() },
        TrackedService(TrackingSources.MORIVIA, "Morivia", true, true, "", R.string.tracking_about_morivia, MoriviaMark, own = true) {},
    )
    // Each card opens and closes on its own, so all four can be open at once.
    var open by remember { mutableStateOf(emptySet<String>()) }
    var connecting by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf<TrackedService?>(null) }
    // Raised after a sync or a change of account, so the counts are read again.
    var countsKey by remember { mutableIntStateOf(0) }
    // How much was watched: Morivia's own history and each connected service, read together.
    val linked = services.filter { it.connected && !it.own }.map { it.key }
    var counts by remember { mutableStateOf<Map<String, WatchCounts?>?>(null) }
    LaunchedEffect(countsKey, linked, AppGraph.profiles.activeId) {
        counts = null
        counts = AppGraph.watchCounts(listOf(TrackingSources.MORIVIA) + linked)
    }
    val scope = rememberCoroutineScope()
    // The account names arrive with the first sync; ask for them when they are still missing.
    LaunchedEffect(trakt.connected, simkl.connected) {
        runCatching { trakt.refreshName() }
        runCatching { simkl.refreshName() }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_tracking))
        Heading(stringResource(R.string.settings_group_services))
        BasicText(stringResource(R.string.tracking_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        services.forEach { service ->
            if (com.morivia.tv.design.paneRow() != null) ServiceCard(
                service,
                open = service.key in open,
                onToggle = { open = if (service.key in open) open - service.key else open + service.key },
                onConnect = { connecting = service.key },
                onDisconnect = { leaving = service },
                onSynced = { countsKey++ },
                counts = counts,
            )
        }
        if (com.morivia.tv.design.paneRow() != null) SyncHelpRow()
        Heading(stringResource(R.string.tracking_sources))
        SourceChoices()
        ServiceFeatures()
    }

    when (connecting) {
        null -> Unit
        TrackingSources.SIMKL -> SimklConnectDialog {
            connecting = null
            scope.launch { AppGraph.syncSimkl(); countsKey++ }
        }
        TrackingSources.TRAKT -> TraktConnectDialog {
            connecting = null
            scope.launch { AppGraph.syncTrakt(); countsKey++ }
        }
        else -> MdblistConnectDialog {
            connecting = null
            scope.launch { AppGraph.syncMdblist(); countsKey++ }
        }
    }
    leaving?.let { service ->
        DisconnectDialog(
            service.label,
            onConfirm = {
                service.disconnect()
                sources.forgetSynced(service.key)
                leaving = null
                countsKey++
            },
            onDismiss = { leaving = null },
        )
    }
}

/** A service that opens on OK: Connect when it is not connected, otherwise Sync now and Disconnect. */
@Composable
private fun ServiceCard(
    service: TrackedService,
    open: Boolean,
    onToggle: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onSynced: () -> Unit,
    /** Everything read for the page; null while it is being read. */
    counts: Map<String, WatchCounts?>?,
) {
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var result by remember(service.connected) { mutableStateOf<Int?>(null) }
    val status = when {
        service.own -> stringResource(R.string.tracking_morivia_history)
        !service.available -> stringResource(R.string.tracking_unavailable)
        service.connected && service.expired -> stringResource(R.string.tracking_expired)
        service.connected && service.user.isNotBlank() -> stringResource(R.string.tracking_connected_as, service.user)
        service.connected -> stringResource(R.string.tracking_connected)
        else -> stringResource(R.string.tracking_not_connected)
    }
    ServiceCardFrame(
        title = service.label,
        status = status,
        mark = service.mark,
        open = open,
        onClick = onToggle,
        trailing = { focused ->
            // A connected service's own numbers stand on the right of its card.
            if (service.connected && !service.expired) {
                ServiceCounts(if (counts == null) null else counts[service.key], loading = counts == null, focused = focused)
                Spacer(Modifier.width(24.dp))
            }
        },
    ) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 18.dp)) {
                BasicText(stringResource(service.about), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
                if (service.connected) {
                    val changes = AppGraph.sources.syncedChanges
                    val at = remember(changes, service.key) { AppGraph.sources.syncedAt(service.key) }
                    val line = when {
                        syncing -> stringResource(R.string.tracking_syncing)
                        result != null -> stringResource(result!!)
                        at > 0 -> stringResource(
                            R.string.tracking_last_synced,
                            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at)),
                        )
                        else -> null
                    }
                    if (line != null) {
                        Spacer(Modifier.height(6.dp))
                        BasicText(line, style = MoriviaText.Small.copy(color = MoriviaColors.TextTertiary))
                    }
                }
                if (service.available) {
                    Spacer(Modifier.height(14.dp))
                    // Coming down from the card, focus lands on the first button (Sync now), never on Disconnect.
                    val firstButton = remember { FocusRequester() }
                    Row(
                        Modifier
                            .focusProperties { onEnter = { runCatching { firstButton.requestFocus() } } }
                            .focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (!service.connected || service.expired) {
                            CapsuleButton(stringResource(R.string.tracking_connect_button), onClick = onConnect, primary = true, modifier = Modifier.focusRequester(firstButton))
                        } else {
                            CapsuleButton(
                                stringResource(R.string.tracking_sync),
                                modifier = Modifier.focusRequester(firstButton),
                                primary = true,
                                onClick = {
                                    if (!syncing) {
                                        syncing = true
                                        result = null
                                        scope.launch {
                                            val ok = AppGraph.syncService(service.key, atOnce = true)
                                            result = if (ok) R.string.tracking_synced else R.string.tracking_sync_failed
                                            syncing = false
                                            onSynced()
                                        }
                                    }
                                },
                            )
                            if (!service.own) CapsuleButton(stringResource(R.string.tracking_disconnect), onClick = onDisconnect)
                        }
                    }
                }
            }
    }
}

/**
 * A service's card: its logo, name and status, and what it holds below when [open]. The same card as
 * every other settings row; the service shows by its logo. Used in Tracking and Integrations.
 */
@Composable
internal fun ServiceCardFrame(
    title: String,
    status: String,
    mark: ServiceMark,
    open: Boolean,
    onClick: () -> Unit,
    /** False for a card that does not open yet (a service without its key): no arrow. */
    opens: Boolean = true,
    trailing: @Composable (focused: Boolean) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val surfaces = LocalMoriviaSurfaces.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(surfaces.cardRest, shape)
            .border(1.dp, if (open || surfaces.cardRest == Color.Black) Color.White.copy(alpha = if (open) 0.16f else 0.08f) else Color.Transparent, shape),
    ) {
        SettingRow(title = title, subtitle = status, onClick = onClick, leading = { ServiceBadge(mark) }, restColor = surfaces.cardRest) { focused ->
            trailing(focused)
            if (opens) {
                Image(
                    MoriviaIcons.ChevronDown,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp).rotate(if (open) 180f else 0f),
                    colorFilter = ColorFilter.tint(if (focused) MoriviaColors.InkDark else Color.White),
                )
            }
        }
        if (open) content()
    }
}

/** Asks before a service is disconnected; Cancel has focus. */
@Composable
internal fun DisconnectDialog(label: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cancel = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDismiss, width = 600.dp) {
        LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
        BasicText(stringResource(R.string.tracking_disconnect_title, label), style = MoriviaText.Title.copy(color = Color.White))
        Spacer(Modifier.height(10.dp))
        BasicText(stringResource(R.string.tracking_disconnect_text, label), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            CapsuleButton(stringResource(R.string.pin_cancel), onClick = onDismiss, modifier = Modifier.focusRequester(cancel))
            CapsuleButton(stringResource(R.string.tracking_disconnect), onClick = onConfirm, primary = true)
        }
    }
}

/** Sources: Library Source, Watch Progress and More Like This source. */
@Composable
private fun SourceChoices() {
    val sources = AppGraph.sources
    var choosing by remember { mutableStateOf("") }
    val connected = mapOf(
        TrackingSources.MORIVIA to true,
        TrackingSources.OFF to true,
        TrackingSources.TRAKT to AppGraph.trakt.connected,
        TrackingSources.SIMKL to AppGraph.simkl.connected,
        TrackingSources.MDBLIST to AppGraph.mdblist.connected,
        TrackingSources.TMDB to AppGraph.tmdb.connected,
    )
    val names = mapOf(
        TrackingSources.TRAKT to "Trakt",
        TrackingSources.SIMKL to "Simkl",
        TrackingSources.MDBLIST to "MDBList",
        TrackingSources.TMDB to "TMDB",
    )
    // Trakt's related titles are public, so Trakt needs no sign-in for "More like this".
    fun similarReady(key: String) = key == TrackingSources.TRAKT || connected[key] == true
    val firstTmdb = stringResource(R.string.tracking_tmdb_first)
    val connectFirst = TrackingSources.SERVICES.associateWith { key -> names[key]?.let { stringResource(R.string.tracking_connect_first, it) } }

    @Composable
    fun choicesOf(keys: List<String>, morivia: String, details: Map<String, Int>, ready: (String) -> Boolean = { connected[it] == true }): List<Choice> = keys.map { key ->
        val ready = ready(key)
        val detail = when {
            ready -> stringResource(details.getValue(key))
            key == TrackingSources.TMDB -> firstTmdb
            else -> connectFirst[key]
        }
        Choice(key, if (key == TrackingSources.MORIVIA) morivia else names.getValue(key), detail)
    }

    val library = choicesOf(
        TrackingSources.SERVICES,
        stringResource(R.string.tracking_source_morivia_library),
        mapOf(
            TrackingSources.MORIVIA to R.string.tracking_library_morivia,
            TrackingSources.TRAKT to R.string.tracking_library_trakt,
            TrackingSources.SIMKL to R.string.tracking_library_simkl,
            TrackingSources.MDBLIST to R.string.tracking_library_mdblist,
        ),
    )
    val progress = choicesOf(
        TrackingSources.SERVICES,
        stringResource(R.string.tracking_source_morivia_sync),
        mapOf(
            TrackingSources.MORIVIA to R.string.tracking_progress_morivia,
            TrackingSources.TRAKT to R.string.tracking_progress_trakt,
            TrackingSources.SIMKL to R.string.tracking_progress_simkl,
            TrackingSources.MDBLIST to R.string.tracking_progress_mdblist,
        ),
    )
    val similar = choicesOf(
        TrackingSources.SIMILAR,
        "Morivia",
        mapOf(
            TrackingSources.TMDB to R.string.tracking_similar_tmdb,
            TrackingSources.TRAKT to R.string.tracking_similar_trakt,
            TrackingSources.SIMKL to R.string.tracking_similar_simkl,
        ),
        ready = ::similarReady,
    )

    SourceRow(stringResource(R.string.tracking_library_source), stringResource(R.string.tracking_library_source_sub), library.first { it.key == sources.library }.label) { choosing = "library" }
    SourceRow(stringResource(R.string.tracking_progress_source), stringResource(R.string.tracking_progress_source_sub), progress.first { it.key == sources.progress }.label) { choosing = "progress" }
    SourceRow(stringResource(R.string.tracking_similar_source), stringResource(R.string.tracking_similar_source_sub), similar.first { it.key == sources.similar }.label) { choosing = "similar" }
    val ratings = TrackingSources.RATINGS.map { key ->
        val detail = when {
            key == TrackingSources.OFF -> stringResource(R.string.tracking_ratings_off)
            connected[key] != true -> connectFirst[key]
            key == TrackingSources.SIMKL -> stringResource(R.string.tracking_ratings_simkl)
            else -> stringResource(R.string.tracking_ratings_mdblist)
        }
        Choice(key, if (key == TrackingSources.OFF) stringResource(R.string.player_off) else names.getValue(key), detail)
    }
    SourceRow(stringResource(R.string.tracking_ratings_source), stringResource(R.string.tracking_ratings_source_sub), ratings.first { it.key == sources.ratings }.label) { choosing = "ratings" }

    // A service that is not connected stays in the list with "Connect … first" and cannot be picked.
    // Such a row picks nothing, so the list stays open on it.
    fun notReady(choices: List<Choice>) = choices.map { it.key }.filter { connected[it] != true }.toSet()
    fun pick(key: String, change: (String) -> Unit, ready: Boolean = connected[key] == true) {
        if (!ready) return
        change(key)
        choosing = ""
    }
    when (choosing) {
        "library" -> ChoiceDialog(stringResource(R.string.tracking_library_source), library, sources.library, default = TrackingSources.MORIVIA,
            stays = notReady(library),
            onPick = { pick(it, sources::changeLibrary) }, onDismiss = { choosing = "" })
        "progress" -> ChoiceDialog(stringResource(R.string.tracking_progress_source), progress, sources.progress, default = TrackingSources.MORIVIA,
            stays = notReady(progress),
            onPick = { pick(it, AppGraph::changeProgressSource) }, onDismiss = { choosing = "" })
        "similar" -> ChoiceDialog(stringResource(R.string.tracking_similar_source), similar, sources.similar, default = TrackingSources.TRAKT,
            stays = similar.map { it.key }.filterNot { similarReady(it) }.toSet(),
            onPick = { pick(it, sources::changeSimilar, similarReady(it)) }, onDismiss = { choosing = "" })
        "ratings" -> ChoiceDialog(stringResource(R.string.tracking_ratings_source), ratings, sources.ratings, default = TrackingSources.OFF,
            stays = notReady(ratings),
            onPick = { pick(it, sources::changeRatings) }, onDismiss = { choosing = "" })
    }
}

/**
 * What each service adds on its own, under its own heading: Trakt's Continue Watching Window and
 * comments, Simkl's anime ids and which MDBList lists the Library shows.
 */
@Composable
private fun ServiceFeatures() {
    val sources = AppGraph.sources
    var choosing by remember { mutableStateOf("") }

    // ---- Trakt ----
    Heading(stringResource(R.string.tracking_trakt_features))
    val traktProgress = sources.progress == TrackingSources.TRAKT
    @Composable
    fun windowLabel(days: Int) = if (days == 0) stringResource(R.string.tracking_all_history) else stringResource(R.string.tracking_days, days)
    SourceRow(
        stringResource(R.string.tracking_cw_window),
        stringResource(if (traktProgress) R.string.tracking_cw_window_sub else R.string.tracking_cw_window_off),
        windowLabel(sources.traktWindowDays),
    ) { if (traktProgress) choosing = "window" }
    if (AppGraph.trakt.connected && (AppGraph.simkl.connected || AppGraph.mdblist.connected)) {
        SourceRow(stringResource(R.string.tracking_copy_trakt), stringResource(R.string.tracking_copy_trakt_sub), "") { choosing = "copy" }
    }
    if (AppGraph.trakt.connected) {
        SourceRow(stringResource(R.string.tracking_repeats), stringResource(R.string.tracking_repeats_sub), "") { choosing = "repeats" }
    }
    SettingToggle(
        stringResource(R.string.tracking_comments),
        sources.traktComments,
        sources::changeTraktComments,
        subtitle = stringResource(R.string.tracking_comments_sub),
        default = true,
    )

    // ---- Simkl ----
    Heading(stringResource(R.string.tracking_simkl_features))
    val animeNames = mapOf(
        ProfileSettings.ANIME_IMDB to (R.string.tracking_anime_imdb to R.string.tracking_anime_imdb_sub),
        ProfileSettings.ANIME_MAL to (R.string.tracking_anime_mal to R.string.tracking_anime_mal_sub),
        ProfileSettings.ANIME_KITSU to (R.string.tracking_anime_kitsu to R.string.tracking_anime_kitsu_sub),
        ProfileSettings.ANIME_TVDB to (R.string.tracking_anime_tvdb to R.string.tracking_anime_tvdb_sub),
    )
    val anime = AppGraph.settings.animeId.takeIf { it in animeNames } ?: ProfileSettings.ANIME_IMDB
    SourceRow(
        stringResource(R.string.tracking_anime_id),
        stringResource(R.string.tracking_anime_id_sub),
        stringResource(animeNames.getValue(anime).first),
    ) { choosing = "anime" }
    val simkl = AppGraph.simkl.connected
    val settings = AppGraph.settings
    @Composable
    fun percentLabel(value: Int) = java.text.NumberFormat.getPercentInstance(
        androidx.compose.ui.platform.LocalConfiguration.current.locales[0],
    ).format(value / 100.0)
    val rewatchNames = mapOf(
        ProfileSettings.REWATCH_OFF to (R.string.player_off to R.string.simkl_rewatch_off_sub),
        ProfileSettings.REWATCH_SEMI to (R.string.simkl_rewatch_semi to R.string.simkl_rewatch_semi_sub),
        ProfileSettings.REWATCH_AUTO to (R.string.simkl_rewatch_auto to R.string.simkl_rewatch_auto_sub),
    )
    SourceRow(
        stringResource(R.string.simkl_threshold),
        if (simkl) stringResource(R.string.simkl_threshold_sub) else stringResource(R.string.tracking_connect_first, "Simkl"),
        percentLabel(settings.simklThreshold),
    ) { if (simkl) choosing = "threshold" }
    SourceRow(
        stringResource(R.string.simkl_rewatch),
        if (simkl) stringResource(R.string.simkl_rewatch_sub) else stringResource(R.string.tracking_connect_first, "Simkl"),
        stringResource(rewatchNames.getValue(settings.simklRewatch).first),
    ) { if (simkl) choosing = "rewatch" }

    // ---- MDBList ----
    Heading(stringResource(R.string.tracking_mdblist_features))
    val mdblist = AppGraph.mdblist.connected
    SourceRow(
        stringResource(R.string.tracking_mdblist_lists),
        if (mdblist) stringResource(R.string.tracking_mdblist_lists_sub) else stringResource(R.string.tracking_connect_first, "MDBList"),
        if (mdblist && sources.mdblistHidden.isNotEmpty()) stringResource(R.string.tracking_mdblist_some_hidden, sources.mdblistHidden.size) else "",
    ) { if (mdblist) choosing = "lists" }

    when (choosing) {
        "window" -> ChoiceDialog(
            stringResource(R.string.tracking_cw_window),
            TrackingSources.WINDOWS.map { Choice(it.toString(), windowLabel(it)) },
            sources.traktWindowDays.toString(),
            default = "0",
            onPick = { sources.changeTraktWindow(it.toInt()); choosing = "" },
            onDismiss = { choosing = "" },
        )
        "anime" -> ChoiceDialog(
            stringResource(R.string.tracking_anime_id),
            ProfileSettings.ANIME_IDS.map { Choice(it, stringResource(animeNames.getValue(it).first), stringResource(animeNames.getValue(it).second)) },
            anime,
            default = ProfileSettings.ANIME_IMDB,
            onPick = { AppGraph.settings.changeAnimeId(it); choosing = "" },
            onDismiss = { choosing = "" },
        )
        "threshold" -> ChoiceDialog(
            stringResource(R.string.simkl_threshold),
            ProfileSettings.SIMKL_THRESHOLDS.map { Choice(it.toString(), percentLabel(it)) },
            settings.simklThreshold.toString(),
            default = ProfileSettings.SIMKL_THRESHOLD_DEFAULT.toString(),
            onPick = { settings.changeSimklThreshold(it.toInt()); choosing = "" },
            onDismiss = { choosing = "" },
        )
        "rewatch" -> ChoiceDialog(
            stringResource(R.string.simkl_rewatch),
            ProfileSettings.REWATCH_MODES.map {
                Choice(it, stringResource(rewatchNames.getValue(it).first), stringResource(rewatchNames.getValue(it).second))
            },
            settings.simklRewatch,
            default = ProfileSettings.REWATCH_OFF,
            onPick = { settings.changeSimklRewatch(it); choosing = "" },
            onDismiss = { choosing = "" },
        )
        "lists" -> MdblistListsDialog { choosing = "" }
        "copy" -> CopyToTraktDialog { choosing = "" }
        "repeats" -> TraktRepeatsDialog { choosing = "" }
    }
}

/**
 * Copies to Trakt what Simkl and MDBList have marked watched and Trakt has not. Counts first,
 * asks, then adds; nothing already on Trakt is added again, and nothing is removed anywhere.
 */
@Composable
private fun CopyToTraktDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var missing by remember { mutableStateOf<Set<String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(Unit) {
        runCatching { AppGraph.missingOnTrakt() }.onSuccess { missing = it }.onFailure { failed = true }
    }
    val first = remember { FocusRequester() }
    MoriviaDialog(onDismiss = { if (!copying) onDismiss() }, width = 640.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ServiceBadge(TraktMark)
            Spacer(Modifier.width(14.dp))
            BasicText(stringResource(R.string.tracking_copy_trakt), style = MoriviaText.Title.copy(color = Color.White))
        }
        Spacer(Modifier.height(14.dp))
        val found = missing
        val result = done
        val films = found?.count { ':' !in it } ?: 0
        val episodes = (found?.size ?: 0) - films
        val text = when {
            failed -> stringResource(R.string.tracking_count_failed)
            result != null -> stringResource(R.string.tracking_copy_done, result.first, result.second)
            copying -> stringResource(R.string.tracking_syncing)
            found == null -> null
            found.isEmpty() -> stringResource(R.string.tracking_copy_none)
            else -> stringResource(R.string.tracking_copy_text, films, episodes)
        }
        if (text == null) MoriviaSpinner() else BasicText(text, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(20.dp))
        LaunchedEffect(text) { runCatching { first.requestFocus() } }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (found != null && found.isNotEmpty() && result == null && !copying && !failed) {
                CapsuleButton(stringResource(R.string.pin_cancel), onClick = onDismiss, modifier = Modifier.focusRequester(first))
                CapsuleButton(stringResource(R.string.tracking_copy_button), primary = true, onClick = {
                    copying = true
                    scope.launch {
                        runCatching { AppGraph.copyToTrakt(found) }.onSuccess { done = it }.onFailure { failed = true }
                        copying = false
                    }
                })
            } else if (!copying && text != null) {
                CapsuleButton(stringResource(R.string.save_done), onClick = onDismiss, primary = true, modifier = Modifier.focusRequester(first))
            }
        }
    }
}

/**
 * Removes plays in Trakt's history that repeat a film or episode already watched; the first play
 * of each stays. Counts first and asks, since Trakt cannot bring them back.
 */
@Composable
private fun TraktRepeatsDialog(onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<com.morivia.tv.data.TraktDuplicates?>(null) }
    var failed by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var removed by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        runCatching { AppGraph.traktDuplicates() }.onSuccess { found = it }.onFailure { failed = true }
    }
    val first = remember { FocusRequester() }
    MoriviaDialog(onDismiss = { if (!working) onDismiss() }, width = 640.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ServiceBadge(TraktMark)
            Spacer(Modifier.width(14.dp))
            BasicText(stringResource(R.string.tracking_repeats), style = MoriviaText.Title.copy(color = Color.White))
        }
        Spacer(Modifier.height(14.dp))
        val result = found
        val ids = result?.let { it.sameTime + it.later }.orEmpty()
        val done = removed
        val text = when {
            failed -> stringResource(R.string.tracking_count_failed)
            done != null -> stringResource(R.string.tracking_repeats_done, done)
            working -> stringResource(R.string.tracking_syncing)
            result == null -> null
            ids.isEmpty() -> stringResource(R.string.tracking_repeats_none)
            else -> stringResource(R.string.tracking_repeats_text, ids.size)
        }
        if (text == null) MoriviaSpinner() else BasicText(text, style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary))
        Spacer(Modifier.height(20.dp))
        LaunchedEffect(text) { runCatching { first.requestFocus() } }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (ids.isNotEmpty() && done == null && !working && !failed) {
                CapsuleButton(stringResource(R.string.pin_cancel), onClick = onDismiss, modifier = Modifier.focusRequester(first))
                CapsuleButton(stringResource(R.string.tracking_repeats_button), primary = true, onClick = {
                    working = true
                    scope.launch {
                        runCatching { AppGraph.removeTraktRepeats(ids) }.onSuccess { removed = it }.onFailure { failed = true }
                        working = false
                    }
                })
            } else if (!working && text != null) {
                CapsuleButton(stringResource(R.string.save_done), onClick = onDismiss, primary = true, modifier = Modifier.focusRequester(first))
            }
        }
    }
}

/** Ticks the MDBList lists the Library and Manage Lists show; read from MDBList each time it opens. */
@Composable
private fun MdblistListsDialog(onDismiss: () -> Unit) {
    val sources = AppGraph.sources
    var lists by remember { mutableStateOf<List<TrackList>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching { AppGraph.mdblist.ownLists() }
            .onSuccess { lists = it }
            .onFailure { failed = true; lists = emptyList() }
    }
    val found = lists
    if (found == null) {
        MoriviaDialog(onDismiss = onDismiss, width = 560.dp) {
            BasicText(stringResource(R.string.tracking_mdblist_lists), style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(18.dp))
            MoriviaSpinner()
        }
        return
    }
    val message = stringResource(R.string.tracking_mdblist_lists_text) + when {
        failed -> "\n\n" + stringResource(R.string.tracking_count_failed)
        found.isEmpty() -> "\n\n" + stringResource(R.string.tracking_mdblist_lists_none)
        else -> ""
    }
    MultiChoiceDialog(
        stringResource(R.string.tracking_mdblist_lists),
        found.map { Choice(it.id, it.name) },
        found.map { it.id }.filterNot { it in sources.mdblistHidden }.toSet(),
        onToggle = sources::toggleMdblistList,
        onDismiss = onDismiss,
        message = message,
    )
}

/** A Sources row: what is chosen stands on the right. */
@Composable
private fun SourceRow(title: String, subtitle: String, value: String, onClick: () -> Unit) {
    SettingRow(title = title, subtitle = subtitle, onClick = onClick) { focused ->
        BasicText(value, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MoriviaText.Body.copy(color = if (focused) MoriviaColors.InkDark else Color.White))
    }
}

/** "How syncing works", opening the explanation. */
@Composable
private fun SyncHelpRow() {
    var help by remember { mutableStateOf(false) }
    SettingRow(title = stringResource(R.string.sync_help), onClick = { help = true })
    if (help) {
        val close = remember { FocusRequester() }
        MoriviaDialog(onDismiss = { help = false }, width = 680.dp) {
            LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
            BasicText(stringResource(R.string.sync_help), style = MoriviaText.Title.copy(color = Color.White))
            Spacer(Modifier.height(14.dp))
            ScrollArea(Modifier.fillMaxWidth()) {
                BasicText(stringResource(R.string.sync_help_text), style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary, lineHeight = 21.sp))
            }
            Spacer(Modifier.height(16.dp))
            CapsuleButton(stringResource(R.string.addons_close), onClick = { help = false }, modifier = Modifier.focusRequester(close))
        }
    }
}

/** Films, series and episodes on a service's card: a number over a small label each. */
@Composable
private fun ServiceCounts(found: WatchCounts?, loading: Boolean, focused: Boolean) {
    val ink = if (focused) MoriviaColors.InkDark else Color.White
    val soft = if (focused) MoriviaColors.InkDark.copy(alpha = 0.6f) else MoriviaColors.TextTertiary
    if (!loading && found == null) {
        BasicText(stringResource(R.string.tracking_count_failed), style = MoriviaText.Small.copy(color = soft))
        return
    }
    val format = remember { java.text.NumberFormat.getIntegerInstance() }
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        listOf(
            R.string.tracking_count_movies to found?.movies,
            R.string.tracking_count_series to found?.series,
            R.string.tracking_count_episodes to found?.episodes,
        ).forEach { (label, value) ->
            Column(horizontalAlignment = Alignment.End) {
                BasicText(value?.let { format.format(it.toLong()) } ?: "…", style = MoriviaText.Body.copy(color = ink, textAlign = TextAlign.End))
                BasicText(stringResource(label), style = MoriviaText.Small.copy(color = soft, fontSize = 12.sp))
            }
        }
    }
}

@Composable
private fun TraktConnectDialog(onDone: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<TraktCode?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        code = null
        failed = false
        val started = runCatching { AppGraph.trakt.startCode() }.getOrNull()
        if (started == null) {
            failed = true
            return@LaunchedEffect
        }
        code = started
        var left = started.expiresInSeconds
        while (left > 0) {
            delay(started.intervalSeconds * 1000L)
            left -= started.intervalSeconds
            try {
                if (AppGraph.trakt.checkCode(started)) {
                    onDone()
                    return@LaunchedEffect
                }
            } catch (e: TrackingRefused) {
                break
            } catch (e: java.io.IOException) {
                // The network was away for a moment; ask again.
            }
        }
        failed = true
    }

    CodeDialog(
        title = "Trakt",
        mark = TraktMark,
        qr = code?.url,
        code = code?.code,
        page = code?.url,
        failed = failed,
        onRetry = { attempt++ },
        onDone = onDone,
    )
}

@Composable
private fun MdblistConnectDialog(onDone: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<MdblistCode?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        code = null
        failed = false
        val started = runCatching { AppGraph.mdblist.startCode() }.getOrNull()
        if (started == null) {
            failed = true
            return@LaunchedEffect
        }
        code = started
        var left = started.expiresInSeconds
        while (left > 0) {
            delay(started.intervalSeconds * 1000L)
            left -= started.intervalSeconds
            try {
                if (AppGraph.mdblist.checkCode(started)) {
                    onDone()
                    return@LaunchedEffect
                }
            } catch (e: TrackingRefused) {
                break
            } catch (e: java.io.IOException) {
                // The network was away for a moment; ask again.
            }
        }
        failed = true
    }

    CodeDialog(
        title = "MDBList",
        mark = MdblistMark,
        qr = code?.qr,
        code = code?.code,
        page = code?.url,
        failed = failed,
        onRetry = { attempt++ },
        onDone = onDone,
    )
}

@Composable
private fun SimklConnectDialog(onDone: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var pin by remember { mutableStateOf<SimklPin?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        pin = null
        failed = false
        val started = runCatching { AppGraph.simkl.startPin() }.getOrNull()
        if (started == null) {
            failed = true
            return@LaunchedEffect
        }
        pin = started
        var left = started.expiresInSeconds
        while (left > 0) {
            delay(started.intervalSeconds * 1000L)
            left -= started.intervalSeconds
            if (runCatching { AppGraph.simkl.checkPin(started) }.getOrDefault(false)) {
                onDone()
                return@LaunchedEffect
            }
        }
        failed = true
    }

    CodeDialog(
        title = "Simkl",
        mark = SimklMark,
        qr = pin?.let { it.url.trimEnd('/') + "/" + it.code },
        code = pin?.code,
        page = pin?.url,
        failed = failed,
        onRetry = { attempt++ },
        onDone = onDone,
    )
}

/**
 * A QR code and a short code to approve on a phone; "Try again" appears when it runs out.
 * With a [mark] the dialog wears that service's own look: its badge, and its colour around the card and the QR code.
 */
@Composable
internal fun CodeDialog(
    title: String,
    qr: String?,
    code: String?,
    page: String?,
    failed: Boolean,
    onRetry: () -> Unit,
    onDone: () -> Unit,
    mark: ServiceMark? = null,
    /** A line under the code: where the key is, or what went wrong with the last one. */
    note: String? = null,
    noteIsError: Boolean = false,
) {
    val button = remember { FocusRequester() }
    MoriviaDialog(onDismiss = onDone, width = 600.dp) {
        LaunchedEffect(Unit) { runCatching { button.requestFocus() } }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (mark != null) ServiceBadge(mark)
            BasicText(title, style = MoriviaText.Title.copy(color = Color.White))
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(180.dp).clip(RoundedCornerShape(14.dp)).background(Color.White)
                    .then(if (mark != null) Modifier.border(4.dp, mark.color, RoundedCornerShape(14.dp)) else Modifier)
                    .padding(14.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (qr != null && !failed) QrCode(qr, Modifier.fillMaxSize())
                else if (!failed) MoriviaSpinner(color = Color.Black)
            }
            Column {
                BasicText(
                    when {
                        failed -> stringResource(R.string.tracking_failed)
                        page != null -> stringResource(R.string.tracking_pin_steps, page.substringAfter("://").trimEnd('/'))
                        else -> " "
                    },
                    style = MoriviaText.Body.copy(color = MoriviaColors.TextSecondary),
                )
                Spacer(Modifier.height(12.dp))
                BasicText(
                    if (failed) " " else code ?: " ",
                    style = MoriviaText.Display.copy(color = Color.White, fontSize = if ((code?.length ?: 0) > 8) 24.sp else 36.sp, letterSpacing = 4.sp),
                )
                if (note != null && !failed) {
                    Spacer(Modifier.height(12.dp))
                    BasicText(note, style = MoriviaText.Small.copy(color = if (noteIsError) Color(0xFFFF8A8A) else MoriviaColors.TextSecondary))
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (failed) CapsuleButton(stringResource(R.string.player_retry), onClick = onRetry, primary = true)
            CapsuleButton(stringResource(R.string.pin_cancel), onClick = onDone, modifier = Modifier.focusRequester(button))
        }
    }
}
