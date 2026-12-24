package com.danielpetty.accessibilitv.core.audio

import kotlin.math.log10
import kotlin.math.pow

/** The level reported for digital silence. Low enough to sit under any real signal, and finite so arithmetic stays safe. */
const val SILENCE_DB = -120.0

/** Converts a power (mean square) ratio to decibels, never below [SILENCE_DB]. */
fun powerToDb(power: Double): Double =
    if (power <= 0.0 || power.isNaN()) SILENCE_DB else (10.0 * log10(power)).coerceAtLeast(SILENCE_DB)

/** Converts an amplitude ratio to decibels, never below [SILENCE_DB]. */
fun amplitudeToDb(amplitude: Double): Double = powerToDb(amplitude * amplitude)

fun dbToAmplitude(db: Double): Double = 10.0.pow(db / 20.0)

fun dbToPower(db: Double): Double = 10.0.pow(db / 10.0)
