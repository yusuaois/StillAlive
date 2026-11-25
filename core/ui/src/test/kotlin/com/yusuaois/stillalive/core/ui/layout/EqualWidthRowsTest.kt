package com.yusuaois.stillalive.core.ui.layout

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Tests [rowLayout]: equal cells per row and never a single item on the last row. */
class EqualWidthRowsTest {

    @Test
    fun `four short buttons share one row`() {
        assertThat(rowLayout(count = 4, widest = 200, width = 1000, gap = 20, maxPerRow = 4)).isEqualTo(RowLayout(4, 235))
    }

    @Test
    fun `four buttons of which three fit - two rows of two, not three and one`() {
        assertThat(rowLayout(count = 4, widest = 300, width = 1000, gap = 20, maxPerRow = 4).perRow).isEqualTo(2)
    }

    @Test
    fun `three buttons of which two fit - one per row, never two and a lonely one`() {
        assertThat(rowLayout(count = 3, widest = 400, width = 1000, gap = 20, maxPerRow = 4)).isEqualTo(RowLayout(1, 1000))
    }

    @Test
    fun `five buttons of which four fit - three and two`() {
        assertThat(rowLayout(count = 5, widest = 200, width = 1000, gap = 20, maxPerRow = 4).perRow).isEqualTo(3)
    }

    @Test
    fun `seven of which three fit - not three, three and one`() {
        val per = rowLayout(count = 7, widest = 300, width = 1000, gap = 8, maxPerRow = 7).perRow
        assertThat(7 % per).isNotEqualTo(1)
    }

    @Test
    fun `seven weekdays in one row when they fit, else four and three`() {
        assertThat(rowLayout(count = 7, widest = 100, width = 1000, gap = 8, maxPerRow = 7).perRow).isEqualTo(7)
        assertThat(rowLayout(count = 7, widest = 150, width = 1000, gap = 8, maxPerRow = 7).perRow).isEqualTo(4)
    }

    @Test
    fun `a button wider than the row gets the whole row`() {
        assertThat(rowLayout(count = 2, widest = 2000, width = 1000, gap = 8, maxPerRow = 4)).isEqualTo(RowLayout(1, 1000))
    }
}
