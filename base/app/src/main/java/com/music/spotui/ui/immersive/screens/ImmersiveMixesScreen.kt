/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/MixesScreen.kt at a085ac6f.
 * Modified for Orpheon, 2026-11: BitChord's YouTube Music "Mixed for you" page (KeyedMix, HomeShelf,
 * ShelfItem, UiState) is rebuilt on Orpheon's Spotify home feed, so the page takes a `MixesFeed`
 * (the playlist cards of the feed's mixes-type shelves) instead of a UiState of KeyedMix; `groupMixes`
 * sorts Spotify's names (Discover Weekly, Release Radar, On Repeat, Repeat Rewind, Time Capsule,
 * Daylist, Daily Mix N, "<Mood> Mix") rather than YouTube's, and the mood heading is read off the
 * shown titles instead of an English title beside them. The station tiles are the artwork under a
 * veil with no centred logo (Orpheon has no mark drawable and no tiny-decode blur: ImmersiveCover
 * loads the real cover), the feature cards caption on Immersive.Raised rather than on a band tinted
 * from the artwork (Orpheon has no per-card palette), pull-to-refresh and the sign-in banner are
 * dropped (the feed is the Home feed, and Orpheon signs in through its own sheet), and the page is
 * drawn in the Immersive chrome (ImmersivePageFrame, the collapsing top bar) and opens playlists
 * through Orpheon's own home-item navigation.
 */
package com.music.spotui.ui.immersive.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.ui.components.onHomeItemClick
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveCover
import com.music.spotui.ui.immersive.components.ImmersiveMessageState
import com.music.spotui.ui.immersive.components.ImmersiveShelf
import com.music.spotui.ui.immersive.components.ImmersiveShelfCard
import com.music.spotui.ui.immersive.components.ImmersiveShelfCardWidth
import com.music.spotui.ui.immersive.components.ImmersiveShelfRow
import com.music.spotui.ui.immersive.components.SectionHeader
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.components.immersiveFeedSkeleton
import com.music.spotui.ui.immersive.components.immersiveThumbnailBorder
import com.music.spotui.ui.immersive.pages.ImmersivePageFrame
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveLargeTitle
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.look.continuous
import com.music.spotui.ui.viewmodel.HomeViewModel

/**
 * The mixes page's input: the playlist cards Spotify's home feed carries in its mixes-type shelves
 * ("Your top mixes", "Made for you"), as Orpheon's feed hands them over.
 *
 * BitChord read a `UiState<List<KeyedMix>>` from its own YouTube Music client, where every mix also
 * carried an English title to sort by. Spotify's home feed is the only mix source Orpheon has, so
 * the page takes the cards themselves and sorts them by their shown names (see [groupMixes]).
 *
 * @property heading the first mixes shelf's own title, or "" when it had none (the page then says
 *   "Mixes").
 * @property mixes every mix, once each, in the order the feed listed them.
 */
data class MixesFeed(val heading: String, val mixes: List<HomeItem.Playlist>)

/**
 * The mixes shelves of this feed, as the page's input; null when the feed carries none.
 *
 * A shelf counts as a mixes shelf when all its cards are playlists and at least half of them are
 * named like a mix ([mixKind]). That is what tells "Your top mixes" (Daily Mix 1…6, Discover Weekly)
 * from "Jump back in" (albums and playlists) and "Recently played" (playlists, but no mix names).
 */
internal fun List<HomeSection>.mixesFeed(): MixesFeed? {
    val shelves = filter { it.isMixesShelf() }
    if (shelves.isEmpty()) return null
    val mixes = shelves.flatMap { shelf -> shelf.items.mapNotNull { it as? HomeItem.Playlist } }
        .distinctBy { it.id.ifBlank { it.name.lowercase() } }
    if (mixes.isEmpty()) return null
    return MixesFeed(heading = shelves.first().title.trim(), mixes = mixes)
}

/** True when this shelf is one of the feed's mixes shelves (see [mixesFeed]). */
internal fun HomeSection.isMixesShelf(): Boolean {
    if (items.isEmpty() || items.any { it !is HomeItem.Playlist }) return false
    val named = items.count { (it as HomeItem.Playlist).mixKind() != null }
    return named * 2 >= items.size
}

