package dev.ahmed.savlino.listen

import kotlin.math.abs

/** Which side of the layout a horizontal move goes toward. Start is the right in Arabic, the left in English. */
enum class SwipeSide { START, END }

/** [dx] is a physical move in pixels (right is positive); [rtl] the layout direction. Null for no move. */
fun swipeSide(dx: Float, rtl: Boolean): SwipeSide? = when {
    dx == 0f -> null
    (dx < 0f) != rtl -> SwipeSide.START
    else -> SwipeSide.END
}

/**
 * The mini player's sideways swipe. Media controls read left to right in every language (Previous on the left, Next on the
 * right), so the swipe does too: toward the left is Next, toward the right Previous, in Arabic as in English. [dx] is the
 * physical move in pixels; null for none.
 */
enum class MiniStep { NEXT, PREVIOUS }

fun miniStep(dx: Float): MiniStep? = when {
    dx < 0f -> MiniStep.NEXT
    dx > 0f -> MiniStep.PREVIOUS
    else -> null
}

/** Numbers from the design's motion table, in dp and dp/s. */
object ListenMotion {
    /** The axis locks after this much movement. */
    const val AXIS_LOCK = 8f
    /** Mini player: a step commits at this share of its width, or a fling this fast. */
    const val STEP_SHARE = .35f
    const val STEP_FLING = 600f
    /** No next or previous: the bar moves only this share of the finger, then springs back. */
    const val EDGE_RESIST = .25f
    /** Mini player: up this far (or this fast) opens the player; down this far (or this fast) closes it. */
    const val OPEN_DISTANCE = 48f
    const val OPEN_FLING = 800f
    const val CLOSE_DISTANCE = 40f
    const val CLOSE_FLING = 700f
    /** Downloads row: one stop, Play next, at this distance; past this share of the width it resists. */
    const val NEXT_STOP = 72f
    const val RESIST_SHARE = .55f
    /** Queue row: removed at this share of its width, or a fling this fast. */
    const val REMOVE_SHARE = .4f
    /** Reorder: auto-scroll inside this band at the list's edges, up to this speed. */
    const val EDGE_BAND = 56f
    const val SCROLL_MAX = 1500f
}

/** Whether a sideways release on the mini player commits a step: far enough, or flung that way fast enough. */
fun stepCommits(offset: Float, velocity: Float, width: Float, flingPx: Float): Boolean =
    abs(offset) >= width * ListenMotion.STEP_SHARE || (abs(velocity) >= flingPx && (velocity > 0f) == (offset > 0f) && offset != 0f)

/** Where a Downloads row sits for a finger [distance] toward start (pixels, ≥ 0): 1:1, then a quarter past [resistFrom]. */
fun rowFollow(distance: Float, resistFrom: Float): Float =
    if (distance <= resistFrom) distance else resistFrom + (distance - resistFrom) * ListenMotion.EDGE_RESIST

/**
 * Reorder drop: the id to insert before (null = the end) for [id] now at [to] in [order]. The engine's move() takes this anchor
 * instead of an index, so a queue that changed meanwhile never moves the wrong file.
 */
fun <T> dropAnchor(order: List<T>, to: Int, id: (T) -> String): String? = order.getOrNull(to + 1)?.let(id)

/** One reorder step for TalkBack (Move up / Move down): the anchor to pass to move(), or no move at the list's edge. */
sealed interface StepMove { data object None : StepMove; data class Before(val anchor: String?) : StepMove }

fun stepMove(ids: List<String>, id: String, up: Boolean): StepMove {
    val from = ids.indexOf(id)
    if (from < 0) return StepMove.None
    return if (up) {
        if (from == 0) StepMove.None else StepMove.Before(ids[from - 1])
    } else {
        if (from == ids.lastIndex) StepMove.None else StepMove.Before(ids.getOrNull(from + 2))
    }
}
