/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/QueuePlaylistPicker.kt at a085ac6f.
 * Modified for Orpheon, 2026-11: the frozen-selection transaction (only an acknowledged
 * result completes, a swipe can never cancel a write in flight) is kept as BitChord wrote
 * it, on Orpheon's own picker sheet (LookSheet, FindInListField, PickRow), its playlist
 * list (EditablePlaylists) and its writes (SpotifySync). BitChord's device-playlist branch
 * has no Orpheon equivalent (SongsModel carries no local file), so every song goes to the
 * account's playlists; one target per tap replaces BitChord's tick list, as in Orpheon's
 * other pickers.
 */
package com.music.spotui.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.api.EditablePlaylist
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Haptics
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch

/**
 * One picker transaction over a frozen queue selection. Submission removes the
 * sheet, not this host: only an acknowledged result calls [onComplete]. The
 * base sheet's asynchronous hide callback must never turn submission into a
 * cancellation while account writes are still in flight.
 *
 * [songs] is read once, at the first composition: the queue moves under the sheet
 * (a track ends, a row is swiped away) and the write must file what the user saw.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueuePlaylistPicker(
    songs: List<SongsModel>,
    title: String,
    onNotice: (String) -> Unit,
    onComplete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selected = remember { songs.toList() }
    // Spotify only takes tracks it knows: a row without a track id cannot be filed.
    val compatible = remember { selected.filter { it.spotifyTrackId.isNotBlank() } }
    val incompatible = selected.size - compatible.size
    var submitted by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    // The last list at once, read again behind it.
    var playlists by remember { mutableStateOf(EditablePlaylists.cachedWithCovers()) }
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    val cancel: () -> Unit = {
        if (!submitted && !finished) {
            finished = true
            onDismiss()
        }
    }
    val complete: (Int, Int, Int) -> Unit = { added, alreadyThere, failed ->
        if (!finished) {
            finished = true
            val base = context.getString(R.string.queue_playlist_added, added, selected.size)
            onNotice(
                if (incompatible == 0 && alreadyThere == 0 && failed == 0) base else context.getString(
                    R.string.queue_playlist_partial, base, incompatible, alreadyThere, failed,
                ),
            )
            if (added > 0) Haptics.confirm()
            onComplete()
        }
    }

    LaunchedEffect(Unit) {
        if (selected.isEmpty()) cancel() else playlists = EditablePlaylists.loadWithCovers()
    }
    // Keep the transaction composed even though the picker is no longer drawn.
    if (submitted || finished || selected.isEmpty()) return

    /** Files the selection in [target], counting songs rather than playlists. */
    fun addTo(target: EditablePlaylist) {
        if (submitted || finished) return
        submitted = true
        if (compatible.isEmpty()) {
            complete(0, 0, 0)
            return
        }
        // A repeated queue row is one entry: Spotify takes each song once per request.
        val distinct = compatible.distinctBy { it.spotifyTrackId }
        scope.launch {
            // What the target holds now, so the notice counts it as already there (BitChord's
            // rule) instead of claiming a duplicate was added.
            val held = runCatching { SpotifySync.playlistTrackIds(context, target.id) }.getOrDefault(emptySet())
            val alreadyThere = distinct.count { it.spotifyTrackId in held }
            SpotifySync.addUrisToPlaylist(context, target.id, distinct.map { "spotify:track:${it.spotifyTrackId}" }) { ok ->
                complete(
                    if (ok) distinct.size - alreadyThere else 0, // added
                    alreadyThere,
                    if (ok) 0 else distinct.size, // failed
                )
            }
        }
    }

    fun create() {
        if (submitted || finished) return
        val name = newName.trim().ifBlank { context.getString(R.string.my_playlist) }
        submitted = true
        creating = false
        newName = ""
        if (compatible.isEmpty()) {
            complete(0, 0, 0)
            return
        }
        val distinct = compatible.distinctBy { it.spotifyTrackId }
        SpotifySync.createPlaylistWithTracks(context, name, distinct.map { it.spotifyTrackId }) { ok ->
            complete(
                if (ok) distinct.size else 0, // added
                0, // alreadyThere
                if (ok) 0 else distinct.size, // failed
            )
        }
    }

    // Filtered in one pass, accent-insensitive (PlaylistFilter, from BitChord).
    val shown = remember(playlists, query) { filterPlaylists(playlists.orEmpty(), query) { it.name } }
    val list = playlists

    LookSheet(
        onDismissRequest = cancel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = tone(0xFF1A1A1A),
    ) {
        Column(modifier = Modifier.navigationBarsPadding().imePadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(20.dp, 4.dp, 20.dp, 12.dp),
            ) {
                Text(
                    title,
                    color = AppText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.lbl_new_playlist),
                    color = AppAccent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { creating = true },
                )
            }
            if (creating) {
                TextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.playlist_name), color = AppMuted) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = tone(0xFF2A2A2A),
                        unfocusedContainerColor = tone(0xFF2A2A2A),
                        focusedTextColor = AppText,
                        unfocusedTextColor = AppText,
                        cursorColor = AppAccent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp, 0.dp, 20.dp, 8.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
                Row(modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp)) {
                    Text(
                        stringResource(R.string.lbl_create),
                        color = AppAccent,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { create() },
                    )
                    Spacer(Modifier.width(24.dp))
                    Text(
                        stringResource(R.string.lbl_cancel),
                        color = AppMuted,
                        fontSize = 14.sp,
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { creating = false; newName = "" },
                    )
                }
            }
            FindInListField(
                query = query,
                onQuery = { query = it },
                hint = stringResource(R.string.add_to_playlist_search_hint),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            when {
                list == null -> Text(
                    stringResource(R.string.loading_playlists),
                    color = AppMuted, fontSize = 14.sp,
                    modifier = Modifier.padding(20.dp, 12.dp),
                )
                shown.isEmpty() -> Text(
                    stringResource(if (list.isEmpty()) R.string.add_to_playlist_empty else R.string.add_to_playlist_no_match, query.trim()),
                    color = AppMuted, fontSize = 14.sp,
                    modifier = Modifier.padding(20.dp, 12.dp),
                )
                else -> LazyColumn(modifier = Modifier.heightIn(max = 420.dp).padding(top = 4.dp)) {
                    items(shown.size) { i ->
                        val pl = shown[i]
                        PickRow(pl) { addTo(pl) }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
