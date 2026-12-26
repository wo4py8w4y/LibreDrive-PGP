package org.libredrive.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.libredrive.app.domain.util.Formatters

class FormattersTest {

    @Test
    fun formatBytes_scalesAcrossUnits() {
        assertEquals("0 B", Formatters.formatBytes(0))
        assertEquals("512 B", Formatters.formatBytes(512))
        assertEquals("1.00 KB", Formatters.formatBytes(1024))
        assertEquals("1.50 MB", Formatters.formatBytes(1_572_864))
        assertEquals("10.0 GB", Formatters.formatBytes(10L * 1024 * 1024 * 1024))
        assertEquals("1.00 TB", Formatters.formatBytes(1024L * 1024 * 1024 * 1024))
        assertEquals("0 B", Formatters.formatBytes(-50))
    }

    @Test
    fun formatSpeedAndDurationAndEta() {
        assertEquals("2.00 MB/s", Formatters.formatSpeed(2L * 1024 * 1024))
        assertEquals("00:00", Formatters.formatDuration(0))
        assertEquals("05:09", Formatters.formatDuration(309))
        assertEquals("1:01:05", Formatters.formatDuration(3665))
        assertEquals(0L, Formatters.estimateEtaSeconds(0, 100))
        assertNull(Formatters.estimateEtaSeconds(1000, 0))
        assertEquals(4L, Formatters.estimateEtaSeconds(350, 100))
    }

    @Test
    fun formatPercentAndRelativeTime() {
        assertEquals("0%", Formatters.formatPercent(0f))
        assertEquals("0.4%", Formatters.formatPercent(0.4f))
        assertEquals("42%", Formatters.formatPercent(42.2f))
        assertEquals("100%", Formatters.formatPercent(120f))
        assertEquals("Just now", Formatters.formatRelativeTime(10_000L, 12_000L))
        assertEquals("2m ago", Formatters.formatRelativeTime(0L + 1000L, 121_000L))
        assertEquals("Never", Formatters.formatRelativeTime(0L, 100_000L))
    }
}
