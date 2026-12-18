package com.skydrum.auto

data class DrumEvent(
    val timeSec: Double,
    val pads: List<Int>,
    val marker: Int = -1
)

data class SongData(
    val name: String,
    val bpm: Double?,
    val events: List<DrumEvent>,
    val totalDurationSec: Double,
    val noteCount: Int,
    val skippedCount: Int
)

data class PadPoint(
    val tapX: Float,
    val tapY: Float,
    val paramX: Int,
    val paramY: Int
)

enum class MapMode(val label: String) {
    STRICT("strict"),
    MODULO("modulo"),
    COMPRESS("compress");

    companion object {
        fun fromIndex(idx: Int): MapMode = values().getOrElse(idx) { STRICT }
    }
}

object DrumPresets {
    const val PADS = 8
    const val STEPS = 16

    data class Preset(val name: String, val bpm: Int, val hits: Map<Int, List<Int>>)

    val ALL = listOf(
        Preset(
            name = "Pop / Rock (110 BPM)",
            bpm = 110,
            hits = mapOf(
                0 to listOf(0, 6, 8, 10),
                1 to listOf(0, 2, 4, 6, 8, 10, 12, 14),
                4 to listOf(4, 12)
            )
        ),
        Preset(
            name = "Lo-fi / Chill (85 BPM)",
            bpm = 85,
            hits = mapOf(
                0 to listOf(0, 7, 10),
                2 to listOf(0, 2, 4, 6, 8, 10, 12, 14, 15),
                4 to listOf(4, 12)
            )
        ),
        Preset(
            name = "Upbeat / Fill (130 BPM)",
            bpm = 130,
            hits = mapOf(
                0 to listOf(0, 4, 8, 12),
                4 to listOf(2, 6, 10, 14),
                5 to listOf(13, 14),
                6 to listOf(14, 15),
                7 to listOf(15)
            )
        ),
        Preset(
            name = "Festival Groove (105 BPM)",
            bpm = 105,
            hits = mapOf(
                0 to listOf(0, 3, 6, 8, 11),
                1 to listOf(2, 10),
                4 to listOf(4, 12, 14),
                5 to listOf(13, 15)
            )
        )
    )

    const val DEFAULT_TEXT_SHEET =
        "# 1-8 là số Pad | [15] hoặc 1+5 đánh cùng lúc | . - _ nghỉ | | chia ô\n" +
        "1 . 2 . 5 . 2 . | 1 . 2 1 5 . 2 .\n" +
        "1 . 2 . 5 . [26] . | 1 1 5 5 [18] . . .\n"
}