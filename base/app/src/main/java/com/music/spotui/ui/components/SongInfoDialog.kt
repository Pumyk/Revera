/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/SongInfoDialog.kt at a085ac6f.
 * Modified for Orpheon, 2026-11: the card, its measured body, scroll fade and retry are
 * BitChord's; the rows are filled from Orpheon's catalogue (catalog.track / catalog.album)
 * and its credits endpoint instead of BitChord's SongInfoRepository, and the hairline rule
 * and action row follow BitChord's UpdateAvailableDialog.kt, in Orpheon's own colours.
 * Spotify publishes no play/like/comment counts, so those three rows are not carried over.
 */
package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppDestructive
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

/** BitChord's UIAlertController metrics. */
private val InfoWidth = 270.dp
private val InfoCorner = 14.dp
private val InfoActionHeight = 44.dp

/** What the dialog shows: the track's catalogue facts, as Spotify publishes them. */
private data class SongInfo(
    val album: String? = null,
    val releaseDate: String? = null,
    val label: String? = null,
    val credits: List<Pair<String, String>> = emptyList(),
    val failed: Boolean = false,
)

/**
 * Orpheon's stand-in for BitChord's SongInfoRepository: the track and its album from the
 * catalogue, the credits from the extras endpoint. Each read that fails marks the dialog as
 * failed, which offers the retry row (the rows already known are still shown).
 */
private object SongInfoSource {
    suspend fun load(song: SongsModel): SongInfo {
        val trackUri = "spotify:track:${song.spotifyTrackId}"
        var failed = false
        val track = runCatching { MyspotiRuntime.api.catalog.track(trackUri) }
            .onFailure { failed = true }.getOrNull()
        val albumUri = track?.album?.uri
            ?: song.albumId.takeIf { it.isNotBlank() }?.let { "spotify:album:$it" }
        val album = albumUri?.let {
            runCatching { MyspotiRuntime.api.catalog.album(it) }
                .onFailure { failed = true }.getOrNull()
        }
        val credits = runCatching { MyspotiRuntime.api.extras.credits(trackUri) }
            .onFailure { failed = true }.getOrNull()
        return SongInfo(
            album = album?.name ?: song.album.takeIf { it.isNotBlank() },
            releaseDate = album?.releaseDate,
            label = album?.label,
            credits = credits?.roles.orEmpty()
                .map { role -> role.role to role.artists.joinToString(", ") { it.name } }
                .filter { it.first.isNotBlank() && it.second.isNotBlank() },
            failed = failed,
        )
    }
}

// Body height adapts to the standard rows (measured), so it fits any phone/font like before.

/**
 * Drawn as a UIAlertController-style card — centred title, hairline rules, full-width
 * actions — rather than a Material [androidx.compose.material3.AlertDialog], so it reads as
 * one of the app's own alerts.
 *
 * Kept in a window [Dialog] because it opens from the song actions menu, which can sit
 * inside the player's own window; an in-tree overlay would be drawn underneath it.
 */
@Composable
internal fun SongInfoDialog(song: SongsModel, onDismiss: () -> Unit) {
    var retry by remember(song.spotifyTrackId) { mutableIntStateOf(0) }
    val info by produceState<SongInfo?>(null, song.spotifyTrackId, retry) {
        value = null
        value = SongInfoSource.load(song)
    }
    val creditsScroll = rememberScrollState()
    val card = tone(0xFF282828)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .width(InfoWidth)
                .clip(RoundedCornerShape(InfoCorner))
                .background(card),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 19.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.song_info),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.W600,
                    color = AppText,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = song.title,
                    modifier = Modifier.padding(top = 4.dp),
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    color = AppText,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (song.singer.isNotBlank()) {
                    Text(
                        text = song.singer,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        color = AppMuted,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            InfoRule()
            SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
                val rowsHeight = subcompose("rows") { SongInfoStandardRows(info, song) }
                    .first().measure(constraints).height
                val body = subcompose("content") {
                    Box(Modifier.fillMaxWidth().height(rowsHeight.toDp())) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(creditsScroll)
                                .drawWithContent {
                                    drawContent()
                                    if (creditsScroll.canScrollForward) {
                                        drawRect(
                                            Brush.verticalGradient(
                                                0f to Color.Transparent,
                                                1f to card,
                                                startY = size.height - 28.dp.toPx(),
                                                endY = size.height,
                                            )
                                        )
                                    }
                                },
                        ) {
                            SongInfoStandardRows(info, song)
                            info?.credits?.takeIf { it.isNotEmpty() }?.forEach { credit ->
                                InfoRule(Modifier.padding(start = 16.dp))
                                SongInfoCreditRow(role = credit.first, names = credit.second)
                            }
                            if (info?.failed == true) {
                                Text(
                                    text = stringResource(R.string.song_info_error),
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                                    fontSize = 12.sp,
                                    lineHeight = 15.sp,
                                    color = AppDestructive,
                                )
                            }
                        }
                        if (creditsScroll.canScrollForward) {
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = AppMuted.copy(alpha = 0.6f),
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 2.dp).size(16.dp),
                            )
                        }
                    }
                }.first().measure(Constraints.fixed(constraints.maxWidth, rowsHeight))
                layout(constraints.maxWidth, rowsHeight) { body.place(0, 0) }
            }

            InfoRule()
            if (info?.failed == true) {
                InfoAction(label = stringResource(R.string.song_info_retry), emphasised = false, onClick = { retry++ })
                InfoRule()
            }
            InfoAction(label = stringResource(R.string.done), emphasised = true, onClick = onDismiss)
        }
    }
}

@Composable
private fun SongInfoStandardRows(info: SongInfo?, song: SongsModel) {
    val unavailable = stringResource(R.string.song_info_unavailable)
    val rows = listOf(
        R.string.song_info_album to (info?.album ?: song.album),
        R.string.song_info_release_date to info?.releaseDate,
        R.string.song_info_label to info?.label,
    )
    Column {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) InfoRule(Modifier.padding(start = 16.dp))
            SongInfoRow(
                label = stringResource(label),
                value = value ?: unavailable.takeIf { info != null },
            )
        }
    }
}

/** Label on the left, value on the right; a small spinner stands in for the value while it loads. */
@Composable
private fun SongInfoRow(label: String, value: String?) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = InfoActionHeight)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            color = AppMuted,
        )
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (value == null) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = AppMuted,
                    strokeWidth = 1.75.dp,
                )
            } else {
                Text(
                    text = value,
                    fontSize = 15.sp,
                    color = AppText,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

@Composable
private fun SongInfoCreditRow(role: String, names: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            text = role,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            color = AppMuted,
        )
        Text(
            text = names,
            modifier = Modifier.padding(top = 2.dp),
            fontSize = 15.sp,
            color = AppText,
        )
    }
}

/** Hairline separator (BitChord's AlertRule): a 1 dp divider reads as a bar at this scale. */
@Composable
private fun InfoRule(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(0.5.dp)
            .background(AppText.copy(alpha = 0.14f)),
    )
}

/**
 * Full-bleed action row (BitChord's AlertAction): tinted rather than filled, so the two read
 * as equals in weight and only the font tells the default action apart.
 */
@Composable
private fun InfoAction(label: String, emphasised: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(InfoActionHeight)
            // iOS washes the whole row instead of drawing a ripple inside it.
            .background(if (pressed) AppText.copy(alpha = 0.09f) else Color.Transparent)
            .clickable(
                indication = null,
                interactionSource = interactionSource,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 17.sp,
            fontWeight = if (emphasised) FontWeight.W600 else FontWeight.W400,
            color = AppAccent,
        )
    }
}
