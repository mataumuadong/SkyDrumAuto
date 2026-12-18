package com.skydrum.auto

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlin.math.abs

object SheetParser {

    private val TOKEN_REGEX = Regex("""\[[^\]]+\]|[1-8](?:\+[1-8])+|[1-8]|[.\-_]""")
    private val TRAILING_DIGIT_REGEX = Regex("""(\d+)$""")
    private val PAD_DIGIT_REGEX = Regex("""[1-8]""")

    fun parseSequencer(grid: Array<BooleanArray>, bpm: Double): SongData {
        if (bpm <= 0.0) throw IllegalArgumentException("BPM phải lớn hơn 0.")
        val stepSec = (60.0 / bpm) / 4.0 // 1 ô = nốt móc kép 1/16
        val events = ArrayList<DrumEvent>(DrumPresets.STEPS)
        var anyHit = false
        var noteCount = 0

        for (col in 0 until DrumPresets.STEPS) {
            val pads = ArrayList<Int>()
            for (row in 0 until DrumPresets.PADS) {
                if (grid[row][col]) {
                    pads.add(row)
                    noteCount++
                }
            }
            if (pads.isNotEmpty()) anyHit = true
            events.add(DrumEvent(col * stepSec, pads, col))
        }

        if (!anyHit) {
            throw IllegalArgumentException("Lưới nhịp trống đang rỗng. Hãy chọn ít nhất 1 ô.")
        }

        return SongData(
            name = "Lưới nhịp 8×16",
            bpm = bpm,
            events = events,
            totalDurationSec = DrumPresets.STEPS * stepSec,
            noteCount = noteCount,
            skippedCount = 0
        )
    }

    fun parseText(rawText: String, bpm: Double, subdivision: Int): SongData {
        if (bpm <= 0.0) throw IllegalArgumentException("BPM phải lớn hơn 0.")
        val cleaned = rawText.lineSequence()
            .filter { !it.trim().startsWith("#") }
            .joinToString("\n") { it.replace("|", " ") }

        val tokens = TOKEN_REGEX.findAll(cleaned).map { it.value }.toList()
        if (tokens.isEmpty()) {
            throw IllegalArgumentException("Không tìm thấy nốt hợp lệ trong ô Sheet Text.")
        }

        val stepSec = (60.0 / bpm) * (4.0 / subdivision.toDouble())
        val events = ArrayList<DrumEvent>()
        var noteCount = 0

        tokens.forEachIndexed { idx, tok ->
            if (tok != "." && tok != "-" && tok != "_") {
                val pads = PAD_DIGIT_REGEX.findAll(tok)
                    .map { it.value.toInt() - 1 }
                    .distinct()
                    .sorted()
                    .toList()
                if (pads.isNotEmpty()) {
                    events.add(DrumEvent(idx * stepSec, pads, idx))
                    noteCount += pads.size
                }
            }
        }

        if (events.isEmpty()) {
            throw IllegalArgumentException("Sheet chỉ có dấu nghỉ, không có nốt trống nào để đánh.")
        }

        return SongData(
            name = "Sheet Text",
            bpm = bpm,
            events = events,
            totalDurationSec = tokens.size * stepSec,
            noteCount = noteCount,
            skippedCount = 0
        )
    }

    fun decodeBytes(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }
        }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    fun parseSkyJson(jsonText: String, mapMode: MapMode): SongData {
        val trimmed = jsonText.trim()
        val songObj: JSONObject = when {
            trimmed.startsWith("[") -> {
                val arr = JSONArray(trimmed)
                if (arr.length() == 0) throw IllegalArgumentException("File JSON rỗng.")
                arr.getJSONObject(0)
            }
            trimmed.startsWith("{") -> JSONObject(trimmed)
            else -> throw IllegalArgumentException("Cấu trúc file không đúng định dạng JSON.")
        }

        if (songObj.optBoolean("isEncrypted", false)) {
            throw IllegalArgumentException(
                "File JSON này đang bị mã hóa (isEncrypted: true). Hãy dùng bản chưa mã hóa."
            )
        }

        val notesArr = songObj.optJSONArray("songNotes") ?: songObj.optJSONArray("notes")
            ?: throw IllegalArgumentException("Không tìm thấy trường 'songNotes' trong file JSON.")

        if (notesArr.length() == 0) {
            throw IllegalArgumentException("Danh sách nốt trong file JSON trống.")
        }

        val parsed = ArrayList<Pair<Double, Int>>()
        var skipped = 0

        for (i in 0 until notesArr.length()) {
            val item = notesArr.optJSONObject(i) ?: continue
            val tSec = item.optDouble("time", 0.0) / 1000.0
            if (tSec.isNaN() || tSec.isInfinite()) continue

            val rawKey = item.optString("key", "")
            val match = TRAILING_DIGIT_REGEX.find(rawKey) ?: continue
            val idx = match.groupValues[1].toIntOrNull() ?: continue

            val pad = when (mapMode) {
                MapMode.STRICT -> {
                    if (idx in 0..7) idx else {
                        skipped++
                        continue
                    }
                }
                MapMode.MODULO -> ((idx % 8) + 8) % 8
                MapMode.COMPRESS -> minOf(7, maxOf(0, idx / 2))
            }
            parsed.add(tSec to pad)
        }

        if (parsed.isEmpty()) {
            throw IllegalArgumentException(
                "Không có nốt phù hợp. Nếu là sheet 15 phím, hãy đổi Ánh xạ sang 'modulo' hoặc 'compress'."
            )
        }

        parsed.sortBy { it.first }
        val firstT = parsed[0].first
        val normalized = parsed.map { (it.first - firstT) to it.second }

        // Gom các nốt cách nhau <= 6ms thành chord để chạm đa điểm đồng thời
        val events = ArrayList<DrumEvent>()
        var groupT = normalized[0].first
        val groupPads = sortedSetOf(normalized[0].second)

        for (i in 1 until normalized.size) {
            val (t, p) = normalized[i]
            if (abs(t - groupT) <= 0.006) {
                groupPads.add(p)
            } else {
                events.add(DrumEvent(groupT, groupPads.toList(), events.size))
                groupT = t
                groupPads.clear()
                groupPads.add(p)
            }
        }
        events.add(DrumEvent(groupT, groupPads.toList(), events.size))

        val rawName = if (songObj.isNull("name")) "" else songObj.optString("name", "")
        val bpm = if (songObj.isNull("bpm")) {
            null
        } else {
            songObj.optDouble("bpm", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
        }

        return SongData(
            name = rawName.ifBlank { "Không tên" },
            bpm = bpm,
            events = events,
            totalDurationSec = events.last().timeSec + 0.5,
            noteCount = parsed.size,
            skippedCount = skipped
        )
    }

    fun buildTestSong(): SongData {
        val events = (0 until DrumPresets.PADS).map { pad ->
            DrumEvent(timeSec = pad * 0.28, pads = listOf(pad), marker = pad)
        }
        return SongData(
            name = "Test 8 nút",
            bpm = null,
            events = events,
            totalDurationSec = DrumPresets.PADS * 0.28,
            noteCount = DrumPresets.PADS,
            skippedCount = 0
        )
    }
}