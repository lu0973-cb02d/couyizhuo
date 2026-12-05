package com.kc.board.ui

import com.kc.board.shared.table.TableGame

/*
 * Pure rules for per-game background images. Kept free of Android and Compose so they can be
 * unit-tested on the JVM.
 */

/** Slot holding the image of [game]. */
internal fun slotForGame(game: TableGame): ImageSlot = when (game) {
    TableGame.GOMOKU -> ImageSlot.GOMOKU
    TableGame.XIANGQI -> ImageSlot.XIANGQI
    TableGame.LUDO -> ImageSlot.LUDO
    TableGame.BLACKJACK -> ImageSlot.BLACKJACK
    TableGame.ZHAJINHUA -> ImageSlot.ZHAJINHUA
    TableGame.DOUDIZHU -> ImageSlot.DOUDIZHU
    TableGame.HOLDEM -> ImageSlot.HOLDEM
}

/** Slots shown under “按游戏设置”, in display order. */
internal val gameSlots: List<ImageSlot> get() = TableGame.entries.map(::slotForGame)

/**
 * The slot whose image should actually be drawn: the slot itself when it has an image, a game slot
 * falls back to the shared “通用背景” ([ImageSlot.BOARD]), and null means no background at all.
 */
internal fun resolveBackgroundSlot(slot: ImageSlot, has: (ImageSlot) -> Boolean): ImageSlot? = when {
    has(slot) -> slot
    slot.game != null && has(ImageSlot.BOARD) -> ImageSlot.BOARD
    else -> null
}

/** A stored felt aspect is only trusted when it is a sane, finite ratio. */
internal fun validStoredAspect(raw: Float?): Float? =
    raw?.takeIf { it.isFinite() && it in .3f..4f }

/**
 * Rough felt-interior ratio (width / height) from the window alone, used before a card table has
 * ever been shown. Portrait phones give the felt most of the width and about half the height;
 * landscape windows give it nearly the full width and most of the height.
 */
internal fun estimateFeltAspect(windowWidth: Int, windowHeight: Int): Float {
    val w = windowWidth.coerceAtLeast(1).toFloat()
    val h = windowHeight.coerceAtLeast(1).toFloat()
    val raw = if (h >= w) w * .92f / (h * .56f) else w * .96f / (h * .74f)
    return raw.coerceIn(.5f, 2.4f)
}

/**
 * Crop ratio for [slot]. Card tables use the measured felt ratio when known, else an estimate;
 * the page background follows the window; everything else has a fixed ratio.
 */
internal fun slotAspect(slot: ImageSlot, storedFelt: Float?, windowWidth: Int, windowHeight: Int): Float = when {
    slot == ImageSlot.PAGE -> (windowWidth.toFloat() / windowHeight.coerceAtLeast(1)).coerceIn(.2f, 5f)
    slot.isFelt -> validStoredAspect(storedFelt) ?: estimateFeltAspect(windowWidth, windowHeight)
    else -> slot.aspect
}

/** Default overlay opacity of a freshly chosen image: faint enough that grid lines, river text and card captions stay crisp. */
internal fun defaultOpacity(slot: ImageSlot): Float = when {
    slot == ImageSlot.AVATAR -> 1f
    slot == ImageSlot.PAGE -> .22f
    slot.isFelt -> .30f
    else -> .24f
}

/** Width (in dp units) of a crop/preview box so that it never grows taller than [maxHeight]. */
internal fun previewWidth(aspect: Float, maxWidth: Float, maxHeight: Float): Float =
    minOf(maxWidth, maxHeight * aspect)

/**
 * The cloth shrinks while a betting panel is open and is flatter in landscape; the cropper should
 * offer its tallest everyday shape, so a stored ratio is only ever replaced by a taller one.
 */
internal fun shouldStoreFeltAspect(old: Float?, measured: Float): Boolean = old == null || measured < old - .01f
