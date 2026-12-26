package com.morivia.tv.main

import androidx.compose.foundation.layout.Arrangement
import com.morivia.tv.design.Reveal
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.DebridCode
import com.morivia.tv.data.DebridException
import com.morivia.tv.data.DebridService
import com.morivia.tv.data.MdblistStore
import com.morivia.tv.data.SharedLogin
import com.morivia.tv.data.TmdbPart
import com.morivia.tv.data.TmdbStore
import com.morivia.tv.data.TrackingRefused
import com.morivia.tv.design.CapsuleButton
import com.morivia.tv.design.Choice
import com.morivia.tv.design.ChoiceDialog
import com.morivia.tv.design.MoriviaColors
import com.morivia.tv.design.MoriviaText
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle
import com.morivia.tv.design.TextEntryDialog
import kotlinx.coroutines.delay

/** What is open over the pane. */
private sealed interface IntegrationDialog {
    data class How(val service: DebridService) : IntegrationDialog
    data class Code(val service: DebridService) : IntegrationDialog
    data class Key(val service: DebridService, val way: String? = null) : IntegrationDialog
    data class Leave(val service: DebridService) : IntegrationDialog
    data object Prepare : IntegrationDialog
    data object TmdbKey : IntegrationDialog
    data object TmdbLeave : IntegrationDialog
    data object TmdbLanguage : IntegrationDialog
    data object MdblistKey : IntegrationDialog
    data object MdblistLeave : IntegrationDialog
    data object AnimeSkip : IntegrationDialog
    data object IntroDb : IntegrationDialog
}

