package com.danielpetty.accessibilitv.guard

import android.media.audiofx.Visualizer
import com.danielpetty.accessibilitv.core.guard.Meter

/**
 * Android's level meter on everything that the TV mixes. It needs permission to record sound, although it cannot hear
 * the room. It gives numbers, and snapshots of a fiftieth of a second.
 */
class AndroidMeter : Meter {
    private var visualizer: Visualizer? = null
    private val reading = Visualizer.MeasurementPeakRms()

    override fun build(): Boolean {
        release()
        val works = orNull("Building the meter") {
            val fresh = Visualizer(WHOLE_MIX)
            visualizer = fresh
            // Most of this is only accepted while it is switched off.
            fresh.enabled = false
            fresh.captureSize = Meter.SNAPSHOT
            // This is only about the snapshots. Android measures the level before it scales anything.
            fresh.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            fresh.measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
            fresh.setEnabled(true) == Visualizer.SUCCESS
        } == true
        if (!works) release()
        return works
    }

    override fun levelDb(): Double? {
        val visualizer = visualizer ?: return null
        return orNull("Reading the meter") {
            if (visualizer.getMeasurementPeakRms(reading) == Visualizer.SUCCESS) reading.mRms / 100.0 else null
        }
    }

    override val peakDb get() = reading.mPeak / 100.0

    override fun snapshot(samples: ByteArray): Double? {
        val visualizer = visualizer ?: return null
        return orNull("Taking a snapshot") {
            // Android gives the sample rate in thousandths of a hertz.
            if (visualizer.getWaveForm(samples) == Visualizer.SUCCESS) visualizer.samplingRate / 1000.0 else null
        }
    }

    override fun release() {
        orNull("Releasing the meter") { visualizer?.release() }
        visualizer = null
    }
}
