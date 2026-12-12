package com.morivia.tv.data

import kotlin.math.sqrt

/**
 * Lines a subtitle file up with the video. The video gives a reference in steps of [STEP_MS]: how
 * much speech was heard there, or whether the video's own subtitle showed words. The file's cues are
 * slid over it, and the shift where the two follow each other best is the answer.
 */
object SubtitleSync {
    const val STEP_MS = 100L
    private const val FURTHEST_MS = 90_000L

    /** [delayMs] is how much later the file's cues should show; [match] runs from 0 to 1. */
    data class Result(val delayMs: Long, val match: Float, val certain: Boolean)

    /** The times, in milliseconds, between which a file has words on screen. SubRip, WebVTT and ASS. */
    fun cueTimes(file: String): List<LongRange> {
        val out = ArrayList<LongRange>()
        for (line in file.lineSequence()) {
            val arrow = line.indexOf("-->")
            if (arrow > 0) {
                val from = time(line.substring(0, arrow).trim()) ?: continue
                val to = time(line.substring(arrow + 3).trim().substringBefore(' ')) ?: continue
                if (to > from) out.add(from..to)
            } else if (line.startsWith("Dialogue:")) {
                val parts = line.removePrefix("Dialogue:").split(',', limit = 4)
                if (parts.size < 3) continue
                val from = time(parts[1].trim()) ?: continue
                val to = time(parts[2].trim()) ?: continue
                if (to > from) out.add(from..to)
            }
        }
        return out.sortedBy { it.first }
    }

    /** Each line of a file with the moment it comes on, without styling marks. For picking one by eye. */
    fun cueLines(file: String): List<Pair<Long, String>> {
        // Android wants the closing brace escaped too.
        val marks = Regex("<[^>]*>|\\{[^}]*\\}")
        fun clean(text: String) = text.replace(marks, "").trim()
        val out = ArrayList<Pair<Long, String>>()
        var from: Long? = null
        val words = ArrayList<String>()
        fun close() {
            val start = from
            if (start != null && words.isNotEmpty()) out.add(start to words.joinToString(" "))
            from = null
            words.clear()
        }
        for (raw in file.lineSequence()) {
            val line = raw.trim()
            val arrow = line.indexOf("-->")
            when {
                arrow > 0 -> {
                    close()
                    from = time(line.substring(0, arrow).trim())
                }
                line.startsWith("Dialogue:") -> {
                    val parts = line.removePrefix("Dialogue:").split(',', limit = 10)
                    if (parts.size < 10) continue
                    val start = time(parts[1].trim()) ?: continue
                    val text = clean(parts[9].replace("\\N", " "))
                    if (text.isNotEmpty()) out.add(start to text)
                }
                line.isEmpty() -> close()
                from != null -> clean(line).takeIf { it.isNotEmpty() }?.let(words::add)
            }
        }
        close()
        return out.sortedBy { it.first }
    }

    /** "01:02:03,450", "02:03.450" or "1:02:03.45". */
    private fun time(text: String): Long? {
        val parts = text.replace(',', '.').split(':')
        if (parts.size !in 2..3) return null
        val seconds = parts.last().toDoubleOrNull() ?: return null
        var total = 0L
        for (part in parts.dropLast(1)) total = total * 60 + (part.toLongOrNull() ?: return null)
        return total * 60_000 + Math.round(seconds * 1000)
    }

    /** [reference] maps a step of the video (time / [STEP_MS]) to a value from 0 to 1. */
    fun match(reference: Map<Long, Float>, cues: List<LongRange>): Result? {
        if (reference.size < 100 || cues.isEmpty()) return null
        val steps = reference.keys.toLongArray().also { it.sort() }
        val values = FloatArray(steps.size) { reference.getValue(steps[it]) }
        val mean = values.average().toFloat()
        var spread = 0.0
        for (v in values) spread += (v - mean) * (v - mean).toDouble()
        if (spread < 1e-3) return null

        // The file as steps with and without words.
        val last = (cues.maxOf { it.last } / STEP_MS).toInt() + 1
        val shown = BooleanArray(last + 1)
        for (cue in cues) for (i in (cue.first / STEP_MS).toInt() until (cue.last / STEP_MS).toInt()) if (i in shown.indices) shown[i] = true

        val reach = (FURTHEST_MS / STEP_MS).toInt()
        val scores = FloatArray(reach * 2 + 1)
        for (shift in -reach..reach) {
            var both = 0.0
            var covered = 0
            var sum = 0.0
            for (i in steps.indices) {
                val at = steps[i] - shift
                if (at >= 0 && at < shown.size && shown[at.toInt()]) {
                    covered++
                    sum += values[i] - mean
                }
            }
            val share = covered.toDouble() / steps.size
            val other = steps.size * share * (1 - share)
            both = if (other < 1e-6) 0.0 else sum / sqrt(spread * other)
            scores[shift + reach] = both.toFloat()
        }
        var best = 0
        for (i in scores.indices) if (scores[i] > scores[best]) best = i
        // Certain when the best shift stands clearly above every shift that is not its neighbour.
        var next = -1f
        for (i in scores.indices) if (kotlin.math.abs(i - best) > 20 && scores[i] > next) next = scores[i]
        val top = scores[best]
        return Result((best - reach) * STEP_MS, top.coerceIn(0f, 1f), top >= 0.2f && top >= next * 1.15f + 0.02f)
    }
}