/** Settings → Integrations: the debrid and cloud accounts this profile uses, the first profile's or its own. */
@Composable
internal fun IntegrationsPane() {
    val debrid = AppGraph.debrid
    var dialog by remember { mutableStateOf<IntegrationDialog?>(null) }
    val close = { dialog = null }
    // TMDB and MDBList open like the cards in Tracking, each on its own, once they have a key.
    var opened by remember { mutableStateOf(emptySet<String>()) }
    fun toggle(key: String) { opened = if (key in opened) opened - key else opened + key }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaneTitle(stringResource(R.string.settings_integrations))
        Heading(stringResource(R.string.settings_group_services))
        // Each card takes two rows' places while the section is built (see PaneBuild).
        if (com.morivia.tv.design.paneCard()) TmdbCard(
            open = CARD_TMDB in opened,
            onToggle = { toggle(CARD_TMDB) },
            onConnect = { dialog = IntegrationDialog.TmdbKey },
            onLeave = { dialog = IntegrationDialog.TmdbLeave },
            onLanguage = { dialog = IntegrationDialog.TmdbLanguage },
        )
        if (com.morivia.tv.design.paneCard()) MdblistCard(
            open = CARD_MDBLIST in opened,
            onToggle = { toggle(CARD_MDBLIST) },
            onConnect = { dialog = IntegrationDialog.MdblistKey },
            onLeave = { dialog = IntegrationDialog.MdblistLeave },
        )
        Heading("Anime-Skip")
        WhoseLogin(SharedLogin.SKIP_TIMES)
        val skipShared = usesFirstLogin(SharedLogin.SKIP_TIMES)
        val animeStatus = stringResource(if (AppGraph.settings.animeSkipId.isBlank()) R.string.animeskip_none else R.string.animeskip_set)
        val introStatus = stringResource(if (AppGraph.settings.introDbKey.isBlank()) R.string.introdb_none else R.string.introdb_set)
        if (skipShared) {
            SharedStatus(stringResource(R.string.animeskip_id), animeStatus)
            SharedStatus(stringResource(R.string.introdb_key), introStatus)
        } else {
            SettingRow(
                title = stringResource(R.string.animeskip_id),
                subtitle = animeStatus,
                onClick = { dialog = IntegrationDialog.AnimeSkip },
            )
            SettingRow(
                title = stringResource(R.string.introdb_key),
                subtitle = introStatus,
                onClick = { dialog = IntegrationDialog.IntroDb },
            )
        }
        Heading(stringResource(R.string.debrid_title))
        BasicText(stringResource(R.string.debrid_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
        WhoseLogin(SharedLogin.DEBRID)
        val debridShared = usesFirstLogin(SharedLogin.DEBRID)
        DebridService.entries.forEach { service ->
            val name = debrid.accounts[service]
            val status = when {
                name == null -> stringResource(R.string.tracking_connect)
                name.isBlank() -> stringResource(R.string.tracking_connected)
                else -> stringResource(R.string.tracking_connected_as, name)
            }
            // A profile on the first profile's login sees it, but signing in or out is the first profile's.
            if (debridShared) {
                SharedStatus(service.label, status)
            } else {
                SettingRow(
                    title = service.label,
                    subtitle = status,
                    onClick = {
                        dialog = when {
                            name != null -> IntegrationDialog.Leave(service)
                            service.codeSignIn -> IntegrationDialog.How(service)
                            else -> IntegrationDialog.Key(service)
                        }
                    },
                )
            }
        }
        Reveal(debrid.connected && !debridShared) {
            SettingToggle(
                stringResource(R.string.debrid_resolve),
                subtitle = stringResource(R.string.debrid_resolve_sub),
                default = true,
                checked = debrid.resolveOn,
                onChange = debrid::changeResolveOn,
            )
        }
        Reveal(debrid.resolving) {
            SettingRow(
                title = stringResource(R.string.debrid_prepare),
                subtitle = if (debrid.prepareCount == 0) stringResource(R.string.player_off) else countLabel(R.string.player_sources, debrid.prepareCount),
                isDefault = debrid.prepareCount == 0,
                onClick = { dialog = IntegrationDialog.Prepare },
            )
        }
        Heading(stringResource(R.string.sources_title))
        SourceSettings()
    }

    when (val open = dialog) {
        null -> Unit
        IntegrationDialog.TmdbKey -> TmdbKeyDialog {
            // A key that TMDB took opens the card on what it now offers.
            if (AppGraph.tmdb.connected) opened = opened + CARD_TMDB
            close()
        }
        // Both can be typed with the remote (and left empty to clear) or sent from morivia.app.
        IntegrationDialog.IntroDb -> {
            // IntroDB turns down any key that does not start with idb_, so such a key is not kept.
            val wrong = stringResource(R.string.debrid_key_wrong)
            var typedError by remember { mutableStateOf<String?>(null) }
            ApiKeyDialog(
            title = stringResource(R.string.introdb_key),
            keyPage = "introdb.app",
            onDone = close,
            typed = {
                TextEntryDialog(
                    title = stringResource(R.string.introdb_key),
                    hint = "idb_…",
                    confirmLabel = stringResource(R.string.playback_save),
                    busy = false,
                    error = typedError,
                    initial = AppGraph.settings.introDbKey,
                    message = stringResource(R.string.introdb_message),
                    password = true,
                    allowBlank = true,
                    onConfirm = {
                        if (!introDbKeyLooksRight(it)) {
                            typedError = wrong
                        } else {
                            AppGraph.settings.changeIntroDbKey(it.trim())
                            close()
                        }
                    },
                    onDismiss = close,
                )
            },
        ) { key ->
            if (!introDbKeyLooksRight(key)) {
                wrong
            } else {
                AppGraph.settings.changeIntroDbKey(key.trim())
                null
            }
        }
        }
        IntegrationDialog.AnimeSkip -> ApiKeyDialog(
            title = stringResource(R.string.animeskip_id),
            keyPage = "anime-skip.com",
            onDone = close,
            typed = {
                TextEntryDialog(
                    title = stringResource(R.string.animeskip_id),
                    initial = AppGraph.settings.animeSkipId,
                    hint = stringResource(R.string.animeskip_hint),
                    allowBlank = true,
                    confirmLabel = stringResource(R.string.playback_save),
                    busy = false,
                    error = null,
                    onConfirm = {
                        AppGraph.settings.changeAnimeSkipId(it)
                        close()
                    },
                    onDismiss = close,
                )
            },
        ) { key ->
            AppGraph.settings.changeAnimeSkipId(key)
            null
        }
        IntegrationDialog.TmdbLeave -> DisconnectDialog(
            "TMDB",
            onConfirm = {
                AppGraph.tmdb.disconnect()
                opened = opened - CARD_TMDB
                close()
            },
            onDismiss = close,
        )
        IntegrationDialog.MdblistKey -> MdblistKeyDialog {
            if (AppGraph.mdblist.keyConnected) opened = opened + CARD_MDBLIST
            close()
        }
        IntegrationDialog.MdblistLeave -> DisconnectDialog(
            "MDBList",
            onConfirm = {
                AppGraph.mdblist.removeKey()
                opened = opened - CARD_MDBLIST
                close()
            },
            onDismiss = close,
        )
        IntegrationDialog.TmdbLanguage -> ChoiceDialog(
            stringResource(R.string.tmdb_language),
            listOf(Choice("", stringResource(R.string.tmdb_language_app))) + tmdbLanguages(),
            AppGraph.tmdb.language,
            default = "",
            onPick = {
                AppGraph.tmdb.changeLanguage(it)
                close()
            },
            onDismiss = close,
        )
        is IntegrationDialog.How -> ChoiceDialog(
            open.service.label,
            listOf(
                Choice(KEY_WAY_CODE, stringResource(R.string.debrid_with_code)),
                Choice(KEY_WAY_WEB, stringResource(R.string.key_with_web)),
                Choice(KEY_WAY_TYPED, stringResource(R.string.debrid_with_key)),
            ),
            KEY_WAY_CODE,
            mark = false,
            // One choice for all three ways, so "Enter an API key" is not asked twice.
            onPick = { dialog = if (it == KEY_WAY_CODE) IntegrationDialog.Code(open.service) else IntegrationDialog.Key(open.service, it) },
            onDismiss = close,
        )
        is IntegrationDialog.Code -> DebridCodeDialog(open.service, close)
        is IntegrationDialog.Key -> DebridKeyDialog(open.service, open.way, close)
        is IntegrationDialog.Leave -> ChoiceDialog(
            open.service.label,
            listOf(
                Choice("keep", stringResource(R.string.tracking_keep)),
                Choice("leave", stringResource(R.string.tracking_disconnect)),
            ),
            "keep",
            mark = false,
            onPick = {
                if (it == "leave") debrid.disconnect(open.service)
                close()
            },
            onDismiss = close,
        )
        IntegrationDialog.Prepare -> ChoiceDialog(
            stringResource(R.string.debrid_prepare),
            listOf(Choice("0", stringResource(R.string.player_off))) +
                (1..3).map { Choice(it.toString(), countLabel(R.string.player_sources, it), stringResource(R.string.debrid_prepare_note)) },
            debrid.prepareCount.toString(),
            default = "0",
            onPick = {
                debrid.changePrepareCount(it.toInt())
                close()
            },
            onDismiss = close,
        )
    }
}

@Composable
private fun DebridCodeDialog(service: DebridService, onDone: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<DebridCode?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(attempt) {
        code = null
        failed = false
        val started = runCatching { AppGraph.debrid.startCode(service) }.getOrNull()
        if (started == null) {
            failed = true
            return@LaunchedEffect
        }
        code = started
        var left = started.expiresInSeconds
        while (left > 0) {
            delay(started.intervalSeconds * 1000L)
            left -= started.intervalSeconds
            if (runCatching { AppGraph.debrid.checkCode(started) }.getOrDefault(false)) {
                onDone()
                return@LaunchedEffect
            }
        }
        failed = true
    }

    CodeDialog(
        title = service.label,
        qr = code?.qr,
        code = code?.code,
        page = code?.page,
        failed = failed,
        onRetry = { attempt++ },
        onDone = onDone,
    )
}

@Composable
private fun DebridKeyDialog(service: DebridService, way: String?, onDone: () -> Unit) {
    val wrong = stringResource(R.string.debrid_key_wrong)
    val failed = stringResource(R.string.debrid_failed)
    val connect: suspend (String) -> String? = { key ->
        try {
            AppGraph.debrid.connectWithKey(service, key)
            null
        } catch (e: DebridException) {
            if (e.reason == DebridException.Reason.BadKey) wrong else failed
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            // A key with a character no web request may carry, such as a line break from the phone.
            wrong
        } catch (e: Exception) {
            failed
        }
    }
    // Typed with the remote, or sent from morivia.app.
    ApiKeyDialog(service.label, service.keyPage, onDone, way = way, connect = connect)
}

/** TMDB's own regional tags for languages that have one in use here; every other ISO 639-1 language goes as it is. */
private val TMDB_REGIONS = mapOf(
    "en" to "en-US", "fi" to "fi-FI", "sv" to "sv-SE", "nb" to "nb-NO", "da" to "da-DK",
    "de" to "de-DE", "fr" to "fr-FR", "es" to "es-ES", "it" to "it-IT", "et" to "et-EE",
)

/** Every ISO 639-1 language for TMDB, named in its own language, in alphabetical order. */
private fun tmdbLanguages(): List<Choice> {
    val order = java.text.Collator.getInstance(java.util.Locale.getDefault())
    return PLAYBACK_LANGUAGES.map { code ->
        val own = java.util.Locale.forLanguageTag(code)
        val name = own.getDisplayLanguage(own).ifBlank { code }.replaceFirstChar { it.titlecase(own) }
        Choice(TMDB_REGIONS[code] ?: code, name)
    }.sortedWith { a, b -> order.compare(a.label, b.label) }
}

private const val CARD_TMDB = "tmdb"
private const val CARD_MDBLIST = "mdblist"

private val TmdbMark = ServiceMark(R.drawable.logo_tmdb, Color(0xFF01B4E4), Color(0x5901B4E4))

/** What an open card holds, set in from its edges. */
@Composable
private fun CardBody(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/**
 * TMDB: without a key, OK asks for it; with one, the card opens to the main switch, the language and
 * each part TMDB adds to title pages, and Disconnect.
 */
@Composable
private fun TmdbCard(open: Boolean, onToggle: () -> Unit, onConnect: () -> Unit, onLeave: () -> Unit, onLanguage: () -> Unit) {
    val tmdb = AppGraph.tmdb
    WhoseLogin(SharedLogin.TMDB)
    // A profile on the first profile's key sees it, but adding or removing it is the first profile's.
    val shared = usesFirstLogin(SharedLogin.TMDB)
    ServiceCardFrame(
        title = "TMDB",
        status = stringResource(
            when {
                tmdb.connected -> R.string.tracking_connected
                shared -> R.string.tracking_not_connected
                else -> R.string.tracking_connect_key
            },
        ),
        mark = TmdbMark,
        open = open && tmdb.connected,
        opens = tmdb.connected,
        onClick = {
            when {
                tmdb.connected -> onToggle()
                !shared -> onConnect()
            }
        },
    ) {
        CardBody {
            BasicText(stringResource(R.string.tmdb_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
            SettingToggle(
                stringResource(R.string.tmdb_enrich),
                tmdb.enriching,
                { tmdb.changeEnriching(it) },
                subtitle = stringResource(R.string.tmdb_enrich_sub),
                default = true,
            )
            SettingRow(
                title = stringResource(R.string.tmdb_language),
                subtitle = tmdbLanguages().firstOrNull { it.key == tmdb.language }?.label ?: stringResource(R.string.tmdb_language_app),
                isDefault = tmdb.language.isEmpty(),
                onClick = onLanguage,
            )
            Heading(stringResource(R.string.tmdb_parts))
            TmdbPart.entries.forEach { part ->
                SettingToggle(stringResource(partLabel(part)), tmdb.partOn(part), { tmdb.change(part, it) }, default = true)
            }
            if (!shared) {
                Spacer(Modifier.height(6.dp))
                CapsuleButton(stringResource(R.string.tracking_disconnect), onClick = onLeave)
            }
        }
    }
}

/**
 * MDBList ratings, like TMDB: without an API key, OK asks for it; with one, the card opens to the
 * rating switches, the sites and Disconnect.
 */
@Composable
private fun MdblistCard(open: Boolean, onToggle: () -> Unit, onConnect: () -> Unit, onLeave: () -> Unit) {
    var orderOpen by remember { mutableStateOf(false) }
    val mdblist = AppGraph.mdblist
    WhoseLogin(SharedLogin.MDBLIST_KEY)
    // The key may be the first profile's; the account in Tracking is always the profile's own.
    val shared = usesFirstLogin(SharedLogin.MDBLIST_KEY)
    val status = when {
        mdblist.keyConnected && mdblist.keyUser.isNotBlank() -> stringResource(R.string.tracking_connected_as, mdblist.keyUser)
        mdblist.keyConnected -> stringResource(R.string.tracking_connected)
        shared -> stringResource(R.string.tracking_not_connected)
        else -> stringResource(R.string.tracking_connect_key)
    }
    ServiceCardFrame(
        title = "MDBList",
        status = status,
        mark = MdblistMark,
        open = open && mdblist.keyConnected,
        opens = mdblist.keyConnected,
        onClick = {
            when {
                mdblist.keyConnected -> onToggle()
                !shared -> onConnect()
            }
        },
    ) {
        CardBody {
            BasicText(stringResource(R.string.mdblist_ratings_intro), style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary))
            SettingToggle(
                stringResource(R.string.mdblist_ratings_on),
                mdblist.ratingsOn,
                { mdblist.changeRatingsOn(it) },
                subtitle = stringResource(R.string.mdblist_ratings_on_sub),
                default = true,
            )
            SettingToggle(
                stringResource(R.string.mdblist_ratings_home),
                mdblist.ratingsOnHome,
                { mdblist.changeRatingsOnHome(it) },
                subtitle = stringResource(R.string.mdblist_ratings_home_sub),
                default = false,
            )
            Heading(stringResource(R.string.mdblist_sites))
            val siteNames = MdblistStore.SITES.toMap()
            SettingRow(
                stringResource(R.string.mdblist_order),
                subtitle = mdblist.siteOrder.joinToString(" · ") { siteNames[it] ?: it },
                isDefault = mdblist.siteOrder == MdblistStore.SITES.map { it.first },
                onClick = { orderOpen = true },
            )
            mdblist.siteOrder.forEach { id ->
                SettingToggle(siteNames[id] ?: id, id !in mdblist.sitesOff, { mdblist.changeSite(id, it) }, default = true)
            }
            if (orderOpen) {
                // Picking a site puts it first; the list stays open so a whole order can be set in one go.
                ChoiceDialog(
                    stringResource(R.string.mdblist_first),
                    mdblist.siteOrder.map { Choice(it, siteNames[it] ?: it) },
                    mdblist.siteOrder.first(),
                    onPick = { mdblist.moveSiteFirst(it) },
                    onDismiss = { orderOpen = false },
                    mark = false,
                    stays = mdblist.siteOrder.toSet(),
                )
            }
            if (!shared) {
                Spacer(Modifier.height(6.dp))
                CapsuleButton(stringResource(R.string.tracking_disconnect), onClick = onLeave)
            }
        }
    }
}

private fun partLabel(part: TmdbPart): Int = when (part) {
    TmdbPart.Artwork -> R.string.tmdb_artwork
    TmdbPart.Basics -> R.string.tmdb_basics
    TmdbPart.Details -> R.string.tmdb_details
    TmdbPart.Credits -> R.string.detail_cast
    TmdbPart.Companies -> R.string.detail_companies
    TmdbPart.Episodes -> R.string.detail_episodes
    TmdbPart.SeasonPosters -> R.string.tmdb_season_posters
    TmdbPart.Trailers -> R.string.tmdb_trailers
    TmdbPart.Similar -> R.string.detail_similar
    TmdbPart.Collection -> R.string.tmdb_collection
}

@Composable
private fun TmdbKeyDialog(onDone: () -> Unit) {
    val wrong = stringResource(R.string.tmdb_key_wrong)
    val failed = stringResource(R.string.debrid_failed)
    ApiKeyDialog("TMDB", TmdbStore.KEY_PAGE, onDone) { key ->
        val accepted = try {
            Result.success(AppGraph.tmdb.connect(key))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        when (accepted.getOrNull()) {
            true -> null
            false -> wrong
            null -> failed
        }
    }
}

@Composable
private fun MdblistKeyDialog(onDone: () -> Unit) {
    val wrong = stringResource(R.string.debrid_key_wrong)
    val failed = stringResource(R.string.tracking_sync_failed)
    ApiKeyDialog("MDBList", "mdblist.com/preferences", onDone) { key ->
        try {
            AppGraph.mdblist.connectKey(key)
            null
        } catch (e: TrackingRefused) {
            wrong
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failed
        }
    }
}

/** Empty clears the key; anything else must look like an IntroDB key. */
private fun introDbKeyLooksRight(key: String): Boolean = key.isBlank() || key.trim().startsWith("idb_")

/** True when the profile in use signs in to [login] with the first profile's account. */
private fun usesFirstLogin(login: SharedLogin): Boolean {
    val profiles = AppGraph.profiles
    val id = profiles.activeId ?: return false
    return id != profiles.primaryId && !profiles.ownsLogin(id, login)
}

/**
 * For every profile but the first: whether this integration uses the first profile's login or one
 * of this profile's own. The first profile's login is the shared one, so it has no such choice.
 */
@Composable
private fun WhoseLogin(login: SharedLogin) {
    val profiles = AppGraph.profiles
    val id = profiles.activeId ?: return
    if (id == profiles.primaryId) return
    val first = profiles.profiles.firstOrNull()?.name.orEmpty()
    val shared = !profiles.ownsLogin(id, login)
    SettingRow(
        title = stringResource(R.string.login_whose),
        subtitle = if (shared) stringResource(R.string.login_same_as, com.morivia.tv.design.ownDirection(first)) else stringResource(R.string.login_own),
        onClick = { AppGraph.changeOwnLogin(login, own = shared) },
    )
}

/** A login shown but not changeable here: it belongs to the first profile. */
@Composable
private fun SharedStatus(title: String, status: String) {
    BasicText(
        "$title  ·  $status",
        style = MoriviaText.Small.copy(color = MoriviaColors.TextSecondary),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
}
