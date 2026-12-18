package com.skydrum.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object AppPrefs {
    private const val PREF_NAME = "sky_drum_prefs"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun padKey(isLandscape: Boolean) = if (isLandscape) "pads_land" else "pads_port"

    fun savePads(ctx: Context, isLandscape: Boolean, points: List<PadPoint>) {
        val arr = JSONArray()
        for (p in points) {
            arr.put(
                JSONObject()
                    .put("tx", p.tapX.toDouble())
                    .put("ty", p.tapY.toDouble())
                    .put("px", p.paramX)
                    .put("py", p.paramY)
            )
        }
        prefs(ctx).edit().putString(padKey(isLandscape), arr.toString()).apply()
    }

    fun loadPads(ctx: Context, isLandscape: Boolean): List<PadPoint>? {
        val raw = prefs(ctx).getString(padKey(isLandscape), null) ?: return null
        return try {
            val arr = JSONArray(raw)
            if (arr.length() != DrumPresets.PADS) return null
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        PadPoint(
                            tapX = o.getDouble("tx").toFloat(),
                            tapY = o.getDouble("ty").toFloat(),
                            paramX = o.getInt("px"),
                            paramY = o.getInt("py")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun saveBarPos(ctx: Context, isLandscape: Boolean, x: Int, y: Int) {
        val suffix = if (isLandscape) "land" else "port"
        prefs(ctx).edit()
            .putInt("bar_x_$suffix", x)
            .putInt("bar_y_$suffix", y)
            .apply()
    }

    fun loadBarPos(ctx: Context, isLandscape: Boolean): Pair<Int, Int>? {
        val suffix = if (isLandscape) "land" else "port"
        val p = prefs(ctx)
        if (!p.contains("bar_x_$suffix")) return null
        if (!p.contains("bar_y_$suffix")) return null
        return p.getInt("bar_x_$suffix", 40) to p.getInt("bar_y_$suffix", 80)
    }

    fun saveSettings(
        ctx: Context,
        bpm: String,
        holdMs: String,
        countdown: String,
        loops: String,
        speed: String,
        subdivIdx: Int,
        mapModeIdx: Int,
        textSheet: String,
        grid: Array<BooleanArray>
    ) {
        val sb = StringBuilder(DrumPresets.PADS * DrumPresets.STEPS)
        for (r in 0 until DrumPresets.PADS) {
            for (c in 0 until DrumPresets.STEPS) {
                sb.append(if (grid[r][c]) '1' else '0')
            }
        }
        prefs(ctx).edit()
            .putString("bpm", bpm)
            .putString("hold_ms", holdMs)
            .putString("countdown", countdown)
            .putString("loops", loops)
            .putString("speed", speed)
            .putInt("subdiv_idx", subdivIdx)
            .putInt("map_mode_idx", mapModeIdx)
            .putString("text_sheet", textSheet)
            .putString("grid_bits", sb.toString())
            .apply()
    }

    fun loadString(ctx: Context, key: String, default: String): String =
        prefs(ctx).getString(key, default) ?: default

    fun loadInt(ctx: Context, key: String, default: Int): Int =
        prefs(ctx).getInt(key, default)

    fun loadGrid(ctx: Context): Array<BooleanArray>? {
        val bits = prefs(ctx).getString("grid_bits", null) ?: return null
        if (bits.length != DrumPresets.PADS * DrumPresets.STEPS) return null
        return Array(DrumPresets.PADS) { r ->
            BooleanArray(DrumPresets.STEPS) { c ->
                bits[r * DrumPresets.STEPS + c] == '1'
            }
        }
    }
}
