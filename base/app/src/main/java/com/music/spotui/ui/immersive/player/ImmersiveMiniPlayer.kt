/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/MiniPlayer.kt at a085ac6f.
 * Modified for Revera, 2026-12.
 *
 * Changes: the 56dp capsule (radius 28) with cover, credits, play/pause and next, a swipe along
 * it to change track and a pull up to open the player — the capsule came from that file at
 * edc1e6f, the pull from it at a085ac6f. The dock and the loading/locked states of a shared
 * session are left out; the capsule is the Immersive glass (immersiveGlassSurface: Liquid Glass or
 * frost). The pull is BitChord's: the bar rises under the finger, less and less ([pullLift]), while
 * the player it opens follows the finger itself ([MiniPlayerPull], see PlayerSheetMotion) — this
 * bar used to open the player outright as the finger passed the slop. Both drags stay one
 * detector, decided once as the finger passes the slop, so neither axis's slop can win a gesture
 * that was heading for the other ([PULL_BIAS]).
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.shell.immersiveGlassSurface
import com.music.spotui.ui.navigation.PlayerSheet
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt

private val GLYPH_SLOT = 40.dp
private val GLYPH_SIZE = 32.dp
private val ART_CORNER = 8.dp
private val MINI_HEIGHT = 56.dp

/** How far the capsule is swiped along to change track. */
private val TRACK_SWIPE_THRESHOLD = 84.dp

/**
 * How much more a gesture has to lean upwards than sideways to be a pull rather than a track
 * swipe. A finger that meant to swipe a track drifts up a little; a thumb that meant to pull a
 * track, so they did nothing at all. Steeper than about 34 degrees above level is a pull.
 */
private const val PULL_BIAS = 1.5f