/**
 * Spotify's mixes, laid out the way BitChord lays out YouTube Music's "Mixed for you" cards: a
 * three-across grid of the named mixes, a carousel of the listener's own, and a shelf per mood.
 *
 * The home feed lists them in one undivided run per shelf, so the page sorts them by name:
 *
 * - The named mixes everyone gets ([SIGNATURE_MIXES]: Discover Weekly, Release Radar, On Repeat,
 *   Repeat Rewind, Time Capsule, Daylist) become the tiles, in that fixed order.
 * - "Daily Mix 1", "Daily Mix 2"… are the listener's own, numbered mixes: the feature carousel, in
 *   number order (BitChord's My Mixes, which YouTube names by what they sound like).
 * - A mood's mixes — "Chill Mix", "Chill Mix 2" — are gathered under the words in front of "Mix",
 *   in the order the feed first names each mood, one shelf per mood; the heading is those words as
 *   shown (see [moodHeading]).
 * - Anything else (a mix named in a way this rule does not know, in another language) still shows,
 *   after the daily mixes in the carousel: nothing is dropped for having an unexpected name.
 */
internal fun groupMixes(feed: MixesFeed): MixSections {
    val unique = feed.mixes.distinctBy { it.id.ifBlank { it.name.lowercase() } }
    val stations = mutableListOf<Pair<Int, HomeItem.Playlist>>()
    val yours = mutableListOf<Pair<Int, HomeItem.Playlist>>()
    val others = mutableListOf<HomeItem.Playlist>()
    // Keyed by the lower-cased mood name; the value keeps the name as the feed first spelled it.
    val moods = LinkedHashMap<String, Pair<String, MutableList<Pair<Int, HomeItem.Playlist>>>>()
    fun addMood(name: String, order: Int, item: HomeItem.Playlist) {
        moods.getOrPut(name.lowercase()) { name to mutableListOf() }.second += order to item
    }
    unique.forEach { mix ->
        val name = mix.name.trim()
        when (mix.mixKind()) {
            MixKind.STATION -> stations += SIGNATURE_MIXES.indexOf(name.lowercase()) to mix
            MixKind.DAILY -> yours += (DAILY_MIX.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE) to mix
            MixKind.MOOD -> {
                val numbered = NUMBERED_MIX.matchEntire(name)
                if (numbered != null) addMood(numbered.groupValues[1], numbered.groupValues[2].toInt(), mix)
                else addMood(MOOD_MIX.matchEntire(name)?.groupValues?.get(1) ?: name, 0, mix)
            }
            null -> others += mix
        }
    }
    return MixSections(
        stations = stations.sortedBy { it.first }.map { it.second },
        yours = yours.sortedBy { it.first }.map { it.second } + others,
        moods = moods.map { (key, entry) ->
            val (name, members) = entry
            MoodMixes(key = key, name = moodHeading(name, members.map { it.second }), items = members.sortedBy { it.first }.map { it.second })
        },
    )
}

/**
 * A mood row's heading, read off the mixes themselves: the words they carry in front of "Mix" and
 * its number — "Chill Mix 1" and "Chill Mix 2" give "Chill". BitChord had each mix's English title to
 * look the mood's name up in; Spotify's feed gives only the shown titles, and this rule needs no
 * word list, so it holds in every language the feed is shown in.
 */
private fun moodHeading(moodName: String, members: List<HomeItem.Playlist>): String =
    moodName.trim().ifBlank { members.firstOrNull()?.name?.trim().orEmpty() }

/**
 * One mood's mixes: its Supermix first (BitChord's ordering), then the numbered ones in order.
 *
 * @property key the mood's name, lower-case — stable across recompositions and languages.
 * @property name the heading, as the feed spells it.
 */
internal data class MoodMixes(val key: String, val name: String, val items: List<HomeItem.Playlist>)

