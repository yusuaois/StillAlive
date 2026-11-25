package com.yusuaois.stillalive

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.ui.home.packedRows
import com.yusuaois.stillalive.ui.home.packedSpans
import org.junit.Test

/** The dashboard grid leaves no row half empty. */
class GridPackingTest {

    @Test
    fun `a half card between full cards takes the full width`() {
        assertThat(packedSpans(listOf(2, 1, 2))).containsExactly(2, 2, 2).inOrder()
    }

    @Test
    fun `two half cards share a row`() {
        assertThat(packedSpans(listOf(2, 1, 1, 2))).containsExactly(2, 1, 1, 2).inOrder()
    }

    @Test
    fun `an odd half card at the end takes the full width`() {
        assertThat(packedSpans(listOf(1, 1, 1))).containsExactly(1, 1, 2).inOrder()
        assertThat(packedSpans(listOf(1))).containsExactly(2)
    }

    @Test
    fun `three half cards before a full one - the third is stretched`() {
        assertThat(packedSpans(listOf(1, 1, 1, 2, 1, 1))).containsExactly(1, 1, 2, 2, 1, 1).inOrder()
    }

    @Test
    fun `nothing to lay out`() {
        assertThat(packedSpans(emptyList())).isEmpty()
        assertThat(packedRows(emptyList())).isEmpty()
    }

    @Test
    fun `rows hold one full card or two half cards`() {
        assertThat(packedRows(listOf(2, 1, 1, 1, 2, 1))).containsExactly(listOf(0), listOf(1, 2), listOf(3), listOf(4), listOf(5)).inOrder()
    }
}
