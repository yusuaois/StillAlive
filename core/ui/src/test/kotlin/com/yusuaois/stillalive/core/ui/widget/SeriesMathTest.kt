package com.yusuaois.stillalive.core.ui.widget

import com.google.common.truth.Truth.assertThat
import com.yusuaois.stillalive.core.model.query.BucketValue
import org.junit.Test

class SeriesMathTest {

    @Test
    fun `the moving average trails over the window and counts empty buckets as zero`() {
        val avg = SeriesMath.movingAverage(listOf(4.0, null, 8.0, 12.0, 0.0), 3)
        assertThat(avg).containsExactly(4.0, 2.0, 4.0, 20.0 / 3, 20.0 / 3).inOrder()
        assertThat(SeriesMath.movingAverage(emptyList(), 4)).isEmpty()
    }

    @Test
    fun `the average leaves out the running bucket and buckets without data`() {
        val days = listOf(BucketValue(0, 10, 100.0), BucketValue(10, 20, null), BucketValue(20, 30, 300.0), BucketValue(30, 40, 5.0))
        assertThat(SeriesMath.completeMean(days, now = 35)).isEqualTo(200.0)
        assertThat(SeriesMath.completeMean(days, now = 40)).isEqualTo(135.0)
        assertThat(SeriesMath.completeMean(days.take(1), now = 5)).isNull()
    }

    @Test
    fun `event times map to fractional bucket positions`() {
        val buckets = listOf(BucketValue(0, 100, 1.0), BucketValue(100, 200, 2.0))
        assertThat(SeriesMath.position(150, buckets)).isEqualTo(1.5f)
        assertThat(SeriesMath.position(0, buckets)).isEqualTo(0f)
        assertThat(SeriesMath.position(200, buckets)).isNull()
    }
}
