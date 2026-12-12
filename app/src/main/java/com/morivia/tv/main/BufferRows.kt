package com.morivia.tv.main

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.morivia.tv.AppGraph
import com.morivia.tv.R
import com.morivia.tv.data.BufferChoices
import com.morivia.tv.design.SettingRow
import com.morivia.tv.design.SettingToggle

private val AHEAD = listOf(BufferChoices.STANDARD_AHEAD, 120, 240, 600)
private val START = listOf(0, 1000, 2500, 5000, 10_000)
private val MEMORY = listOf(0, 64, 128, 256)
private val DISK = listOf(0, 256, 512, 1024, 2048)
private val CONNECTIONS = listOf(1, 2, 3, 4)
private val CHUNKS = listOf(4, 8, 16, 32)

private fun <T> after(values: List<T>, current: T): T = values[(values.indexOf(current) + 1) % values.size]

/** The rows under "Buffers and network" in Settings → Playback. */
@Composable
internal fun BufferRows() {
    val s = AppGraph.settings
    val b = s.buffer
    val d = AppGraph.defaults
    val off = stringResource(R.string.player_off)
    val auto = stringResource(R.string.playback_language_auto)

    @Composable
    fun row(title: Int, value: String, isDefault: Boolean, change: () -> BufferChoices) {
        SettingRow(stringResource(title), subtitle = value, isDefault = isDefault, onClick = { s.changeBuffer(change()) })
    }

    row(
        R.string.buffer_ahead,
        if (b.aheadSeconds < 60) stringResource(R.string.playback_seconds, b.aheadSeconds) else stringResource(R.string.buffer_minutes, b.aheadSeconds / 60),
        b.aheadSeconds == d.buffer.aheadSeconds,
    ) { b.copy(aheadSeconds = after(AHEAD, b.aheadSeconds)) }
    row(R.string.buffer_start, if (b.startMs == 0) auto else stringResource(R.string.buffer_seconds_value, java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }.format(b.startMs / 1000.0)), b.startMs == d.buffer.startMs) {
        b.copy(startMs = after(START, b.startMs))
    }
    row(R.string.buffer_memory, if (b.memoryMb == 0) auto else "${b.memoryMb} MB", b.memoryMb == d.buffer.memoryMb) { b.copy(memoryMb = after(MEMORY, b.memoryMb)) }
    row(R.string.buffer_disk_ahead, if (b.diskMb == 0) off else "${b.diskMb} MB", b.diskMb == d.buffer.diskMb) { b.copy(diskMb = after(DISK, b.diskMb)) }
    row(R.string.buffer_connections, b.connections.toString(), b.connections == d.buffer.connections) { b.copy(connections = after(CONNECTIONS, b.connections)) }
    if (b.connections > 1) row(R.string.buffer_chunk, "${b.chunkMb} MB", b.chunkMb == d.buffer.chunkMb) { b.copy(chunkMb = after(CHUNKS, b.chunkMb)) }
    SettingToggle(stringResource(R.string.playback_tunneling), subtitle = stringResource(R.string.playback_tunneling_sub), default = d.tunneling, checked = s.tunneling, onChange = s::changeTunneling)
    SettingRow(stringResource(R.string.buffer_reset), onClick = { s.changeBuffer(BufferChoices()) })
}