/** The mixes sorted into the page's three kinds; see [groupMixes]. */
internal class MixSections(
    val stations: List<HomeItem.Playlist>,
    val yours: List<HomeItem.Playlist>,
    val moods: List<MoodMixes>,
) {
    val isEmpty: Boolean get() = stations.isEmpty() && yours.isEmpty() && moods.isEmpty()
}

/** The three shapes a mix name takes on Spotify; null for a name the page does not know. */
private enum class MixKind { STATION, DAILY, MOOD }

private fun HomeItem.Playlist.mixKind(): MixKind? {
    val name = name.trim()
    return when {
        name.lowercase() in SIGNATURE_MIXES -> MixKind.STATION
        DAILY_MIX.matches(name) -> MixKind.DAILY
        NUMBERED_MIX.matches(name) || MOOD_MIX.matches(name) -> MixKind.MOOD
        else -> null
    }
}

/**
 * The mixes page of the Immersive look: the named mixes as tiles, the daily mixes as a carousel,
 * then a shelf per mood. Reached from the "See all" on the mixes shelf of the Immersive Home.
 *
 * The mixes are the Home feed's own (the cached feed answers at once, and the page asks again as
 * Home does), so a mix tapped here opens the same playlist card Home would open.
 */
@Composable
fun ImmersiveMixesScreen(navController: NavController) {
    val homeViewModel: HomeViewModel = viewModel()
    val home by homeViewModel.home.collectAsState()
    val feed = (home as? Response.Success)?.data
    val mixes = remember(feed) { feed?.sections.orEmpty().mixesFeed() }
    val sections = remember(mixes) { mixes?.let(::groupMixes) }
    val failure = (home as? Response.Error)?.error
    val title = mixes?.heading?.takeIf { it.isNotBlank() } ?: stringResource(R.string.mixes_title)
    val listState = rememberLazyListState()
    val open: (HomeItem.Playlist) -> Unit = remember(navController) { { onHomeItemClick(navController, it) } }

    ImmersivePageFrame {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
            modifier = Modifier.fillMaxSize().immersiveHazeSource(),
        ) {
            immersiveLargeTitle(title)
            when {
                // A feed that came back, with no mix on it at all (or none this page can read as
                // one): the empty page, not a skeleton that never ends.
                sections != null && !sections.isEmpty -> {
                    if (sections.stations.isNotEmpty()) {
                        item(key = "mixes:stations") { StationGrid(sections.stations, open) }
                    }
                    if (sections.yours.isNotEmpty()) {
                        item(key = "mixes:yours") {
                            FeatureCarousel(stringResource(R.string.mixes_yours), sections.yours, open)
                        }
                    }
                    // A shelf per mood, so these rows read like the feed's own shelves.
                    sections.moods.forEach { mood ->
                        item(key = "mixes:mood:${mood.key}") { MoodShelf(mood, open) }
                    }
                }
                failure != null -> item(key = "mixes:error") {
                    ImmersiveMessageState(
                        message = failure,
                        actionLabel = stringResource(R.string.home_retry),
                        onAction = homeViewModel::retry,
                    )
                }
                feed != null -> item(key = "mixes:none") { ImmersiveMessageState(stringResource(R.string.mixes_none)) }
                else -> immersiveFeedSkeleton(shelves = 2, firstIsHero = false)
            }
        }
        ImmersiveTopBar(title = title, listState = listState, onBack = { navController.navigateUp() })
    }
}

/**
 * The named mixes as square tiles, three across (six on a wide screen), the way BitChord opens its
 * stations. A short last row keeps its tiles the width of the rest.
 */
