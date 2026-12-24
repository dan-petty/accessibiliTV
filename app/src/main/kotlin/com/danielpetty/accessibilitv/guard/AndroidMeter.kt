package com.danielpetty.accessibilitv.guard

import android.media.audiofx.Visualizer
import com.danielpetty.accessibilitv.core.guard.Meter

/**
 * Android's level meter on everything that the TV mixes. It needs permission to record sound, although it cannot hear
 * the room and gives only numbers.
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
            fresh.captureSize = CAPTURE_SIZE
            fresh.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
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

    override fun release() {
        orNull("Releasing the meter") { visualizer?.release() }
        visualizer = null
    }

    private companion object {
        const val CAPTURE_SIZE = 1024
    }
}
