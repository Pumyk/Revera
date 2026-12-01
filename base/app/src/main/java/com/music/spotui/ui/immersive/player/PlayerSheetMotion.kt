/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/player/PlayerSheetMotion.kt at a085ac6f.
 * Modified for Revera, 2026-12.
 *
 * Changes: BitChord's Material 3 sheet is not here to be moved. Its player is a modal bottom sheet
 * whose own offset is read back ([SheetState.requireOffset]) and whose content is then held down by
 * the difference, so the app can carry it between open and closed without M3's curve; Revera's
 * player is a full-window overlay that the app already places itself, so the offset this class
 * settles on is the one the overlay draws with ([position]) and there is no content offset to add
 * ([contentOffsetPx] is gone). The sheet field, the sheet's velocity sampling off its offset (kept,
 * off [position]) and [MiniPlayerPull] are the same. The sheet's dialog window is gone with it, so
 * [attachWindow] and the window animation and touch-through juggling around it are dropped: Revera's
 * player is drawn in the activity's own window, over the page, and its box is translated, so the
 * page beneath takes its own touches and nothing has to be let through. [onSheetGone] is kept, as
 * [onGone], for the overlay leaving composition. A downward drag on the open player reaches this
 * class here (BitChord leaves that to M3's own sheet drag), so [drag] starts one from where the
 * player stands; everything else about the pull — the held offset, the flick, the finger's speed
 * carried into the spring — is BitChord's.
 */
package com.music.spotui.ui.immersive.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * The spring every open and close runs on: critically damped, so it never
 * bounces, with about 0.45s of response — the way Apple Music's player sheet
 * moves. Unlike a timed ease it has no fast end: it leaves briskly and then
 * spends most of its time settling, slower and slower, into place, which is
 * where the eye is following the artwork home.
 */
private const val SLIDE_STIFFNESS = 195f

/** Close enough to stop, in pixels — rather than a spring's whole long tail. */
private const val SLIDE_SETTLED_PX = 0.5f

/** How old the sheet's last movement can be and still count as its speed. */
private const val SHEET_VELOCITY_FRESH_MS = 80f

/** How long a sheet waits to be laid out before an open starts regardless. */
private const val LAYOUT_WAIT_MS = 300L

/** How fast a release has to be, in pixels a second, to be a flick. */
internal val PLAYER_PULL_FLING_VELOCITY = 400.dp

/**
 * Where the player stands while the app moves it, rather than the player itself.
 *
 * The player only knows how to be open or closed; there is no way to tell it
 * where to stand. That covers neither the pull up from the mini player, which
 * has to follow the finger, nor an open and close slow enough to watch the
 * artwork travel. So [held] says where the player really is — how far below
 * fully open, in pixels — and the overlay that draws it translates itself by
 * [position] while the player is composed at all ([shown]).
 *
 * Opened with [open] from a tap, pulled with [drag] / [release], closed with
 * [close] — which the overlay routes every other close through too, for a back
 * press, a page opened from the player, or the handle's tap.
 */
@Stable
class PlayerSheetMotion(
    private val scope: CoroutineScope,
    /**
     * The app's own "the player is up", written as this motion takes it up and puts it down —
     * which is what everything else reads, and what asks this motion to open and close in the
     * first place. Written at the ends, not on the way: the player stays the app's open player for
     * the whole of its slide home, so a tap can still catch it on the way down.
     */
    private val setShown: (Boolean) -> Unit = {},
    /** "Reduce motion": the same moves, snapped — a drag still follows the finger. */
    private val reduceMotion: () -> Boolean = { false },
) : MiniPlayerPull {
    /** NaN while the player stands where the app put it: fully open. */
    var held by mutableFloatStateOf(Float.NaN)
        private set

    /** Whether the app, not the player, is placing the player. */
    val holding: Boolean get() = !held.isNaN()

    /**
     * Whether the player is in composition: true from the first frame of an
     * open — held down, below the window — until the end of a close.
     */
    var shown by mutableStateOf(false)
        private set

    /** Set by the overlay once the player has been laid out at all. */
    var laidOut by mutableStateOf(false)

    /**
     * Whether the player has been placed below the window and its rise has
     * begun. Until then it is not drawn at all: a frame of it at rest in the
     * middle of the screen, before [travel] is known, is the jump at the start.
     */
    var primed by mutableStateOf(false)
        private set

    /**
     * The window, for its height before the player has ever been measured.
     * Held rather than its height read off it: read in composition, that
     * height subscribed the app's whole root to window resizes.
     */
    var windowInfo: WindowInfo? = null

    /** How far the player travels from fully open to gone, in pixels. Set by the overlay. */
    var travel by mutableFloatStateOf(0f)

    /** How fast a release has to be, in pixels a second, to be a flick. */
    var flingVelocity = 0f

    /**
     * Whether the player is at rest where an open left it, for the page and the
     * player's own glass, which pause their work while it is moving.
     */
    val settled: State<Boolean> get() = settledState

    private val settledState = mutableStateOf(false)

    private var settle: Job? = null

    /**
     * Whether the player is already on its way down. A second close — back
     * pressed twice, say — restarted the slide from a standstill where it
     * stood, a visible stall halfway home.
     */
    private var closing = false

    // When the current pull started and how far the finger has taken it — for
    // a flick whose own release speed came through as nothing: a short, fast
    // swipe can lift with no speed on its last event at all.
    private var pullStartNanos = 0L
    private var pullStartAt = 0f

    // How fast the player itself was moving, for a close asked for while it is
    // still settling (a back press on the way down): a close from rest hung for
    // a moment before it got going.
    private var sampleAt = Float.NaN
    private var sampleNanos = 0L
    private var sampleVelocity = 0f

    private fun travel(): Float =
        travel.takeIf { it > 0f } ?: (windowInfo?.containerSize?.height ?: 0).toFloat()

    /** How far below fully open the player is: what the overlay draws with. */
    fun position(): Float {
        // Read every frame the player moves, so its speed comes for the price
        // of a subtraction.
        val at = if (holding) held else 0f
        sample(at)
        val travel = travel()
        return if (travel > 0f) at.coerceIn(0f, travel) else at
    }

    private fun sample(at: Float) {
        // Once a frame, not once a read: several reads of an unchanged value
        // would average its speed away.
        if (at == sampleAt) return
        val now = System.nanoTime()
        if (!sampleAt.isNaN()) {
            val seconds = (now - sampleNanos) / 1e9f
            if (seconds > 0f) {
                val instant = (at - sampleAt) / seconds
                sampleVelocity = sampleVelocity * 0.4f + instant * 0.6f
            }
        }
        sampleAt = at
        sampleNanos = now
    }

    /** The player's speed, if it was still moving a moment ago. */
    private fun recentVelocity(): Float =
        if ((System.nanoTime() - sampleNanos) / 1e6f < SHEET_VELOCITY_FRESH_MS) sampleVelocity else 0f

    /** A tap on the mini player. */
    fun open() {
        if (shown) {
            // Tapped while still on its way down: back up from where it is.
            if (closing && holding) {
                settle?.cancel()
                closing = false
                val from = held
                settle = scope.launch {
                    slide(from = from, to = 0f)
                    held = Float.NaN
                    settledState.value = true
                }
            }
            return
        }
        settle?.cancel()
        closing = false
        settledState.value = false
        val travelPx = travel()
        held = travelPx
        // Raised already open: [held] is what slides it up.
        setVisible(true)
        settle = scope.launch {
            // The player takes a frame or two to exist. Started before then,
            // the first stretch of the slide would happen to nothing.
            withTimeoutOrNull(LAYOUT_WAIT_MS) { snapshotFlow { laidOut }.first { it } }
            // Laid out after the open began, the window's height is the travel
            // the player really has — the one it was placed at may have been 0.
            val from = held.takeIf { it > 0f } ?: travel()
            held = from
            primed = true
            slide(from = from, to = 0f)
            held = Float.NaN
            settledState.value = true
        }
    }

    /** From the overlay: whatever asked for it to go, this is how it goes. */
    fun close() {
        if (!shown || closing) return
        closing = true
        settledState.value = false
        settle?.cancel()
        val from = position()
        val velocity = if (holding) 0f else recentVelocity()
        held = from
        settle = scope.launch {
            slide(from = from, to = travel(), velocity = velocity.coerceAtLeast(0f))
            gone()
        }
    }

    override fun drag(delta: Float) {
        if (!holding) {
            // Upwards starts one, and only from a closed player: a downward
            // drag on the bar has nothing to pull. Downwards on the open
            // player is the player itself being dragged back down, and starts
            // one from where it stands.
            if (shown) {
                if (delta <= 0f) return
            } else {
                if (delta >= 0f) return
                primed = true
            }
            settle?.cancel()
            closing = false
            held = if (shown) 0f else travel()
            pullStartAt = held
            pullStartNanos = System.nanoTime()
            setVisible(true)
        }
        settle?.cancel()
        held = (held + delta).coerceIn(0f, travel())
    }

    override fun release(velocity: Float) {
        if (!holding) return
        val travelPx = travel()
        // The finger's speed as it lifted, or across the whole pull if that
        // was faster — see [pullStartNanos].
        val seconds = (System.nanoTime() - pullStartNanos) / 1e9f
        val average = if (seconds > 0f) (held - pullStartAt) / seconds else 0f
        val speed = if (abs(average) > abs(velocity)) average else velocity
        val flick = abs(speed) >= flingVelocity
        // A flick decides on its own, either way; otherwise it is where the
        // finger left it.
        val open = if (flick) speed < 0f else held < travelPx / 2f
        if (!open) {
            closing = true
            settledState.value = false
        } else if (closing) {
            // Caught by the mini player on its way down and pulled back up.
            closing = false
            settledState.value = false
        }
        val from = held
        settle = scope.launch {
            // The finger's own speed goes into the spring, so the player
            // carries on as it was moving and then settles — a flick fast,
            // a slow pull gently.
            slide(from = from, to = if (open) 0f else travelPx, velocity = speed)
            if (open) {
                held = Float.NaN
                settledState.value = true
            } else {
                gone()
            }
        }
    }

    /** From the overlay, once the player has left composition. */
    fun onGone() {
        closing = false
        sampleAt = Float.NaN
        sampleVelocity = 0f
        settle?.cancel()
        held = Float.NaN
        laidOut = false
        primed = false
        settledState.value = false
    }

    /** Down and out: the player is gone, and the next open starts from nothing. */
    private fun gone() {
        closing = false
        held = Float.NaN
        laidOut = false
        primed = false
        sampleAt = Float.NaN
        sampleVelocity = 0f
        settledState.value = false
        setVisible(false)
    }

    /** [shown], and the app's copy of it with it. */
    private fun setVisible(up: Boolean) {
        shown = up
        setShown(up)
    }

    private suspend fun slide(from: Float, to: Float, velocity: Float = 0f) {
        val travelPx = travel()
        animate(
            initialValue = from,
            targetValue = to,
            initialVelocity = velocity,
            animationSpec = if (reduceMotion()) {
                snap<Float>()
            } else {
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = SLIDE_STIFFNESS,
                    visibilityThreshold = SLIDE_SETTLED_PX,
                )
            },
        ) { value, _ ->
            // Critically damped never bounces from rest, but thrown hard
            // enough at its target it can pass it once: never past open or
            // past the bar.
            held = value.coerceIn(0f, travelPx)
        }
    }
}
