package com.nimrod.mirrorkiosk

/**
 * Parts of the camera's view that do not count (owner, Dec 2: no pets, and a way to leave out things that move but are not people).
 * Pure, so it is unit-tested. Presence (its 16 x 12 grid) and swipes (their 32 x 24 grid) both use it; only which squares are
 * compared changes, so it is still numbers only.
 *
 * Two things, each its own setting, both off until the owner sets them (GET /presence/tune):
 *
 * - Margins ([Zone]): a strip along the floor, the top, the left or the right of the upright picture is left out, as a share of the
 *   picture (0 to [MAX] per cent each). The floor strip is where a pet near the mirror moves; a side or the top is for a television,
 *   a curtain, a fan, a window or a doorway. Left and right are the picture's own, which in a mirror are the person's own too.
 *
 * - "Only notice something tall" ([arrives]): the camera sits at the top of the mirror, about head height, so a standing person's
 *   head is near the same line of the picture however far away they are, and never lower than when they stand right at the mirror;
 *   a pet is well below that line until it is several metres away. With the head line gesture setup measured ("pose_head_pm"),
 *   presence turns ON only when the movement reaches up to that line, or is big enough to be someone close up. Once someone is
 *   there, any movement inside the margins keeps it on (hands at chest height are below the line, and must not let the screen dim
 *   on a person who is still standing there). So a pet cannot wake the mirror, though it can keep it awake after someone leaves.
 *   It may miss a small child, or someone who comes in sitting or crouching: that is the trade, and why it is its own switch.
 */
object PresenceZone {
    /** The most of the picture one margin may take, in per cent (two opposite ones still leave a tenth). */
    const val MAX = 45

    /** How far below the measured head line (thousandths of the picture's height) movement may reach and still count as tall. */
    const val TALL_SLACK = 60

    /** A look that changes this share of the counted squares is someone close up, whatever its height. */
    const val BIG = 0.12

    /** The margins, per cent of the upright picture: [floor] from the bottom, [top] from the top, [left] and [right] from the sides. */
    data class Zone(val floor: Int = 0, val top: Int = 0, val left: Int = 0, val right: Int = 0) {
        val any: Boolean get() = floor > 0 || top > 0 || left > 0 || right > 0
        fun valid(): Boolean = listOf(floor, top, left, right).all { it in 0..MAX }
    }

    /** Where each square of a [gw] x [gh] camera grid sits up and down the upright picture: 0 (top) to 1000 (floor), by its centre. */
    fun heights(gw: Int, gh: Int, rot: Int): IntArray = IntArray(gw * gh) { i ->
        SwipeLogic.vertical(centre(i % gw, gw), centre(i / gw, gh), rot)
    }

    /** Which squares of a [gw] x [gh] camera grid count (true), for a camera turned [rot]: those whose centre is inside the margins. */
    fun mask(zone: Zone, gw: Int, gh: Int, rot: Int): BooleanArray = BooleanArray(gw * gh) { i ->
        val cx = centre(i % gw, gw); val cy = centre(i / gw, gh)
        val across = SwipeLogic.sideways(cx, cy, rot); val up = SwipeLogic.vertical(cx, cy, rot)
        up >= zone.top * 10 && up <= 1000 - zone.floor * 10 && across >= zone.left * 10 && across <= 1000 - zone.right * 10
    }

    private fun centre(square: Int, of: Int) = (square * 2 + 1) * 1000 / (2 * of)

    /**
     * May this movement turn presence ON under "only notice something tall"? [highest] is the height (0 top .. 1000 floor) of the
     * highest changed square that counts, [share] how much of the counted picture changed, [headLine] the head line gesture setup
     * measured (0 or less = never measured: the rule cannot be used, so everything passes).
     */
    fun arrives(highest: Int, share: Double, headLine: Int): Boolean =
        headLine <= 0 || share >= BIG || (highest in 0..(headLine + TALL_SLACK))
}
