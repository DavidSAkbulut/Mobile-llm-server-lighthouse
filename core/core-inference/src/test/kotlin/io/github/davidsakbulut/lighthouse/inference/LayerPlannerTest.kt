package io.github.davidsakbulut.lighthouse.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayerPlannerTest {
    private val big = Lender("D", "127.0.0.1:1001", 3_000)
    private val mid = Lender("B", "127.0.0.1:1002", 2_800)
    private val small = Lender("C", "127.0.0.1:1003", 1_200)

    private fun mbOn(split: LayerSplit, endpoint: String, modelMb: Long) =
        split.shares[split.endpoints.indexOf(endpoint)] * modelMb

    @Test
    fun a_model_that_fits_here_is_not_split() {
        assertNull(LayerPlanner.plan(1_900, localFreeMb = 6_000, lenders = listOf(big, mid)))
    }

    @Test
    fun big_phones_are_used_first_and_a_small_one_only_when_needed() {
        // 1.9 GB model, 2 GB free here: one big phone is enough.
        val split = assertNotNull(LayerPlanner.plan(1_900, localFreeMb = 2_000, lenders = listOf(small, big, mid)))
        assertEquals(listOf(big.endpoint), split.endpoints)

        // 5.8 GB model: every phone is needed, the small one too.
        val all = assertNotNull(LayerPlanner.plan(5_800, localFreeMb = 2_000, lenders = listOf(small, big, mid)))
        assertEquals(3, all.endpoints.size)
    }

    @Test
    fun no_phone_gets_more_than_its_room_and_the_roomiest_is_last() {
        val modelMb = 5_800L
        val split = assertNotNull(LayerPlanner.plan(modelMb, localFreeMb = 2_000, lenders = listOf(big, small, mid)))
        listOf(big, mid, small).forEach { lender ->
            assertTrue(mbOn(split, lender.endpoint, modelMb) <= LayerPlanner.budgetMb(lender.freeMb), "${lender.name} overfilled")
        }
        assertEquals(big.endpoint, split.endpoints.last()) // it also takes the output layer
        assertEquals(small.endpoint, split.endpoints.first())
        // The 4 GB phone's share stays small: 1.2 GB free leaves 500 MB of room.
        assertTrue(mbOn(split, small.endpoint, modelMb) < 500)
    }

    @Test
    fun a_phone_with_too_little_room_is_left_out() {
        val tiny = Lender("tiny", "127.0.0.1:1004", 800)
        val split = assertNotNull(LayerPlanner.plan(4_000, localFreeMb = 2_000, lenders = listOf(tiny, big, mid)))
        assertTrue(tiny.endpoint !in split.endpoints)
    }

    @Test
    fun a_model_too_large_for_all_phones_is_not_split() {
        assertNull(LayerPlanner.plan(9_000, localFreeMb = 2_000, lenders = listOf(big, mid, small)))
    }

    @Test
    fun measuring_splits_even_a_model_that_fits() {
        val split = assertNotNull(LayerPlanner.plan(1_900, localFreeMb = 6_000, lenders = listOf(mid, big), force = true))
        assertEquals(listOf(big.endpoint), split.endpoints)
    }

    @Test
    fun a_split_checks_its_shares() {
        assertFailsWith<IllegalArgumentException> { LayerSplit(listOf("127.0.0.1:1"), listOf(0.6f, 0.2f)) }
        assertFailsWith<IllegalArgumentException> { LayerSplit(listOf("127.0.0.1:1", "127.0.0.1:2"), listOf(0.7f, 0.5f)) }
        assertFailsWith<IllegalArgumentException> { LayerSplit(listOf("10.0.0.2:1"), listOf(0.5f)) }
    }
}