@Composable
private fun StationGrid(mixes: List<HomeItem.Playlist>, onOpen: (HomeItem.Playlist) -> Unit) {
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Immersive.Gutter)
            .padding(bottom = 26.dp),
    ) {
        val columns = if (maxWidth >= WideGridWidth) 6 else 3
        Column(verticalArrangement = Arrangement.spacedBy(TileSpacing)) {
            mixes.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(TileSpacing)) {
                    row.forEach { mix ->
                        StationTile(
                            mix = mix,
                            onClick = { onOpen(mix) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/**
 * One named mix, as a station: its artwork over the whole tile, a veil so the name reads on a pale
 * cover, and the name along the foot.
 *
 * BitChord blurred the artwork down to colour alone and set its mark in the middle. Orpheon has no
 * mark drawable and no tiny-decode of its own ([ImmersiveCover] loads the real cover), so the
 * tile keeps the cover and lets the veil do the work.
 */
@Composable
private fun StationTile(mix: HomeItem.Playlist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(TileCorner).continuous()
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .immersiveThumbnailBorder(shape)
            .background(Immersive.Raised)
            .immersiveClickable(onClick = onClick),
    ) {
        ImmersiveCover(
            url = mix.imageUrl,
            modifier = Modifier.fillMaxSize(),
            shape = RectangleShape,
            border = false,
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = TileVeilTop), Color.Black.copy(alpha = TileVeilBottom)),
                    ),
                ),
        )
        Text(
            text = mix.name,
            style = Immersive.Caption.copy(color = Color.White, fontWeight = FontWeight.SemiBold),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 8.dp)
                .padding(bottom = 9.dp),
        )
    }
}

/**
 * Cards a size up from Home's, at a fixed width so a tablet shows more of them rather than the same
 * few blown up.
 */
@Composable
private fun FeatureCarousel(
    title: String,
    mixes: List<HomeItem.Playlist>,
    onOpen: (HomeItem.Playlist) -> Unit,
) {
    Column(Modifier.padding(bottom = 26.dp)) {
        SectionHeader(title = title)
        ImmersiveShelfRow {
            items(mixes, key = { it.id.ifBlank { it.name } }) { mix ->
                FeatureCard(
                    mix = mix,
                    onClick = { onOpen(mix) },
                    modifier = Modifier.width(FeatureCardWidth),
                )
            }
        }
    }
}

/** A mix card with its caption under the artwork, the two caption lines held so a row stands even. */
@Composable
private fun FeatureCard(mix: HomeItem.Playlist, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(FeatureCorner).continuous()
    Column(
        modifier = modifier
            .clip(shape)
            .immersiveThumbnailBorder(shape)
            .background(Immersive.Raised)
            .immersiveClickable(onClick = onClick),
    ) {
        ImmersiveCover(
            url = mix.imageUrl,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            shape = RectangleShape,
            border = false,
        )
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = mix.name,
                style = Immersive.Body.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = mix.subtitle,
                style = Immersive.Caption,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One mood's mixes, drawn with Home's own shelf so the row reads like the feed's rows. */
@Composable
private fun MoodShelf(mood: MoodMixes, onOpen: (HomeItem.Playlist) -> Unit) {
    ImmersiveShelf(title = mood.name) {
        items(mood.items, key = { it.id.ifBlank { it.name } }) { mix ->
            ImmersiveShelfCard(
                title = mix.name,
                subtitle = mix.subtitle,
                imageUrl = mix.imageUrl,
                onClick = { onOpen(mix) },
                modifier = Modifier.width(ImmersiveShelfCardWidth),
            )
        }
    }
}

/** The named mixes' names, lower-case, in the order the tiles show them. */
private val SIGNATURE_MIXES = listOf(
    "discover weekly", "release radar", "on repeat", "repeat rewind", "time capsule", "daylist",
)

/** "Daily Mix 3" → 3. */
private val DAILY_MIX = Regex("""^daily\s+mix\s*(\d+)$""", RegexOption.IGNORE_CASE)

/** "Chill Mix 2" → "Chill", 2. */
private val NUMBERED_MIX = Regex("""^(.+?)\s+mix\s*(\d+)$""", RegexOption.IGNORE_CASE)

/** "Chill Mix" → "Chill". */
private val MOOD_MIX = Regex("""^(.+?)\s+mix$""", RegexOption.IGNORE_CASE)

private val TileSpacing = 12.dp
private val TileCorner = 12.dp
private val WideGridWidth = 600.dp

/** The veil over a station's artwork: light at the top, dark enough at the foot for a white name. */
private const val TileVeilTop = 0.10f
private const val TileVeilBottom = 0.62f

/** One fixed width on every screen; about one and a half Home cards. */
private val FeatureCardWidth = 240.dp
private val FeatureCorner = 14.dp
