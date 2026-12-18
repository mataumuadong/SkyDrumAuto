package com.skydrum.auto

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.tabs.TabLayout
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var tvGlobalStatus: TextView
    private lateinit var tvServiceStatus: TextView
    private lateinit var btnEnableAccessibility: Button
    private lateinit var btnToggleOverlay: Button

    private lateinit var etBpm: EditText
    private lateinit var etHoldMs: EditText
    private lateinit var etCountdown: EditText
    private lateinit var etLoops: EditText

    private lateinit var tabLayout: TabLayout
    private lateinit var panelSequencer: LinearLayout
    private lateinit var panelText: LinearLayout
    private lateinit var panelJson: LinearLayout

    private lateinit var spPreset: Spinner
    private lateinit var btnLoadPreset: Button
    private lateinit var btnClearGrid: Button
    private lateinit var gridContainer: LinearLayout

    private lateinit var spSubdiv: Spinner
    private lateinit var etTextSheet: EditText

    private lateinit var btnPickJson: Button
    private lateinit var etSpeed: EditText
    private lateinit var spMapMode: Spinner
    private lateinit var tvJsonInfo: TextView

    private lateinit var btnLoadAndShow: Button
    private lateinit var btnTestPads: Button

    private val gridState = Array(DrumPresets.PADS) { BooleanArray(DrumPresets.STEPS) }
    private val cellViews = Array(DrumPresets.PADS) { arrayOfNulls<View>(DrumPresets.STEPS) }
    private var activeCol = -1

    private var loadedJsonText: String? = null
    private var loadedJsonName: String = ""

    private val subdivOptions = listOf("4", "8", "16")

    private val pickJsonLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            handlePickedJson(uri)
        }
    }

    private val controllerListener = object : DrumPlaybackController.Listener {
        override fun onStatus(text: String) {
            tvGlobalStatus.text = text
        }

        override fun onStepChanged(col: Int) {
            highlightStepColumn(col)
        }

        override fun onServiceChanged(connected: Boolean) {
            updateServiceUi(connected)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupSpinners()
        setupTabs()
        buildGridUi()
        restoreState()
        bindActions()
    }

    override fun onStart() {
        super.onStart()
        DrumPlaybackController.addListener(controllerListener)
        updateServiceUi(DrumAccessibilityService.instance != null)
    }

    override fun onResume() {
        super.onResume()
        updateServiceUi(DrumAccessibilityService.instance != null)
    }

    override fun onPause() {
        super.onPause()
        saveState()
    }

    override fun onStop() {
        super.onStop()
        DrumPlaybackController.removeListener(controllerListener)
    }

    private fun bindViews() {
        tvGlobalStatus = findViewById(R.id.tvGlobalStatus)
        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        btnEnableAccessibility = findViewById(R.id.btnEnableAccessibility)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)

        etBpm = findViewById(R.id.etBpm)
        etHoldMs = findViewById(R.id.etHoldMs)
        etCountdown = findViewById(R.id.etCountdown)
        etLoops = findViewById(R.id.etLoops)

        tabLayout = findViewById(R.id.tabLayout)
        panelSequencer = findViewById(R.id.panelSequencer)
        panelText = findViewById(R.id.panelText)
        panelJson = findViewById(R.id.panelJson)

        spPreset = findViewById(R.id.spPreset)
        btnLoadPreset = findViewById(R.id.btnLoadPreset)
        btnClearGrid = findViewById(R.id.btnClearGrid)
        gridContainer = findViewById(R.id.gridContainer)

        spSubdiv = findViewById(R.id.spSubdiv)
        etTextSheet = findViewById(R.id.etTextSheet)

        btnPickJson = findViewById(R.id.btnPickJson)
        etSpeed = findViewById(R.id.etSpeed)
        spMapMode = findViewById(R.id.spMapMode)
        tvJsonInfo = findViewById(R.id.tvJsonInfo)

        btnLoadAndShow = findViewById(R.id.btnLoadAndShow)
        btnTestPads = findViewById(R.id.btnTestPads)
    }

    private fun setupSpinners() {
        spPreset.adapter = makeAdapter(DrumPresets.ALL.map { it.name })
        spSubdiv.adapter = makeAdapter(subdivOptions)
        spMapMode.adapter = makeAdapter(MapMode.values().map { it.label })

        spMapMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (loadedJsonText != null) {
                    refreshJsonInfo()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun makeAdapter(items: List<String>): ArrayAdapter<String> {
        return ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun setupTabs() {
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                panelSequencer.visibility = if (tab.position == 0) View.VISIBLE else View.GONE
                panelText.visibility = if (tab.position == 1) View.VISIBLE else View.GONE
                panelJson.visibility = if (tab.position == 2) View.VISIBLE else View.GONE
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun buildGridUi() {
        gridContainer.removeAllViews()
        val cellSize = dp(32)
        val margin = dp(2)
        val labelWidth = dp(52)

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerRow.addView(TextView(this).apply {
            text = "Pad"
            textSize = 11f
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(labelWidth, dp(22))
            gravity = Gravity.CENTER_VERTICAL
        })
        for (c in 0 until DrumPresets.STEPS) {
            val tv = TextView(this).apply {
                text = "${c + 1}"
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(if (c % 4 == 0) "#F8FAFC" else "#64748B"))
                if (c % 4 == 0) typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(cellSize, dp(22)).apply {
                    setMargins(margin, 0, margin, 0)
                }
            }
            headerRow.addView(tv)
        }
        gridContainer.addView(headerRow)

        for (r in 0 until DrumPresets.PADS) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
            row.addView(TextView(this).apply {
                text = "Pad ${r + 1}"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#E2E8F0"))
                layoutParams = LinearLayout.LayoutParams(labelWidth, cellSize)
                gravity = Gravity.CENTER_VERTICAL
            })

            for (c in 0 until DrumPresets.STEPS) {
                val cell = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(cellSize, cellSize).apply {
                        setMargins(margin, 0, margin, 0)
                    }
                    setOnClickListener {
                        gridState[r][c] = !gridState[r][c]
                        refreshCell(r, c)
                    }
                }
                cellViews[r][c] = cell
                row.addView(cell)
                refreshCell(r, c)
            }
            gridContainer.addView(row)
        }
    }

    private fun refreshCell(r: Int, c: Int) {
        val v = cellViews[r][c] ?: return
        val on = gridState[r][c]
        val bgColor = when {
            on -> Color.parseColor("#22C55E")
            c % 4 == 0 -> Color.parseColor("#334155")
            else -> Color.parseColor("#273549")
        }
        val borderColor = if (c == activeCol) Color.parseColor("#FACC15") else Color.parseColor("#0F172A")
        val strokePx = if (c == activeCol) dp(2) else dp(1)

        v.background = GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(5).toFloat()
            setStroke(strokePx, borderColor)
        }
    }

    private fun highlightStepColumn(col: Int) {
        val prev = activeCol
        activeCol = col
        if (prev in 0 until DrumPresets.STEPS) {
            for (r in 0 until DrumPresets.PADS) refreshCell(r, prev)
        }
        if (col in 0 until DrumPresets.STEPS) {
            for (r in 0 until DrumPresets.PADS) refreshCell(r, col)
        }
    }

    private fun applyPreset(idx: Int) {
        val preset = DrumPresets.ALL.getOrNull(idx) ?: return
        etBpm.setText(preset.bpm.toString())
        clearGrid()
        preset.hits.forEach { (pad, cols) ->
            if (pad in 0 until DrumPresets.PADS) {
                cols.forEach { col ->
                    if (col in 0 until DrumPresets.STEPS) {
                        gridState[pad][col] = true
                        refreshCell(pad, col)
                    }
                }
            }
        }
    }

    private fun clearGrid() {
        for (r in 0 until DrumPresets.PADS) {
            for (c in 0 until DrumPresets.STEPS) {
                gridState[r][c] = false
                refreshCell(r, c)
            }
        }
    }

    private fun restoreState() {
        etBpm.setText(AppPrefs.loadString(this, "bpm", "110"))
        etHoldMs.setText(AppPrefs.loadString(this, "hold_ms", "30"))
        etCountdown.setText(AppPrefs.loadString(this, "countdown", "2"))
        etLoops.setText(AppPrefs.loadString(this, "loops", "0"))
        etSpeed.setText(AppPrefs.loadString(this, "speed", "1.0"))
        spSubdiv.setSelection(AppPrefs.loadInt(this, "subdiv_idx", 1).coerceIn(0, subdivOptions.lastIndex))
        spMapMode.setSelection(AppPrefs.loadInt(this, "map_mode_idx", 0).coerceIn(0, MapMode.values().lastIndex))
        etTextSheet.setText(AppPrefs.loadString(this, "text_sheet", DrumPresets.DEFAULT_TEXT_SHEET))

        val savedGrid = AppPrefs.loadGrid(this)
        if (savedGrid != null) {
            for (r in 0 until DrumPresets.PADS) {
                for (c in 0 until DrumPresets.STEPS) {
                    gridState[r][c] = savedGrid[r][c]
                    refreshCell(r, c)
                }
            }
        } else {
            applyPreset(0)
        }
    }

    private fun saveState() {
        AppPrefs.saveSettings(
            ctx = this,
            bpm = etBpm.text.toString().trim(),
            holdMs = etHoldMs.text.toString().trim(),
            countdown = etCountdown.text.toString().trim(),
            loops = etLoops.text.toString().trim(),
            speed = etSpeed.text.toString().trim(),
            subdivIdx = spSubdiv.selectedItemPosition,
            mapModeIdx = spMapMode.selectedItemPosition,
            textSheet = etTextSheet.text.toString(),
            grid = gridState
        )
    }

    private fun bindActions() {
        btnEnableAccessibility.setOnClickListener {
            Toast.makeText(
                this,
                "Tìm 'Sky Drum Auto' trong mục Ứng dụng đã tải xuống và bật lên.",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnToggleOverlay.setOnClickListener {
            val svc = DrumAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Vui lòng bật quyền Trợ năng trước.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            svc.toggleOverlay()
        }

        btnLoadPreset.setOnClickListener {
            applyPreset(spPreset.selectedItemPosition)
        }

        btnClearGrid.setOnClickListener {
            clearGrid()
        }

        btnPickJson.setOnClickListener {
            pickJsonLauncher.launch(arrayOf("*/*"))
        }

        btnLoadAndShow.setOnClickListener {
            loadCurrentTabSongAndShowOverlay()
        }

        btnTestPads.setOnClickListener {
            val svc = DrumAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Vui lòng bật quyền Trợ năng trước khi Test 1–8.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val holdMs = etHoldMs.text.toString().trim().toLongOrNull()?.coerceIn(18L, 150L) ?: 30L
            svc.showOverlay()
            DrumPlaybackController.startOneShot(svc, SheetParser.buildTestSong(), holdMs)
        }
    }

    private fun handlePickedJson(uri: Uri) {
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Không mở được file đã chọn.")
            loadedJsonText = SheetParser.decodeBytes(bytes)
            loadedJsonName = uri.lastPathSegment?.substringAfterLast('/') ?: "sheet.json"
            refreshJsonInfo()
        } catch (err: Exception) {
            loadedJsonText = null
            tvJsonInfo.text = "Lỗi đọc file:\n${err.message}"
        }
    }

    private fun refreshJsonInfo() {
        val text = loadedJsonText ?: return
        try {
            val song = SheetParser.parseSkyJson(text, MapMode.fromIndex(spMapMode.selectedItemPosition))
            val bpmText = song.bpm?.toString() ?: "Theo mốc thời gian trong file"
            tvJsonInfo.text =
                "File: $loadedJsonName\n" +
                    "Tên bài: ${song.name}\n" +
                    "BPM gốc: $bpmText\n" +
                    "Số nốt hợp lệ: ${song.noteCount} (${song.events.size} lượt chạm)\n" +
                    "Nốt bỏ qua: ${song.skippedCount}"
        } catch (err: Exception) {
            tvJsonInfo.text = "Lỗi phân tích JSON:\n${err.message}"
        }
    }

    private fun loadCurrentTabSongAndShowOverlay() {
        saveState()
        try {
            val bpm = etBpm.text.toString().trim().toDoubleOrNull()
                ?: throw IllegalArgumentException("BPM không hợp lệ.")
            val holdMs = etHoldMs.text.toString().trim().toLongOrNull() ?: 30L
            val countdown = etCountdown.text.toString().trim().toDoubleOrNull() ?: 2.0
            val loops = etLoops.text.toString().trim().toIntOrNull() ?: 0

            when (tabLayout.selectedTabPosition) {
                0 -> {
                    val song = SheetParser.parseSequencer(gridState, bpm)
                    DrumPlaybackController.setSong(
                        song = song,
                        label = "Lưới nhịp 8×16",
                        sequencerMode = true,
                        holdMs = holdMs,
                        countdownSec = countdown,
                        maxLoops = loops,
                        speed = 1.0
                    )
                }
                1 -> {
                    val subdiv = subdivOptions.getOrElse(spSubdiv.selectedItemPosition) { "8" }.toInt()
                    val song = SheetParser.parseText(etTextSheet.text.toString(), bpm, subdiv)
                    DrumPlaybackController.setSong(
                        song = song,
                        label = "Sheet Text",
                        sequencerMode = false,
                        holdMs = holdMs,
                        countdownSec = countdown,
                        maxLoops = loops,
                        speed = 1.0
                    )
                }
                else -> {
                    val raw = loadedJsonText
                        ?: throw IllegalArgumentException("Hãy chọn một file JSON trước.")
                    val speed = etSpeed.text.toString().trim().toDoubleOrNull()
                        ?: throw IllegalArgumentException("Tốc độ phát không hợp lệ.")
                    if (speed <= 0.0) throw IllegalArgumentException("Tốc độ phát phải lớn hơn 0.")
                    val mode = MapMode.fromIndex(spMapMode.selectedItemPosition)
                    val song = SheetParser.parseSkyJson(raw, mode)
                    DrumPlaybackController.setSong(
                        song = song,
                        label = song.name,
                        sequencerMode = false,
                        holdMs = holdMs,
                        countdownSec = countdown,
                        maxLoops = loops,
                        speed = speed
                    )
                }
            }

            val svc = DrumAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(
                    this,
                    "Đã nạp bài! Hãy bật quyền Trợ năng để mở thanh điều khiển nổi.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            svc.showOverlay()
            Toast.makeText(this, "Đã nạp bài & mở thanh nổi — hãy chuyển sang Sky!", Toast.LENGTH_SHORT).show()
        } catch (err: Exception) {
            Toast.makeText(this, err.message ?: "Không nạp được bài.", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateServiceUi(connected: Boolean) {
        if (connected) {
            tvServiceStatus.text = "Hỗ trợ tiếp cận: ĐÃ BẬT ✓"
            tvServiceStatus.setTextColor(Color.parseColor("#4ADE80"))
        } else {
            tvServiceStatus.text = "Hỗ trợ tiếp cận: CHƯA BẬT"
            tvServiceStatus.setTextColor(Color.parseColor("#F87171"))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}