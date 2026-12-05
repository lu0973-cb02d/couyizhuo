package com.kc.board.ui

import com.kc.board.shared.table.TableGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundSlotsTest {
    private val eps = 1e-4f

    @Test fun everyGameHasItsOwnSlot() {
        val slots = TableGame.entries.map(::slotForGame)
        assertEquals(TableGame.entries.size, slots.toSet().size)
        TableGame.entries.forEach { assertEquals(it, slotForGame(it).game) }
        assertEquals(slots, gameSlots)
    }

    @Test fun legacyKeysAndNamesAreStable() {
        assertEquals("image.BOARD", ImageSlot.BOARD.key)
        assertEquals("image.PAGE", ImageSlot.PAGE.key)
        assertEquals("image.AVATAR", ImageSlot.AVATAR.key)
        assertEquals("通用背景", ImageSlot.BOARD.title)
        assertEquals(listOf("五子棋", "中国象棋", "飞行棋", "21点", "炸金花", "斗地主", "德州扑克"), gameSlots.map { it.title })
        assertEquals("aspect.BLACKJACK", ImageSlot.BLACKJACK.aspectKey)
    }

    @Test fun ownImageWinsThenGeneralThenNothing() {
        assertEquals(ImageSlot.GOMOKU, resolveBackgroundSlot(ImageSlot.GOMOKU) { true })
        assertEquals(ImageSlot.BOARD, resolveBackgroundSlot(ImageSlot.HOLDEM) { it == ImageSlot.BOARD })
        assertNull(resolveBackgroundSlot(ImageSlot.HOLDEM) { it == ImageSlot.GOMOKU })
        assertNull(resolveBackgroundSlot(ImageSlot.LUDO) { false })
    }

    @Test fun pageAndGeneralDoNotFallBack() {
        assertNull(resolveBackgroundSlot(ImageSlot.PAGE) { it == ImageSlot.BOARD })
        assertNull(resolveBackgroundSlot(ImageSlot.BOARD) { it == ImageSlot.GOMOKU })
    }

    @Test fun fixedAspects() {
        assertEquals(1f, slotAspect(ImageSlot.GOMOKU, null, 1080, 2400), eps)
        assertEquals(1f, slotAspect(ImageSlot.LUDO, 2f, 1080, 2400), eps)
        assertEquals(XIANGQI_RATIO, slotAspect(ImageSlot.XIANGQI, null, 1080, 2400), eps)
        assertEquals(1f, slotAspect(ImageSlot.BOARD, null, 1080, 2400), eps)
        assertEquals(1f, slotAspect(ImageSlot.AVATAR, null, 1080, 2400), eps)
    }

    @Test fun pageFollowsWindow() {
        assertEquals(.5f, slotAspect(ImageSlot.PAGE, null, 1000, 2000), eps)
        assertEquals(5f, slotAspect(ImageSlot.PAGE, null, 10000, 100), eps)
        assertEquals(.2f, slotAspect(ImageSlot.PAGE, null, 100, 10000), eps)
    }

    @Test fun feltPrefersStoredThenEstimate() {
        assertEquals(1.25f, slotAspect(ImageSlot.BLACKJACK, 1.25f, 1080, 2400), eps)
        val estimate = estimateFeltAspect(1080, 2400)
        assertEquals(estimate, slotAspect(ImageSlot.HOLDEM, null, 1080, 2400), eps)
        assertEquals(estimate, slotAspect(ImageSlot.DOUDIZHU, Float.NaN, 1080, 2400), eps)
        assertEquals(estimate, slotAspect(ImageSlot.ZHAJINHUA, 0f, 1080, 2400), eps)
        assertEquals(estimate, slotAspect(ImageSlot.ZHAJINHUA, 99f, 1080, 2400), eps)
    }

    @Test fun estimateIsSaneForPhonesAndTablets() {
        assertTrue(estimateFeltAspect(1080, 2400) in .6f..1f)
        assertTrue(estimateFeltAspect(2400, 1080) > 1.5f)
        assertEquals(2.4f, estimateFeltAspect(4000, 500), eps)
        assertEquals(.5f, estimateFeltAspect(100, 5000), eps)
        assertTrue(estimateFeltAspect(0, 0).isFinite())
    }

    @Test fun storedAspectValidation() {
        assertNull(validStoredAspect(null))
        assertNull(validStoredAspect(Float.POSITIVE_INFINITY))
        assertNull(validStoredAspect(.1f))
        assertEquals(.8f, validStoredAspect(.8f)!!, eps)
    }

    @Test fun feltSlotsAreExactlyTheDealGames() {
        assertEquals(setOf(ImageSlot.BLACKJACK, ImageSlot.ZHAJINHUA, ImageSlot.DOUDIZHU, ImageSlot.HOLDEM),
            ImageSlot.entries.filter { it.isFelt }.toSet())
    }

    @Test fun defaultOpacityPerSlot() {
        assertEquals(1f, defaultOpacity(ImageSlot.AVATAR), eps)
        assertEquals(.24f, defaultOpacity(ImageSlot.BOARD), eps)
        assertEquals(.22f, defaultOpacity(ImageSlot.PAGE), eps)
        assertEquals(.24f, defaultOpacity(ImageSlot.XIANGQI), eps)
        assertEquals(.30f, defaultOpacity(ImageSlot.HOLDEM), eps)
    }

    @Test fun previewNeverTallerThanLimit() {
        assertEquals(240f, previewWidth(2f, 240f, 300f), eps)
        assertEquals(150f, previewWidth(.5f, 240f, 300f), eps)
        assertTrue(previewWidth(.2f, 240f, 300f) / .2f <= 300f + .01f)
    }

    @Test fun feltRatioOnlyGrowsTaller() {
        assertTrue(shouldStoreFeltAspect(null, 1.2f))
        assertTrue(shouldStoreFeltAspect(1.2f, .92f))
        assertFalse(shouldStoreFeltAspect(.92f, 1.4f)) // betting panel open or landscape: keep the tall shape
        assertFalse(shouldStoreFeltAspect(.92f, .915f))
    }

    @Test fun staleFilesOfOneSlotOnly() {
        val keep = "0123abcd-0123-4567-89ab-0123456789ab"
        val old = "ffffeeee-0123-4567-89ab-0123456789ab"
        val names = listOf("doudizhu-$keep.jpg", "doudizhu-$keep-source.jpg", "doudizhu-$old.jpg", "doudizhu-$old-source.jpg",
            "holdem-$old.jpg", "board.jpg", "doudizhu.jpg", "doudizhu-$old.jpg.tmp")
        assertEquals(listOf("doudizhu-$old.jpg", "doudizhu-$old-source.jpg"), staleAssetNames(names, ImageSlot.DOUDIZHU, keep))
        assertEquals(listOf("holdem-$old.jpg"), staleAssetNames(names, ImageSlot.HOLDEM, null))
    }
}
