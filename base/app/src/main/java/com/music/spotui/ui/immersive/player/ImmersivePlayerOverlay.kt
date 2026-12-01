/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/player/PlayerSheetMotion.kt at a085ac6f.
 * Modified for Revera, 2026-12.
 *
 * Changes: this is the overlay the motion moves, not the motion. BitChord's player is a modal
 * bottom sheet raised already open and held down by the app; Revera's is a full-window box that
 * the app draws over the pages and translates itself, so the offset [PlayerSheetMotion] settles on
 * is read straight off it here ([PlayerSheetMotion.position]) and every close — a back press, a
 * page opened from the player, the handle's tap — is routed through it, which is what keeps the
 * player in composition until its slide is done. M3's sheet, its dialog window, the scrim drawn
 * under it and the artwork docking into the mini player are left out. Myspoti's own: the keyboard's
 * focus handed back by the page under the player, the window's click sound silenced, and the glass
 * sheets opened from the player sampling the player rather than the page beneath.
 */
package com.music.spotui.ui.immersive.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.immersive.shell.LocalImmersiveBackdrop
import com.music.spotui.ui.immersive.shell.LocalImmersiveFrostPage
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LocalBackdropSourceAlpha
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.layerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.rememberLayerBackdrop
import com.music.spotui.ui.navigation.LocalPageSettled
import com.music.spotui.ui.navigation.PlayerSheet
import kotlinx.coroutines.flow.drop

private val PlayerCardShape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/**
 * The Immersive look's player over the pages, a drop-in for [com.music.spotui.ui.navigation.PlayerOverlay]:
 * driven by [PlayerSheet] (`open`, `show()`, `close()`), it rises on the spring [motion] settles it on,
 * follows a pull down and closes with the finger's speed, closes on the back button and on any
 * navigation, and is pulled up from the mini player by the same motion (see [MiniPlayerPull]).
 * A podcast episode gets [ImmersivePodcastPlayer].
 *
 * [motion] is owned above both this and the mini player — the bar pulls the player up before it is
 * in composition, so it cannot be this composable's own.
 */
@Composable
fun ImmersivePlayerOverlay(navController: NavController, motion: PlayerSheetMotion) {
    // Any navigation from the player (album, artist, playlist…) lands on that page.
    LaunchedEffect(navController) {
        navController.currentBackStackEntryFlow.drop(1).collect { PlayerSheet.close() }
    }
    val open = PlayerSheet.open.value
    // The page under the player gives up the keyboard's focus: a search field kept it, and its
    // cursor handle, drawn by the system in a window of its own, stayed over the player.
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(open) {
        if (open) focusManager.clearFocus(force = true)
    }
    // The window's height, for the travel before the player has been measured — held as the
    // WindowInfo itself so reading it here doesn't subscribe this to window resizes.
    motion.windowInfo = LocalWindowInfo.current
    if (!motion.shown) return
    BackHandler(enabled = open) { PlayerSheet.close() }
    // Compose's clickable asks the view for the system "click" sound on every tap; the Classic player
    // is silent, so the window's sound effects are off while this player is up (haptics are separate).
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        val was = view.isSoundEffectsEnabled
        view.isSoundEffectsEnabled = false
        onDispose { view.isSoundEffectsEnabled = was }
    }
    // Nothing is left over from a player that has left: the next open starts from nothing.
    DisposableEffect(motion) {
        onDispose { motion.onGone() }
    }

    Box(
        Modifier
            .fillMaxSize()
            // The player fills the window, so its height is the whole of its travel: hidden sits
            // that far down.
            .onSizeChanged {
                motion.travel = it.height.toFloat()
                motion.laidOut = true
            }
            .graphicsLayer {
                // Where the player really is, this frame: 0 open, the window's height away gone.
                val y = motion.position()
                translationY = y
                // The player rises as a card with rounded top corners, square once it is home.
                if (y > 0.5f) {
                    clip = true
                    shape = PlayerCardShape
                }
                // Not a frame of it at rest in the middle of the screen before its rise.
                alpha = if (motion.primed) 1f else 0f
            }
            // Nothing under the player may take a touch the player leaves alone.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        // The glass sheets opened from the player (sound quality, devices…) sample the player, not
        // the page under it: the player records itself and stands in for the page recording.
        // Nothing recorded while neither Liquid Glass nor the recorded frost reads it.
        val outerGlass = LocalImmersiveBackdrop.current
        val outerFrost = LocalImmersiveFrostPage.current
        val playerPage = if (outerGlass != null || outerFrost != null) rememberLayerBackdrop() else null
        CompositionLocalProvider(
            LocalPageSettled provides motion.settled,
            // The player's own drags: a pull down from the artwork, the credits, the handle — and
            // the pull up from the mini player, both ends of the same motion.
            LocalPlayerSheetDrag provides motion,
            LocalImmersiveBackdrop provides outerGlass?.let { playerPage },
            LocalImmersiveFrostPage provides outerFrost?.let { playerPage },
            // Hidden until primed, like the player itself: no frame of it at rest in the glass.
            LocalBackdropSourceAlpha provides { if (motion.primed) 1f else 0f },
        ) {
            Box(Modifier.fillMaxSize().then(if (playerPage != null) Modifier.layerBackdrop(playerPage) else Modifier)) {
                // A podcast episode gets the podcast player (15 s skips, speed); everything else the music one.
                if (SongPlayer.isEpisode) {
                    ImmersivePodcastPlayer(navController)
                } else {
                    val bridge = rememberImmersivePlayer(navController)
                    ImmersivePlayer(bridge.state, bridge.actions, navController = navController)
                }
            }
        }
    }
}