/**
 * The floating capsule over the pages: cover, title and artist, play/pause and next. A tap opens
 * the player ([PlayerSheet.show]), a pull up carries it up with the finger through [pull]; a swipe
 * along it changes track. Nothing is drawn while nothing is playing. Give it the horizontal margin
 * and the room above the tab bar through [modifier]; it fills the width it is given.
 *
 * [pull] is the player's own sheet (see [PlayerSheetMotion]); with none, a pull has nothing to
 * open and is left alone.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ImmersiveMiniPlayer(
    modifier: Modifier = Modifier,
    pull: MiniPlayerPull? = null,
    /**
     * A tap on the bar. The player's own motion where there is one, so a tap can catch a player
     * already on its way down and bring it back up; asking the app to open it again would be no
     * change at all.
     */
    onExpand: () -> Unit = { PlayerSheet.show() },
) {
    val vm: PlayerViewModel = viewModel()
    // A crossfade: the words stay the outgoing song's until half way (see SongBlend).
    val blend = com.music.spotui.ui.components.rememberSongBlend()
    val outgoing = blend?.takeIf { it.outgoingWords }?.song
    val title = outgoing?.title ?: vm.currentSongTitle.value
    if (title.isBlank()) return
    val singer = outgoing?.artist ?: vm.currentSongSinger.value
    val cover = vm.currentSongCoverUri.value
    val playing = vm.currentSongPlayingState.value
    val adPlaying = SongPlayer.adPlaying
    val buffering = SongPlayer.isBuffering
    val shape = RoundedCornerShape(MINI_HEIGHT / 2)
    val capsuleSource = remember { MutableInteractionSource() }
    val swipeScope = rememberCoroutineScope()
    val dragX = remember { Animatable(0f) }
    val nextKickX = remember { Animatable(0f) }
    val nextKickPop = remember { Animatable(1f) }
    val slideOutPx = with(LocalDensity.current) { 120.dp.toPx() }
    val miniPalette = com.music.spotui.ui.look.rememberArtworkColors(cover.takeIf { it.isNotBlank() })
    val primaryGlow by animateColorAsState(
        targetValue = (miniPalette.colors.firstOrNull() ?: Color.Transparent).copy(alpha = if (cover.isNotBlank()) 0.34f else 0f),
        animationSpec = tween(700),
        label = "miniPrimaryGlow",
    )
    val secondaryGlow by animateColorAsState(
        targetValue = (miniPalette.colors.getOrNull(1) ?: miniPalette.colors.firstOrNull() ?: Color.Transparent).copy(alpha = if (cover.isNotBlank()) 0.20f else 0f),
        animationSpec = tween(700),
        label = "miniSecondaryGlow",
    )
    val miniTint by animateColorAsState(
        targetValue = playerTintOf(miniPalette),
        animationSpec = tween(700),
        label = "miniTint",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(MINI_HEIGHT)
            .onGloballyPositioned { PlayerSheet.miniTop = it.boundsInWindow().top }
            .miniPlayerGestures(dragX, swipeScope, pull)
            .immersiveGlassSurface(shape, interactionSource = capsuleSource)
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(primaryGlow, secondaryGlow)))
            .clickable(interactionSource = capsuleSource, indication = null) { onExpand() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    val dx = dragX.value
                    translationX = dx
                    alpha = (1f - (abs(dx) / 140.dp.toPx()).coerceIn(0f, 0.7f))
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(ART_CORNER)).background(Color.Black.copy(alpha = 0.18f))) {
                GlideImage(
                    model = cover.takeIf { it.isNotBlank() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    loading = placeholder(R.drawable.placeholder),
                    failure = placeholder(R.drawable.placeholder),
                    modifier = Modifier.size(40.dp),
                )
                com.music.spotui.ui.components.SongBlendCover(blend, Modifier.size(40.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).graphicsLayer { alpha = blend?.wordsAlpha() ?: 1f }) {
                Text(
                    text = if (adPlaying) stringResource(R.string.immersive_player_ad) else title,
                    style = Immersive.BodyStrong.copy(fontSize = 15.sp, lineHeight = 19.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.titleMarquee(iterations = 1),
                )
                if (!adPlaying) {
                    Text(
                        text = singer,
                        style = Immersive.Subhead.copy(lineHeight = 16.sp),
                        color = miniTint.copy(alpha = 0.80f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.titleMarquee(iterations = 1),
                    )
                }
            }
        }
        // The spinner and the button hand over in a short fade, not in one frame.
        com.music.spotui.ui.components.LoadedFade(buffering) { loading ->
        if (loading) {
            Box(Modifier.size(GLYPH_SLOT), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Immersive.Text, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            }
        } else {
            val playSource = remember { MutableInteractionSource() }
            val playPressed by playSource.collectIsPressedAsState()
            val playScale by animateFloatAsState(
                targetValue = if (playPressed) 0.85f else 1f,
                animationSpec = spring(dampingRatio = 0.60f, stiffness = 700f),
                label = "miniPlayScale",
            )
            Box(
                Modifier.size(GLYPH_SLOT).clickable(interactionSource = playSource, indication = null) {
                    Haptics.click()
                    if (playing) SongPlayer.pause() else SongPlayer.play()
                    vm.updateSongState(cover, vm.currentSongTitle.value, vm.currentSongSinger.value, !playing, vm.currentSongId.value, vm.currentSongIndex.value, vm.currentSongAlbum.value)
                },
                contentAlignment = Alignment.Center,
            ) {
                com.music.spotui.ui.components.GlyphSwap(playing) { on ->
                    Icon(
                        imageVector = if (on) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(if (on) R.string.immersive_player_pause else R.string.immersive_player_play),
                        tint = Immersive.Text,
                        modifier = Modifier.size(GLYPH_SIZE).graphicsLayer {
                            scaleX = playScale
                            scaleY = playScale
                        },
                    )
                }
            }
        }
        }
        val nextSource = remember { MutableInteractionSource() }
        val nextPressed by nextSource.collectIsPressedAsState()
        val nextPressScale by animateFloatAsState(
            targetValue = if (nextPressed) 0.85f else 1f,
            animationSpec = spring(dampingRatio = 0.60f, stiffness = 700f),
            label = "miniNextScale",
        )
        Box(
            Modifier.size(GLYPH_SLOT).clickable(interactionSource = nextSource, indication = null) {
                Haptics.click()
                swipeScope.launch {
                    launch {
                        nextKickPop.snapTo(1f)
                        nextKickPop.animateTo(1.10f, tween(80, easing = FastOutSlowInEasing))
                        nextKickPop.animateTo(1f, spring(dampingRatio = 0.56f, stiffness = 520f))
                    }
                    nextKickX.snapTo(0f)
                    nextKickX.animateTo(6.5f, tween(85, easing = FastOutSlowInEasing))
                    nextKickX.animateTo(0f, spring(dampingRatio = 0.52f, stiffness = 540f))
                }
                animateMiniTrackStep(-1, dragX, slideOutPx, swipeScope)
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipNext,
                contentDescription = stringResource(R.string.immersive_player_next),
                tint = Immersive.Text,
                modifier = Modifier.size(GLYPH_SIZE).graphicsLayer {
                    val s = nextPressScale * nextKickPop.value
                    translationX = nextKickX.value.dp.toPx()
                    scaleX = s
                    scaleY = s
                },
            )
        }
    }
}

private fun animateMiniTrackStep(
    dir: Int,
    dragX: Animatable<Float, *>,
    slideOut: Float,
    scope: CoroutineScope,
) {
    if (dir < 0) SongPlayer.swipeNext() else SongPlayer.swipePrevious()
    scope.launch {
        dragX.animateTo(dir * slideOut, tween(durationMillis = 155, easing = FastOutSlowInEasing))
        dragX.snapTo(-dir * slideOut * 0.6f)
        dragX.animateTo(0f, spring(dampingRatio = 0.80f, stiffness = 480f))
    }
}


/**
 * Pulling the mini player up into the full player, the way the full player is pulled back down
 * into it: the player follows the finger the whole way, and on release carries on to whichever end
 * the gesture meant — open for a flick upwards or for most of the way up, closed for anything less.
 *
 * Implemented by the host, which owns the player's sheet (see [PlayerSheetMotion]).
 */
interface MiniPlayerPull {
    /** The finger moved this far, in pixels — negative is upwards. */
    fun drag(delta: Float)

    /** The finger lifted, moving this fast in pixels a second. */
    fun release(velocity: Float)
}

/**
 * The finger distance over which the bar's own rise slows to about half its starting rate. It is
 * the player that follows the finger; the bar gives a little and then less, so the pull visibly
 * takes hold of something before the player has come up over it.
 */
private val PULL_LIFT_EASE = 72.dp

/** The bar's rise per pixel of finger as a pull starts. */
private const val PULL_LIFT_RATE = 0.5f

/**
 * How far the bar rises for [pulled] pixels of finger: [PULL_LIFT_RATE] of the finger to begin
 * with, slowing the further it goes — a rubber band with no end to it, so the bar keeps creeping
 * up for as long as the finger does rather than meeting a ceiling. Its rate is RATE / sqrt(1 +
 * pulled / ease).
 */
private fun pullLift(pulled: Float, ease: Float): Float =
    if (pulled <= 0f || ease <= 0f) {
        0f
    } else {
        PULL_LIFT_RATE * 2f * ease * (sqrt(1f + pulled / ease) - 1f)
    }

/**
 * A swipe along the capsule changes track (past [TRACK_SWIPE_THRESHOLD]); a pull up into the player
 * through [pull], following the finger. A tap is left to the capsule's own click.
 *
 * One detector for both axes, so a gesture is decided once, by the way it is heading as it passes
 * the touch slop: two detectors raced each other to their own axis's slop and a pull was asked
 * second. Under a pull the bar itself rises with it, less and less ([pullLift]), so this goes where
 * the bar's own transforms start: the finger is read outside that lift, so a rising bar doesn't
 * take distance off the finger it is following.
 */
@Composable
private fun Modifier.miniPlayerGestures(
    dragX: Animatable<Float, *>,
    scope: CoroutineScope,
    pull: MiniPlayerPull?,
): Modifier {
    // Playback state updates can recompose the bar while a finger is down. Keep the gesture's
    // coroutine alive through those updates while still dispatching to the latest pull.
    val currentPull by rememberUpdatedState(pull)
    // Read at draw only, in the layer below: a pull moves the bar without recomposing it.
    val lift = remember { mutableFloatStateOf(0f) }
    val settle = remember { arrayOfNulls<Job>(1) }
    return pointerInput(Unit) {
        val threshold = TRACK_SWIPE_THRESHOLD.toPx()
        val maxFree = 56.dp.toPx()
        val slideOut = 120.dp.toPx()
        val liftEase = PULL_LIFT_EASE.toPx()
        val maxVelocity = viewConfiguration.maximumFlingVelocity
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pointer = down.id
            // Up to the slop: which way this is heading, or nothing at all.
            var start: PointerInputChange? = null
            var vertical = false
            while (start == null) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == pointer }
                    ?: return@awaitEachGesture
                // Lifted inside the slop is a tap, and the tap is the clickable's.
                if (!change.pressed || change.isConsumed) return@awaitEachGesture
                val moved = change.position - down.position
                if (moved.getDistance() < viewConfiguration.touchSlop) continue
                vertical = moved.y < 0f && abs(moved.x) < -moved.y * PULL_BIAS
                // Downwards has nothing to do on the bar, and nor has a pull with no player to
                // pull: left as they always were, a drag that ends inside the bar still counts as
                // its tap.
                if (!vertical && abs(moved.x) < abs(moved.y)) return@awaitEachGesture
                if (vertical && currentPull == null) return@awaitEachGesture
                change.consume()
                start = change
            }
            val slopped = start

            if (!vertical) {
                var dragged = slopped.position.x - down.position.x
                var armedDir = 0
                fun applyDrag(raw: Float) {
                    val damped = if (abs(raw) <= maxFree) raw else sign(raw) * (maxFree + (abs(raw) - maxFree) * 0.32f)
                    scope.launch { dragX.snapTo(damped) }
                }
                applyDrag(dragged)
                // Read before consuming: a consumed change reports no movement.
                val finished = drag(pointer) { change ->
                    dragged += change.positionChange().x
                    change.consume()
                    applyDrag(dragged)
                    val nowDir = when {
                        dragged <= -threshold -> -1
                        dragged >= threshold -> 1
                        else -> 0
                    }
                    if (nowDir != armedDir) {
                        armedDir = nowDir
                        Haptics.tick()
                    }
                }
                if (!finished) {
                    scope.launch { dragX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)) }
                    return@awaitEachGesture
                }
                val dir = when {
                    dragged <= -threshold -> -1
                    dragged >= threshold -> 1
                    else -> 0
                }
                if (dir == 0) {
                    scope.launch { dragX.animateTo(0f, spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)) }
                } else {
                    animateMiniTrackStep(dir, dragX, slideOut, scope)
                }
                return@awaitEachGesture
            }

            val target = currentPull ?: return@awaitEachGesture
            settle[0]?.cancel()
            val tracker = VelocityTracker()
            tracker.addPointerInputChange(down)
            tracker.addPointerInputChange(slopped)
            // The player gets all of it from the touch down, slop included, so it starts out level
            // with the finger. The bar starts from here, from nothing: lifted by the slop as well,
            // it jumped a few pixels in one frame before it began to follow.
            target.drag(slopped.position.y - down.position.y)
            var pulled = 0f
            val finished = drag(pointer) { change ->
                val delta = change.positionChange().y
                change.consume()
                tracker.addPointerInputChange(change)
                pulled -= delta
                target.drag(delta)
                lift.floatValue = pullLift(pulled, liftEase)
            }
            target.release(
                if (finished) tracker.calculateVelocity().y.coerceIn(-maxVelocity, maxVelocity) else 0f,
            )
            // Let go, the bar springs home: under the player on its way up, or in full view if the
            // pull fell short and the player went back.
            val from = lift.floatValue
            settle[0] = scope.launch {
                animate(
                    initialValue = from,
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
                ) { value, _ -> lift.floatValue = value }
            }
        }
    }.graphicsLayer { translationY = -lift.floatValue }
}
