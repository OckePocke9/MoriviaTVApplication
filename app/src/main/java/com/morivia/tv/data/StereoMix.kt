package com.morivia.tv.data

import kotlin.math.pow

/** How much of each speaker of a surround track goes to the left and right of a stereo pair. */
object StereoMix {
    /** The setting that leaves the subwoofer channel out. */
    const val LFE_OFF = -100

    private const val SURROUND = 0.707f

    private fun gain(db: Int): Float = if (db <= LFE_OFF) 0f else 10f.pow(db / 20f)

    /**
     * Row by input channel, left then right, in Android's order: front left, front right, centre,
     * subwoofer, then the surrounds. Unless [keepVolume], the result is scaled so it cannot clip.
     */
    fun coefficients(channels: Int, centerDb: Int, lfeDb: Int, keepVolume: Boolean): FloatArray {
        val center = gain(centerDb)
        val lfe = gain(lfeDb)
        val left = 1f to 0f
        val right = 0f to 1f
        val middle = center to center
        val bass = lfe to lfe
        val sideLeft = SURROUND to 0f
        val sideRight = 0f to SURROUND
        val back = SURROUND * SURROUND to SURROUND * SURROUND
        val rows = when (channels) {
            3 -> listOf(left, right, middle)
            4 -> listOf(left, right, sideLeft, sideRight)
            5 -> listOf(left, right, middle, sideLeft, sideRight)
            6 -> listOf(left, right, middle, bass, sideLeft, sideRight)
            7 -> listOf(left, right, middle, bass, sideLeft, sideRight, back)
            8 -> listOf(left, right, middle, bass, sideLeft, sideRight, sideLeft, sideRight)
            else -> error("Unsupported channel count $channels")
        }
        val loudest = maxOf(rows.sumOf { it.first.toDouble() }, rows.sumOf { it.second.toDouble() }).toFloat()
        val scale = if (keepVolume || loudest <= 1f) 1f else 1f / loudest
        return FloatArray(channels * 2) { i -> rows[i / 2].let { if (i % 2 == 0) it.first else it.second } * scale }
    }
}
