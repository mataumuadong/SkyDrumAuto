package com.skydrum.auto

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object DrumPlaybackController {

    interface Listener {
        fun onStatus(text: String) {}
        fun onPlayStateChanged(playing: Boolean, paused: Boolean) {}
        fun onStepChanged(col: Int) {}
        fun onServiceChanged(connected: Boolean) {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<Listener>()

    private val stopFlag = AtomicBoolean(true)
    private val pauseFlag = AtomicBoolean(false)
    private val runId = AtomicLong(0L)

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    var currentSong: SongData? = null
        private set

    @Volatile
    var sourceLabel: String = "Chưa nạp bài"
        private set

    @Volatile
    var isSequencerMode: Boolean = false
        private set

    @Volatile
    var holdMs: Long = 30L

    @Volatile
    var countdownSec: Double = 2.0

    @Volatile
    var maxLoops: Int = 0

    @Volatile
    var speed: Double = 1.0

    val isPlaying: Boolean
        get() = workerThread?.isAlive == true && !stopFlag.get()

    val isPaused: Boolean
        get() = isPlaying && pauseFlag.get()

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun notifyServiceChanged(connected: Boolean) {
        mainHandler.post { listeners.forEach { it.onServiceChanged(connected) } }
    }

    fun postStatus(text: String) {
        mainHandler.post { listeners.forEach { it.onStatus(text) } }
    }

    private fun postPlayState(playing: Boolean, paused: Boolean) {
        mainHandler.post { listeners.forEach { it.onPlayStateChanged(playing, paused) } }
    }

    private fun postStep(col: Int) {
        mainHandler.post { listeners.forEach { it.onStepChanged(col) } }
    }

    fun setSong(
        song: SongData,
        label: String,
        sequencerMode: Boolean,
        holdMs: Long,
        countdownSec: Double,
        maxLoops: Int,
        speed: Double
    ) {
        this.currentSong = song
        this.sourceLabel = label
        this.isSequencerMode = sequencerMode
        this.holdMs = holdMs.coerceIn(18L, 150L)
        this.countdownSec = countdownSec.coerceIn(0.0, 15.0)
        this.maxLoops = maxLoops.coerceAtLeast(0)
        this.speed = speed.coerceIn(0.2, 4.0)
        postStatus("Đã nạp: $label (${song.noteCount} nốt)")
    }

    fun togglePlayPause(service: DrumAccessibilityService) {
        if (isPlaying) {
            if (pauseFlag.get()) {
                pauseFlag.set(false)
                postPlayState(playing = true, paused = false)
                postStatus("Tiếp tục phát...")
            } else {
                pauseFlag.set(true)
                postPlayState(playing = true, paused = true)
                postStatus("Tạm dừng")
            }
            return
        }

        val song = currentSong
        if (song == null) {
            postStatus("Chưa nạp bài! Hãy mở app chọn bài.")
            return
        }
        start(service, song, isSequencerMode, countdownSec, maxLoops, speed, holdMs)
    }

    fun startOneShot(service: DrumAccessibilityService, song: SongData, hold: Long) {
        stop()
        start(service, song, sequencerMode = false, cdSec = 1.5, loops = 1, spd = 1.0, hold = hold)
    }

    fun stop() {
        runId.incrementAndGet()
        stopFlag.set(true)
        pauseFlag.set(false)
        val t = workerThread
        if (t != null && t !== Thread.currentThread()) {
            t.interrupt()
        }
        postPlayState(playing = false, paused = false)
        postStep(-1)
        postStatus("Đã dừng phát.")
    }

    private fun start(
        service: DrumAccessibilityService,
        song: SongData,
        sequencerMode: Boolean,
        cdSec: Double,
        loops: Int,
        spd: Double,
        hold: Long
    ) {
        service.ensureLockedBeforePlay()

        val myRunId = runId.incrementAndGet()
        stopFlag.set(false)
        pauseFlag.set(false)
        postPlayState(playing = true, paused = false)

        val thread = Thread({
            try {
                var rem = cdSec
                while (rem > 0.0 && !stopFlag.get() && runId.get() == myRunId) {
                    postStatus("Bắt đầu sau %.1fs...".format(rem))
                    val sleepMs = (minOf(0.2, rem) * 1000.0).toLong().coerceAtLeast(50L)
                    try {
                        Thread.sleep(sleepMs)
                    } catch (_: InterruptedException) {
                        if (stopFlag.get() || runId.get() != myRunId) return@Thread
                    }
                    rem -= sleepMs / 1000.0
                }
                if (stopFlag.get() || runId.get() != myRunId) return@Thread

                var loopIdx = 0
                var lastUiMs = 0L
                val events = song.events
                val totalScaledNano = ((song.totalDurationSec / spd) * 1_000_000_000.0).toLong()
                val desiredHoldMs = hold.coerceIn(18L, 150L)

                while (!stopFlag.get() && runId.get() == myRunId) {
                    if (loops > 0 && loopIdx >= loops) break

                    val baseNanoRef = longArrayOf(System.nanoTime())
                    for (i in events.indices) {
                        if (stopFlag.get() || runId.get() != myRunId) break

                        val ev = events[i]
                        val offsetNano = ((ev.timeSec / spd) * 1_000_000_000.0).toLong()
                        if (!waitUntil(baseNanoRef[0] + offsetNano, baseNanoRef, myRunId)) break

                        if (sequencerMode && ev.marker >= 0) {
                            postStep(ev.marker)
                        }

                        if (ev.pads.isNotEmpty()) {
                            val actualHoldMs = if (i + 1 < events.size) {
                                val gapMs = ((events[i + 1].timeSec - ev.timeSec) / spd * 1000.0).toLong()
                                minOf(desiredHoldMs, (gapMs - 8L).coerceAtLeast(18L))
                            } else {
                                desiredHoldMs
                            }
                            service.tapPads(ev.pads, actualHoldMs)
                        }

                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastUiMs > 120L || i == 0) {
                            lastUiMs = nowMs
                            val loopTxt = "${loopIdx + 1}/${if (loops == 0) "∞" else loops}"
                            val hitTxt = if (ev.pads.isEmpty()) "nghỉ" else ev.pads.joinToString("+") { (it + 1).toString() }
                               postStatus("Vòng $loopTxt \vert{} Bước ${i + 1}/${events.size} \vert{} Pad:$hitTxt")
                        }
                    }

                    if (!stopFlag.get() && runId.get() == myRunId && (loops == 0 || loopIdx + 1 < loops)) {
                        waitUntil(baseNanoRef[0] + totalScaledNano, baseNanoRef, myRunId)
                    }
                    loopIdx++
                }
            } finally {
                if (runId.get() == myRunId) {
                    val wasStopped = stopFlag.get()
                    stopFlag.set(true)
                    pauseFlag.set(false)
                    if (workerThread === Thread.currentThread()) {
                        workerThread = null
                    }
                    postPlayState(playing = false, paused = false)
                    postStep(-1)
                    postStatus(if (wasStopped) "Đã dừng phát." else "Đã phát xong.")
                }
            }
        }, "SkyDrumPlayer-$myRunId")

        workerThread = thread
        thread.start()
    }

    private fun waitUntil(targetNano: Long, baseNanoRef: LongArray, myRunId: Long): Boolean {
        var adjustedTarget = targetNano
        while (!stopFlag.get() && runId.get() == myRunId) {
            if (pauseFlag.get()) {
                val pStart = System.nanoTime()
                while (pauseFlag.get() && !stopFlag.get() && runId.get() == myRunId) {
                    try {
                        Thread.sleep(25L)
                    } catch (_: InterruptedException) {
                        if (stopFlag.get() || runId.get() != myRunId) return false
                    }
                }
                val delta = System.nanoTime() - pStart
                baseNanoRef[0] += delta
                adjustedTarget += delta
                continue
            }

            val remNano = adjustedTarget - System.nanoTime()
            if (remNano <= 0L) return true
            val remMs = remNano / 1_000_000L
            if (remMs > 12L) {
                try {
                    Thread.sleep((remMs - 4L).coerceAtMost(20L))
                } catch (_: InterruptedException) {
                    if (stopFlag.get() || runId.get() != myRunId) return false
                }
            } else if (remMs > 2L) {
                try {
                    Thread.sleep(1L)
                } catch (_: InterruptedException) {
                    if (stopFlag.get() || runId.get() != myRunId) return false
                }
            } else {
                Thread.yield()
            }
        }
        return false
    }
}
