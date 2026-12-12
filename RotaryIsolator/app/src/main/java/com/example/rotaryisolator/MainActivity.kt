package com.example.rotaryisolator

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.view.MotionEvent
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.math.*

// Build 1431: restore measured FX phase marker; green master remains fixed at center.
class MainActivity : Activity() {
    // MASTER is the detected musical phase. FX is drawn from measured
    // capture-to-playback latency plus the requested FX jog position.
    private inner class PhaseMarkerSeekBar : SeekBar(this@MainActivity) {
        private val masterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(45, 235, 105)
            strokeWidth = dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.STROKE
        }
        private val fxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 190, 45)
            strokeWidth = dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND
            style = Paint.Style.STROKE
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // AbsSeekBar lays out the thumb center between the paddings
            // when thumbOffset is exactly half its width.
            val startX = paddingLeft.toFloat()
            val endX = width.toFloat() - paddingRight.toFloat()
            if (endX <= startX) return
            val masterX = (startX + endX) * 0.5f
            val centerY = height * 0.5f
            val markerHalfHeight = dp(9).toFloat()

            canvas.drawLine(masterX, centerY - markerHalfHeight, masterX, centerY + dp(1), masterPaint)
            dotPaint.color = Color.rgb(45, 235, 105)
            canvas.drawCircle(masterX, centerY - markerHalfHeight, dp(5).toFloat(), dotPaint)

            // RESTORE: retain the original measured phase marker and SeekBar thumb-follow behavior.
            // Do not draw a false "aligned" yellow marker until Android provides
            // valid monotonic timestamps for both capture and playback streams.
            val phaseErrorMs = currentFxPhaseMarkerMs()
            if (phaseErrorMs.isFinite()) {
                val fxProgress = FxPhaseTrim.railProgress(phaseErrorMs.toDouble(), fxAutoPhaseCompensationMs.toDouble())
                val fxX = startX + (endX - startX) * (fxProgress.toFloat() / FxPhaseTrim.RAIL_MAX)
                canvas.drawLine(fxX, centerY - dp(1), fxX, centerY + markerHalfHeight, fxPaint)
                dotPaint.color = Color.rgb(255, 190, 45)
                canvas.drawCircle(fxX, centerY + markerHalfHeight, dp(5).toFloat(), dotPaint)
            }
        }
    }
    private val prefs by lazy { getSharedPreferences("rotary_options_v3", MODE_PRIVATE) }
    private var dpEffect: DynamicsProcessing? = null
    // Validated RMX-1000 tempo engine, fed from the same capture stream as the FX return.
    private val validatedBeatEngine = BeatEngine()
    @Volatile private var bpmAnalyzerOn = false
    private var bpmButton: TextView? = null
    private var bpmReadout: TextView? = null
    private var bpmBeat: TextView? = null
    private var fxBpmBeat: TextView? = null
    private var bpmStereoBuffer = ShortArray(4096)
    @Volatile private var bpmLastBeatIndex = Long.MIN_VALUE
    @Volatile private var fxBpmLastBeatIndex = Long.MIN_VALUE
    private var fxPhaseSeek: SeekBar? = null
    private var fxPhaseCaption: TextView? = null
    @Volatile private var bpmUiLastUpdate = 0L
    // TEST252 diffuse parallel reverb engine.
    @Volatile private var reverbOn = false
    @Volatile private var reverbMix = 0
    @Volatile private var reverbSize = 950
    @Volatile private var reverbBeatPercent = 50
    @Volatile private var reverbHpHz = 420
    @Volatile private var reverbLpHz = 14000
    @Volatile private var reverbFadeMs = 1400
    @Volatile private var reverbFeedbackPercent = 50
    @Volatile private var reverbColorPercent = 50
    @Volatile private var delayOn = false
    @Volatile private var captureConsentLocked = false
    @Volatile private var delayFadeMs = 1400
    @Volatile private var delayDivision = 2 // V10 divisions: 1/16 .. 16 beats; default quarter note
    @Volatile private var delayManualMode = false
    @Volatile private var delayManualTimePercent = 50f
    // Wide logarithmic encoder range for all three delay modes, within the
    // existing 34-second native buffer. Never wrap the audible delay value.
    private fun manualDelayTimeMs(mode: Int = delayMode, percent: Float = delayManualTimePercent): Float =
        ContinuousTimeRange.milliseconds(percent)
    private fun timePercentForBeatDelayMs(milliseconds: Float): Float =
        ContinuousTimeRange.percent(milliseconds)
    private fun timePercentForManualDelayMs(milliseconds: Float, mode: Int = delayMode): Float =
        ContinuousTimeRange.percent(milliseconds)
    private fun manualDelayDivisionLabel(): String =
        String.format(java.util.Locale.US, "%.0f ms", if (delayManualMode) manualDelayTimeMs() else currentFxPeriodMs())
    @Volatile private var delayMode = 2 // 0 SHORT DELAY, 1 LONG DELAY, 2 DUB ECHO
    @Volatile private var selectedBeatFx = 2 // 0 SHORT, 1 LONG, 2 DUB ECHO, 3 REVERB
    @Volatile private var delayMix = 0
    @Volatile private var delayFeedbackPercent = 0
    @Volatile private var delayTonePercent = 50
    @Volatile private var historicalFxBands = 6 // LOW=1, MID=2, HIGH=4; MID+HIGH default.
    @Volatile private var reverbLowEnabled = true
    @Volatile private var reverbMidEnabled = true
    @Volatile private var reverbHighEnabled = true
    @Volatile private var delayBpm = 120f
    @Volatile private var delayTapBpm = 120f
    @Volatile private var delayBpmCorrection = 0f
    @Volatile private var autoBpmEnabled = false
    private var autoArmedByAnalyzer = false
    @Volatile private var delaySyncOffsetMs = 0f
    // Non-held divisions share the same absolute phase correction. HOLD snapshots it.
    private val fxPhaseTrim = FxPhaseTrim()
    // Automatic route-latency compensation stays global and in absolute milliseconds.
    @Volatile private var fxAutoPhaseCompensationMs = 0f
    private val fxLatencyStateLock = Any()
    @Volatile private var fxLatencyEpoch = 0L
    // Once the DJ takes ownership, a startup refinement cannot overwrite it.
    @Volatile private var fxStartupUserOwned = false
    private fun claimFxStartupPhase() {
        synchronized(fxLatencyStateLock) { fxStartupUserOwned = true }
    }
    private fun clearFxLatencyCalibration() {
        synchronized(fxLatencyStateLock) {
            fxLatencyEpoch++
            fxOutputLatencyMs = Float.NaN
            fxAutoPhaseCompensationMs = 0f
            fxStartupPhaseAligned = false
            fxStartupUserOwned = false
        }
    }
    private var repaintDivisionButtons: (() -> Unit)? = null
    private var repaintPhaseFlip: (() -> Unit)? = null
    // Real capture-to-playback latency, measured from AudioRecord/AudioTrack monotonic timestamps.
    @Volatile private var fxOutputLatencyMs = Float.NaN
    // One-shot startup alignment, applied after the first valid output-latency timestamp.
    @Volatile private var fxStartupPhaseAligned = false
    // Smoothed phase delay currently applied inside the DSP, not merely requested by the UI.
    @Volatile private var fxAppliedPhaseDelayMs = 0f
    private fun fxPeriodMsForDivision(index: Int, bpm: Float = delayBpm): Float {
        val fraction = floatArrayOf(1f / 16f, 1f / 8f, 1f / 4f, 1f / 2f, 3f / 4f, 1f, 2f, 4f, 8f, 16f)[index.coerceIn(0, 9)]
        return (60000f / bpm.coerceIn(60f, 180f) * fraction).coerceAtLeast(1f)
    }
    private fun currentFxPeriodMs(): Float = if (delayManualMode) manualDelayTimeMs() else fxPeriodMsForDivision(delayDivision)
    private fun wrapFxPhaseOffsetMs(value: Float, period: Float): Float {
        var wrapped = value % period
        if (wrapped > period * 0.5f) wrapped -= period
        if (wrapped < -period * 0.5f) wrapped += period
        return wrapped
    }
    private fun currentFxPhaseOffsetMs(index: Int = delayDivision, period: Float = currentFxPeriodMs(), manual: Boolean = delayManualMode): Float =
        fxPhaseTrim.playbackOffsetMs(index.coerceIn(0, 9), manual, fxAutoPhaseCompensationMs.toDouble(), period.toDouble()).toFloat()

    private fun setCurrentFxPhaseOffsetMs(value: Float) {
        claimFxStartupPhase()
        fxPhaseTrim.setAbsolute(delayDivision.coerceIn(0, 9), delayManualMode,
            fxAutoPhaseCompensationMs.toDouble(), value.toDouble())
    }

    private fun adjustCurrentFxPhaseOffsetMs(deltaMs: Float) {
        claimFxStartupPhase()
        fxPhaseTrim.nudgeAbsolute(delayDivision.coerceIn(0, 9), delayManualMode,
            fxAutoPhaseCompensationMs.toDouble(), deltaMs.toDouble())
    }
    private fun currentFxPhaseErrorMs(): Float {
        val latency = fxOutputLatencyMs
        if (!latency.isFinite()) return Float.NaN
        val period = currentFxPeriodMs()
        // Display the requested jog position immediately. The DSP applies the
        // same offset with a short smoothing ramp, so using its lagging value
        // here made the arrows/jog appear frozen while the audible phase moved.
        var error = (latency + currentFxPhaseOffsetMs() + delaySyncOffsetMs) % period
        if (error > period * 0.5f) error -= period
        if (error < -period * 0.5f) error += period
        return error
    }
    // The yellow target is an absolute transport correction. Never project
    // either rail marker onto the selected division's repeating cycle.
    private fun currentFxPhaseMarkerMs(): Float {
        val latency = fxOutputLatencyMs
        if (!latency.isFinite()) return Float.NaN
        return -latency - delaySyncOffsetMs
    }
    private fun syncFxPhaseSeekToMeasuredPhase(force: Boolean = false) {
        val auto = fxAutoPhaseCompensationMs.toDouble()
        val hand = fxPhaseTrim.absoluteMs(delayDivision.coerceIn(0, 9), delayManualMode, auto)
        fxPhaseSeek?.let { seek ->
            if (force || !seek.isPressed) {
                seek.progress = FxPhaseTrim.railProgress(hand, auto)
                seek.invalidate()
            }
        }
    }
    private fun refreshFxPhaseUi() {
        repaintPhaseFlip?.invoke()
        val error = currentFxPhaseMarkerMs()
        fxPhaseCaption?.text = if (error.isFinite()) {
            String.format(java.util.Locale.US, "MASTER VERDE  •  FX GIALLO  •  MISURA %+.0f ms", error)
        } else {
            "MASTER VERDE  •  FX GIALLO  •  MISURA…"
        }
        fxPhaseSeek?.invalidate()
    }
    @Volatile private var autoBpmNextBeatMs = 0L
    private var autoBpmHasEstimate = false
    @Volatile private var autoPhaseSynced = false
    private var autoBpmHistory = ArrayDeque<Float>() // 10 ms bass-onset frames
    private var autoBpmPreviousBass = 0f
    private var autoBpmLowpassState = 0f
    private var autoBpmLastAnalysisMs = 0L
    private var bpmUiLabel: TextView? = null
    private var autoBpmButton: TextView? = null
    private var lockBpmButton: TextView? = null
    private var bpmFineSeek: SeekBar? = null
    @Volatile private var delayClockLocked = false
    private var lastDelayTapMs = 0L
    private val delayTapIntervals = ArrayDeque<Long>()
    private var captureProjection: android.media.projection.MediaProjection? = null
    // Tracks an intentional stop so MediaProjection.Callback.onStop does not
    // mistake our own cleanup for an Android permission revocation.
    private var intentionallyStoppingProjection: android.media.projection.MediaProjection? = null
    private var captureRecord: android.media.AudioRecord? = null
    private var captureTrack: android.media.AudioTrack? = null
    private var parallelReverbProcessor: StereoFxProcessor? = null
    private var captureThread: Thread? = null
    @Volatile private var captureRunning = false
    // Prevent a new AudioRecord/AudioTrack pair from starting until the previous
    // capture thread has exited and its streams have been released.
    @Volatile private var captureCleanupPending = false
    @Volatile private var captureRestartAttempts = 0
    @Volatile private var captureRestartPending = false
    private var captureDialog: AlertDialog? = null
    private var captureStatusView: TextView? = null
    private val captureDiagLock = Any()
    private val captureDiagnostics = ArrayDeque<String>()
    private fun captureConfigSummary(): String {
        val c = resources.configuration
        return "orientation=${c.orientation} screen=${c.screenWidthDp}x${c.screenHeightDp}dp smallest=${c.smallestScreenWidthDp} density=${c.densityDpi} uiMode=${c.uiMode} screenLayout=${c.screenLayout} keyboard=${c.keyboard}/${c.keyboardHidden}/${c.hardKeyboardHidden} navigation=${c.navigation}/${c.navigationHidden} touch=${c.touchscreen} layoutDir=${c.layoutDirection} fontScale=${c.fontScale}"
    }

    private fun captureDiag(message: String) {
        val line = "t+${android.os.SystemClock.elapsedRealtime()}ms $message"
        synchronized(captureDiagLock) {
            captureDiagnostics.addLast(line)
            while (captureDiagnostics.size > 100) captureDiagnostics.removeFirst()
        }
        android.util.Log.i("FREQUALIZER_CAPTURE", line)
    }
    private fun captureDiagSnapshot(): String = synchronized(captureDiagLock) {
        val activityEvents = captureDiagnostics.joinToString("\\n")
        val serviceEvents = prefs.getString("capture_service_diag", "").orEmpty()
        if (serviceEvents.isBlank()) activityEvents else activityEvents + "\\n\\nSERVIZIO MEDIA PROJECTION:\\n" + serviceEvents
    }
    private val captureRequestCode = 7420
    private val capturePermissionRequestCode = 7421
    private val layoutExportRequestCode = 7422
    private val layoutImportRequestCode = 7423
    private var audioReady = false
    private var appEnabled = true
    private var defaultSettingsOnStart = true
    private var compact = false
    private var uiScale = 1.0f
    // Uniform proportional scaling for the phone landscape layout; tablet geometry stays untouched.
    private var phoneUiScale = 1.0f
    private var colorEq = Color.rgb(70,190,120)
    private var colorIso = Color.rgb(70,190,120)
    private var colorFilters = Color.rgb(70,190,120)
    private var colorMaster = Color.rgb(70,190,120)
    private var colorReverb = Color.rgb(70,190,120)
    private var colorDelay = Color.rgb(70,190,120)
    private var colorButtons = Color.rgb(255,205,0)
    private var colorBackground = Color.rgb(17,19,23)
    private var colorTitles = Color.rgb(220,70,75)
    private var colorOptions = Color.rgb(255,205,0)
    private var limiterOn = true
    // Independent ISOLATOR boost ceiling; the global output limiter remains separate.
    private var isoLimiterOn = true
    private var mouseWheelAdjustOn = false
    private var mouseWheelSensitivity = 1f
    private var compressorOn = false
    private var compThreshold = -18f
    private var compRatio = 3f
    private var compAttack = 10f
    private var compRelease = 150f
    private var compMakeup = 0f
    private var eqOn = true
    private var isoOn = true
    private var filtersOn = false
    private var gain = 0f
    private var resonance = 0f
    private var phonePortrait = false
    private var wideLayout = false
    private var layoutRebuildPending = false
    private var resizeRebuild: Runnable? = null
    private var lastUiConfiguration: Configuration? = null
    @Volatile private var uiGeneration=0
    @Volatile private var liveFxStatus="Flusso non ancora avviato"
    private var lastWindowWidthPx = 0
    private var lastWindowHeightPx = 0
    private var masterMode = 0
    private var bassBoost = 0f
    private var loudness = 0f
    private var bassBoostOn = false
    private var loudnessOn = false
    private var previousBassBoost = 0f
    private var previousLoudness = 0f
    private val sectionPreviousEq = FloatArray(4)
    private val sectionPreviousIso = FloatArray(3)
    private val sectionPreviousFilters = FloatArray(3)
    private val previousEq = FloatArray(4)
    private val previousIso = FloatArray(3)
    private val previousFilters = FloatArray(3)
    private val eq = FloatArray(4)
    private val iso = floatArrayOf(0f, 0f, 0f)
    // HPF intensity (0..100%)
    private val filters = floatArrayOf(0f, 0f)
    private val eqControlOn = BooleanArray(4) { true }
    private var eqDoubleMid = false
    private val isoControlOn = BooleanArray(3) { true }
    private val filterControlOn = BooleanArray(2) { true }
    private val handler = Handler(Looper.getMainLooper())
    private val dspThread = HandlerThread("Frequalizer-DSP", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val dspHandler = Handler(dspThread.looper)
    private val dspUpdate = Runnable { applyDspNow() }
    private val saveUpdate = Runnable { save() }
    private val modes = mutableMapOf("EQ" to false, "ISOLATOR" to false, "FILTERS" to false, "GAIN" to false)
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var container: FrameLayout
    private val uiLayoutProfileStore by lazy { UiLayoutProfileStore(this) }
    private var freeLayoutHost: FreeLayoutHost? = null
    private lateinit var status: TextView
    private val sections = mutableMapOf<String, LinearLayout>()
    private val bandUiRefreshers = mutableListOf<() -> Unit>()
    private val isolatorUiRefreshers = mutableListOf<() -> Unit>()
    private val masterUiRefreshers = mutableListOf<() -> Unit>()
    private val gold get() = colorEq
    private val bg get() = colorBackground
    private fun accentFor(key:String) = when(key) { "EQ" -> colorEq; "ISOLATOR" -> colorIso; "FILTERS" -> colorFilters; else -> colorMaster }
    private fun titleTint(default:Int) = if(colorTitles == Color.TRANSPARENT) default else colorTitles

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureDiag("ACTIVITY onCreate; changingConfig=$isChangingConfigurations taskId=$taskId config=${captureConfigSummary()}")
        // Explicitly follow the physical sensor in both portrait and landscape.
        // UNSPECIFIED can remain in the user's preferred orientation on some tablets.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        appEnabled = prefs.getBoolean("app_enabled", true)
        reverbOn = prefs.getBoolean("reverb_on", false)
        reverbMix = prefs.getInt("reverb_mix", 0).coerceIn(0,100)
        reverbSize = prefs.getInt("reverb_size_t2", 950).coerceIn(0,1000)
        reverbBeatPercent = prefs.getInt("reverb_beat_percent", 50).coerceIn(0,100)
        reverbFeedbackPercent = prefs.getInt("reverb_feedback", 50).coerceIn(0,100)
        reverbColorPercent = prefs.getInt("reverb_color", 50).coerceIn(0,100)
        delayMix = 0 // Il livello Delay parte sempre chiuso all’avvio dell’app.
        // One-time migration: reset the old 52% factory value to true silence.
        // After this migration, the user's own FEEDBACK setting remains persistent.
        val delayFeedbackZeroDefaultApplied = prefs.getBoolean("beat_fx_feedback_zero_default_applied", false)
        delayFeedbackPercent = if (delayFeedbackZeroDefaultApplied) {
            prefs.getInt("beat_fx_delay_feedback", 0).coerceIn(0,90)
        } else {
            prefs.edit()
                .putInt("beat_fx_delay_feedback", 0)
                .putBoolean("beat_fx_feedback_zero_default_applied", true)
                .apply()
            0
        }
        delayTonePercent = prefs.getInt("beat_fx_send_tone_v10", 50).coerceIn(0,100)
        historicalFxBands = prefs.getInt("beat_fx_historical_bands", 6).takeIf { it in 1..7 } ?: 6
        // Reverb selectors are independent from Beat FX LOW/MID/HIGH.
        // All ON preserves the existing full-band Reverb sound by default.
        reverbLowEnabled = prefs.getBoolean("reverb_low_enabled", true)
        reverbMidEnabled = prefs.getBoolean("reverb_mid_enabled", true)
        reverbHighEnabled = prefs.getBoolean("reverb_high_enabled", true)
        if (!reverbLowEnabled && !reverbMidEnabled && !reverbHighEnabled) {
            reverbLowEnabled = true
            reverbMidEnabled = true
            reverbHighEnabled = true
            prefs.edit()
                .putBoolean("reverb_low_enabled", true)
                .putBoolean("reverb_mid_enabled", true)
                .putBoolean("reverb_high_enabled", true)
                .apply()
        }
        delayOn = prefs.getBoolean("dub_delay_on", false)
        delayFadeMs = prefs.getInt("dub_delay_fade_ms", 1400).coerceIn(300,6000)
        val storedDelayDivision = prefs.getInt("dub_delay_division", 3).coerceIn(0, 9)
        delayDivision = if (prefs.getBoolean("dub_delay_division_v10", false)) {
            storedDelayDivision
        } else {
            intArrayOf(2, 3, 4, 5, 6, 7, 8)[storedDelayDivision.coerceIn(0, 6)]
        }
        // Phase trims are session-only: never resurrect a correction from an
        // earlier run. Older persisted values are deliberately ignored and cleared.
        fxPhaseTrim.reset()
        prefs.edit().apply {
            for (index in 0..9) putFloat("fx_phase_division_$index", 0f)
            putBoolean("auto_bpm_enabled", false)
        }.apply()
        delayManualMode = prefs.getBoolean("dub_delay_manual_mode", false)
        delayManualTimePercent = if (prefs.contains("dub_delay_continuous_time_percent")) {
            prefs.getFloat("dub_delay_continuous_time_percent", 50f).coerceIn(0f,100f)
        } else {
            val oldPercent = prefs.getFloat("dub_delay_manual_time_percent", 50f).coerceIn(0f,100f)
            val oldMax = if (prefs.getInt("dub_delay_mode", 2) == 0) 500f else 8000f
            ContinuousTimeRange.percent(30f * (oldMax / 30f).pow(oldPercent / 100f))
        }
        prefs.edit().putBoolean("dub_delay_division_v10", true).apply()
        delayMode = prefs.getInt("dub_delay_mode", 2).coerceIn(0,2)
        // Clock corrections belong to the current track/session, never to the
        // installed APK or the previous recording. Do not restore stale pitch.
        delayBpmCorrection = 0f
        autoBpmEnabled = false
        delayBpm = 120f
        delayTapBpm = 120f
        prefs.edit().remove("reverb_delay_bpm_correction")
            .remove("reverb_delay_bpm").remove("reverb_delay_tap_bpm").apply()
        selectedBeatFx = prefs.getInt("beat_fx_selected", delayMode).coerceIn(0,2)
        val fadePlusThreeSecondsApplied = prefs.getBoolean("reverb_fade_plus3sec_v1", false)
        reverbFadeMs = (prefs.getInt("reverb_fade_ms", 1400) + if (fadePlusThreeSecondsApplied) 0 else 3000).coerceIn(300, 4000)
        if (!fadePlusThreeSecondsApplied) prefs.edit().putInt("reverb_fade_ms", reverbFadeMs).putBoolean("reverb_fade_plus3sec_v1", true).apply()
        val fadePlusTwoSecondsApplied = prefs.getBoolean("reverb_fade_plus2sec_v2", false)
        reverbFadeMs = (reverbFadeMs + if (fadePlusTwoSecondsApplied) 0 else 2000).coerceIn(300, 6000)
        if (!fadePlusTwoSecondsApplied) prefs.edit().putInt("reverb_fade_ms", reverbFadeMs).putBoolean("reverb_fade_plus2sec_v2", true).apply()
        defaultSettingsOnStart = prefs.getBoolean("default_settings_on_start", true)
        compact = false
        masterMode = prefs.getInt("master_mode", 0).coerceIn(0,1)
        bassBoost = prefs.getFloat("bass_boost", 0f).coerceIn(0f,100f)
        loudness = prefs.getFloat("loudness", 0f).coerceIn(0f,100f)
        bassBoostOn = prefs.getBoolean("bass_boost_on", false)
        loudnessOn = prefs.getBoolean("loudness_on", false)
        previousBassBoost = prefs.getFloat("previous_bass_boost", 0f).coerceIn(0f,100f)
        previousLoudness = prefs.getFloat("previous_loudness", 0f).coerceIn(0f,100f)
        uiScale = prefs.getFloat("ui_scale",1.0f).coerceIn(0.70f,1.30f)
        val dm = resources.displayMetrics
        val cfg = resources.configuration
        val windowWidthDp = if (cfg.screenWidthDp > 0) cfg.screenWidthDp else (dm.widthPixels / dm.density).roundToInt()
        val windowHeightDp = if (cfg.screenHeightDp > 0) cfg.screenHeightDp else (dm.heightPixels / dm.density).roundToInt()
        phonePortrait = min(windowWidthDp, windowHeightDp) < 600
        wideLayout = windowWidthDp > windowHeightDp
        phoneUiScale = if (phonePortrait && wideLayout) min(windowWidthDp / 1280f, windowHeightDp / 800f).coerceIn(0.42f, 1f) else 1f
        colorEq = prefs.getInt("color_eq", Color.rgb(70,190,120))
        colorIso = prefs.getInt("color_iso", Color.rgb(70,190,120))
        colorFilters = prefs.getInt("color_filters", Color.rgb(70,190,120))
        colorMaster = prefs.getInt("color_master", Color.rgb(70,190,120))
        colorReverb = prefs.getInt("color_reverb", colorMaster)
        colorDelay = prefs.getInt("color_delay", colorMaster)
        colorButtons = prefs.getInt("color_buttons", Color.rgb(255,205,0))
        colorBackground = prefs.getInt("color_background", Color.rgb(17,19,23))
        colorTitles = prefs.getInt("color_titles", Color.rgb(220,70,75))
        colorOptions = prefs.getInt("color_options", Color.rgb(255,205,0))
        val colorDefaultsApplied = prefs.getBoolean("color_defaults_v3", false)
        if (!colorDefaultsApplied) {
            colorEq = Color.rgb(70,190,120)
            colorIso = Color.rgb(70,190,120)
            colorFilters = Color.rgb(70,190,120)
            colorMaster = Color.rgb(70,190,120)
            colorTitles = Color.rgb(220,70,75)
            colorOptions = Color.rgb(255,205,0)
            prefs.edit().putInt("color_eq", colorEq).putInt("color_iso", colorIso)
                .putInt("color_filters", colorFilters).putInt("color_master", colorMaster)
                .putInt("color_titles", colorTitles).putInt("color_options", colorOptions)
                .putBoolean("color_defaults_v3", true).apply()
        }
        // v3 sets the same one-point-per-detent response for every rotary dial.
        // Preserve the enable/disable choice, but reset the old 5x default once.
        val mouseDefaultsV3Applied = prefs.getBoolean("mouse_defaults_v3", false)
        mouseWheelAdjustOn = if (mouseDefaultsV3Applied) prefs.getBoolean("mouse_wheel_adjust_on", true) else true
        mouseWheelSensitivity = if (mouseDefaultsV3Applied) prefs.getFloat("mouse_wheel_sensitivity", 1f).coerceIn(0.7f,1.3f) else 1f
        if (!mouseDefaultsV3Applied) prefs.edit()
            .putBoolean("mouse_defaults_v3", true)
            .putBoolean("mouse_wheel_adjust_on", true)
            .putFloat("mouse_wheel_sensitivity", 1f)
            .putBoolean("mini", false)
            .apply()
        val limiterDefaultApplied = prefs.getBoolean("limiter_default_v1", false)
        limiterOn = if (limiterDefaultApplied) prefs.getBoolean("limiter", true) else true
        isoLimiterOn = prefs.getBoolean("isolator_limiter", true)
        compressorOn = prefs.getBoolean("compressor_on", false)
        compThreshold = prefs.getFloat("comp_threshold", -18f).coerceIn(-36f, 0f)
        compRatio = prefs.getFloat("comp_ratio", 3f).coerceIn(1f, 12f)
        compAttack = prefs.getFloat("comp_attack", 10f).coerceIn(1f, 100f)
        compRelease = prefs.getFloat("comp_release", 150f).coerceIn(20f, 500f)
        compMakeup = prefs.getFloat("comp_makeup", 0f).coerceIn(0f,100f)
        // First launch after the dedicated MASTER bypass controls: both processors start OFF.
        val masterSwitchDefaultsApplied = prefs.getBoolean("master_fx_switches_default_off_v1", false)
        if (!masterSwitchDefaultsApplied) {
            compressorOn = false
            loudnessOn = false
            prefs.edit().putBoolean("compressor_on", false).putBoolean("loudness_on", false)
                .putBoolean("master_fx_switches_default_off_v1", true).apply()
        }
        if (!limiterDefaultApplied) prefs.edit().putBoolean("limiter_default_v1", true).putBoolean("limiter", true).apply()
        eqOn = prefs.getBoolean("eq_on", true); isoOn = prefs.getBoolean("iso_on", true)
        val doubleMidDefaultApplied = prefs.getBoolean("double_mid_default_v1", false)
        eqDoubleMid = if (doubleMidDefaultApplied) prefs.getBoolean("eq_double_mid", true) else true
        if (!doubleMidDefaultApplied) prefs.edit().putBoolean("double_mid_default_v1", true).putBoolean("eq_double_mid", true).apply()
        // Keep the filter section enabled at every app start, regardless of
        // an OFF value saved by an older build/session.
        filtersOn = prefs.getBoolean("filters_on", true)
        filterControlOn[0] = prefs.getBoolean("filter_control_0", true)
        filterControlOn[1] = prefs.getBoolean("filter_control_1", true)
        gain = prefs.getFloat("gain", 0f).coerceIn(-12f,12f)
        for (i in 0..2) {
            eq[i] = prefs.getFloat("eq_$i", 0f).coerceIn(-14f,14f)
            iso[i] = prefs.getFloat("iso_$i", 0f).coerceIn(-24f,24f)
        }
        eq[3] = prefs.getFloat("eq_3", 0f).coerceIn(-14f,14f)
        filters[0] = prefs.getFloat("hpf", 0f).coerceIn(0f,1f); filters[1] = 0f
        resonance = prefs.getFloat("resonance", 0f).coerceIn(0f,1f)
        for(i in 0..3){previousEq[i]=eq[i];sectionPreviousEq[i]=eq[i]}
        for(i in 0..2){previousIso[i]=iso[i];sectionPreviousIso[i]=iso[i]}
        previousFilters[0]=filters[0];previousFilters[1]=filters[1];previousFilters[2]=resonance
        sectionPreviousFilters[0]=filters[0];sectionPreviousFilters[1]=filters[1];sectionPreviousFilters[2]=resonance
        for (i in 0..3) eqControlOn[i] = prefs.getBoolean("eq_control_$i", true)
        for (i in 0..2) isoControlOn[i] = prefs.getBoolean("iso_control_$i", true)
        for (i in 0..1) filterControlOn[i] = prefs.getBoolean("filter_control_$i", true)
        for (key in modes.keys) modes[key] = prefs.getBoolean("mode_$key", false)
        for(i in 0..3){
            previousEq[i]=prefs.getFloat("previous_eq_$i",eq[i])
            sectionPreviousEq[i]=prefs.getFloat("section_previous_eq_$i",eq[i])
        }
        for(i in 0..2){
            previousIso[i]=prefs.getFloat("previous_iso_$i",iso[i])
            sectionPreviousIso[i]=prefs.getFloat("section_previous_iso_$i",iso[i])
        }
        if (isoLimiterOn) {
            for (i in 0..2) {
                val ceiling = if (i == 0) 0f else 6f
                iso[i] = iso[i].coerceIn(-24f, ceiling)
                previousIso[i] = previousIso[i].coerceIn(-24f, ceiling)
                sectionPreviousIso[i] = sectionPreviousIso[i].coerceIn(-24f, ceiling)
            }
        }
        previousFilters[0]=prefs.getFloat("previous_hpf",filters[0])
        previousFilters[1]=0f
        previousFilters[2]=prefs.getFloat("previous_resonance",resonance)
        sectionPreviousFilters[0]=prefs.getFloat("section_previous_hpf",filters[0])
        sectionPreviousFilters[1]=0f
        sectionPreviousFilters[2]=prefs.getFloat("section_previous_resonance",resonance)
        val filterRotaryDefaultApplied = prefs.getBoolean("filter_rotary_default_v1", false)
        if (!filterRotaryDefaultApplied) {
            modes["FILTERS"] = false
            prefs.edit().putBoolean("mode_FILTERS", false).putBoolean("filter_rotary_default_v1", true).apply()
        }
        // Startup defaults apply only to a genuinely new app session. If Android
        // recreates the process after suspending/killing the app in background,
        // restore the last mixer state instead of resetting it to defaults.
        // Use the Android task ID to distinguish a genuinely new app launch
        // (the user closed/removed the previous task) from Android restoring
        // the same task after background process reclamation.
        val previousTaskId = prefs.getInt("session_task_id", -1)
        val isNewTask = previousTaskId != -1 && previousTaskId != taskId
        val returningFromBackground = prefs.getBoolean("session_in_background", false) && !isNewTask
        val freshAppLaunch = savedInstanceState == null && !returningFromBackground
        if (defaultSettingsOnStart && freshAppLaunch) applyStartupDefaults()
        // ISOLATOR always starts flat on a fresh app launch, independently of
        // the general startup-defaults option. Background/process restoration
        // keeps the live mixer values unchanged.
        if (freshAppLaunch) {
            for (i in 0..2) {
                iso[i] = 0f
                previousIso[i] = 0f
                sectionPreviousIso[i] = 0f
            }
            save()
        }
        prefs.edit().putInt("session_task_id", taskId).putBoolean("session_in_background", false).apply()
        try {
            buildUi()
            connectAudio()
        } catch (t: Throwable) {
            android.util.Log.e("FREQUALIZER_STARTUP", "Startup failed", t)
            val detail = buildString {
                append(t.javaClass.name)
                append(": ")
                append(t.message ?: "(nessun messaggio)")
                append("\n\n")
                append(t.stackTrace.take(12).joinToString("\n"))
            }
            android.app.AlertDialog.Builder(this)
                .setTitle("ERRORE AVVIO FREQUALIZER")
                .setMessage(detail)
                .setPositiveButton("OK", null)
                .setCancelable(false)
                .show()
        }
    }

    override fun onPause() {
        if (captureProjection != null || captureNeeded()) {
            captureDiag("ACTIVITY onPause; projectionPresent=${captureProjection != null} captureRunning=$captureRunning needed=${captureNeeded()} finishing=$isFinishing changingConfig=$isChangingConfigurations taskId=$taskId config=${captureConfigSummary()}")
        }
        // Persist the live mixer and mark the session as backgrounded. If Android
        // later reclaims the process for battery/memory management, the next
        // Activity instance knows to restore the saved controls, not startup defaults.
        save()
        prefs.edit().putBoolean("session_in_background", true).apply()
        super.onPause()
    }

    override fun onStop() {
        if (captureProjection != null || captureNeeded()) {
            captureDiag("ACTIVITY onStop; projectionPresent=${captureProjection != null} captureRunning=$captureRunning needed=${captureNeeded()} finishing=$isFinishing changingConfig=$isChangingConfigurations taskId=$taskId config=${captureConfigSummary()}")
        }
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        captureDiag("ACTIVITY onConfigurationChanged; config=${captureConfigSummary()}")
        val w = newConfig.screenWidthDp
        val h = newConfig.screenHeightDp
        val old=lastUiConfiguration
        val nextPhone=if(w>0 && h>0) min(w,h)<600 else phonePortrait
        val nextWide=if(w>0 && h>0) w>h else wideLayout
        // System inset / same-orientation configuration notifications must not
        // reconstruct the entire Designer tree. Real orientation, density,
        // typography and layout-profile changes still rebuild as before.
        val profileChanged=old==null || nextPhone!=phonePortrait || nextWide!=wideLayout ||
            old.orientation!=newConfig.orientation || old.densityDpi!=newConfig.densityDpi ||
            old.fontScale!=newConfig.fontScale || old.layoutDirection!=newConfig.layoutDirection ||
            old.uiMode!=newConfig.uiMode || (old.smallestScreenWidthDp<600)!=(newConfig.smallestScreenWidthDp<600)
        if(profileChanged || !::container.isInitialized) {
            phonePortrait=nextPhone
            wideLayout=nextWide
            lastWindowWidthPx=0
            buildUi("configuration-profile")
        } else {
            captureDiag("UI CONFIG retained generation=$uiGeneration; same profile")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Android recreates this Activity on rotation. Persist the live mixer
        // values before teardown so the next orientation restores the exact state.
        save()
        super.onSaveInstanceState(outState)
    }

    private fun applyStartupDefaults(){
        for(i in 0..3){eq[i]=0f;previousEq[i]=0f;sectionPreviousEq[i]=0f}
        for(i in 0..2){iso[i]=0f;previousIso[i]=0f;sectionPreviousIso[i]=0f}
        filters[0]=0f;filters[1]=0f;resonance=0f
        reverbMix=0
        for(i in 0..2){previousFilters[i]=0f;sectionPreviousFilters[i]=0f}
        gain=0f;compMakeup=0f;compressorOn=false
        bassBoost=0f;loudness=0f;bassBoostOn=false;loudnessOn=false
    }

    private fun dp(v:Int)= (v*resources.displayMetrics.density*phoneUiScale).roundToInt()
    private fun windowHeightDp():Float {
        if (::container.isInitialized && container.height > 0) return container.height / resources.displayMetrics.density
        val h=resources.configuration.screenHeightDp
        return if(h>0)h.toFloat() else resources.displayMetrics.heightPixels/resources.displayMetrics.density
    }
    private fun dialHeight():Int {
        val h=windowHeightDp()
        // Keep the tablet's original dial geometry on landscape phones too;
        // the complete interface is then uniformly scaled to the phone window.
        val value=when {
            wideLayout -> 168
            phonePortrait -> (((h-64f)/2f)-104f).roundToInt().coerceIn(40,148)
            else -> 116
        }
        return dp(value)
    }

    // Measure nested vertical stacks as well as their parent rows. This catches
    // overflow inside MASTER's compact 2x2 controls, not just the outer quadrant.
    private fun requiredContentHeight(view: View): Int {
        val group = view as? ViewGroup ?: return view.measuredHeight
        val vertical = group is LinearLayout && group.orientation == LinearLayout.VERTICAL
        var childrenExtent = 0
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            val lp = child.layoutParams as? ViewGroup.MarginLayoutParams
            val extent = requiredContentHeight(child) + (lp?.topMargin ?: 0) + (lp?.bottomMargin ?: 0)
            childrenExtent = if (vertical) childrenExtent + extent else max(childrenExtent, extent)
        }
        val nested = view.paddingTop + view.paddingBottom + childrenExtent
        return max(view.measuredHeight, nested)
    }

    // Uniformly fit all four sections to the measured window. The scale is only
    // applied when a nested section would otherwise overflow; normal tablet
    // landscape therefore keeps its original geometry. Also handles pop-up resizing.
    private fun fitUiToWindow() {
        if (!::root.isInitialized || !::container.isInitialized || container.width <= 0 || container.height <= 0) return
        var scale = 1f
        // Tablet portrait uses weighted section rows sized to the available
        // window. The recursive intrinsic-height estimate double-counts those
        // weighted children and used to shrink the entire interface, leaving
        // unused space at the bottom. Keep native scale in this orientation.
        val tabletPortraitLayout = !phonePortrait && !wideLayout
        if (!tabletPortraitLayout) {
            for (section in sections.values) {
                if (section.height <= 0) continue
                val required = requiredContentHeight(section)
                if (required > 0) scale = min(scale, section.height.toFloat() / required.toFloat())
            }
            scale = scale.coerceAtMost(1f).coerceAtLeast(0.1f)
        }
        root.pivotX = 0f
        root.pivotY = 0f
        root.scaleX = scale
        root.scaleY = scale
        root.translationX = (container.width - root.width * scale) / 2f
        root.translationY = 0f
    }

    private fun label(t:String, size:Float=11f, color:Int=Color.LTGRAY)=TextView(this).apply {
        text=t; textSize=size*phoneUiScale; setTextColor(color); gravity=Gravity.CENTER; letterSpacing=.08f
    }
    private fun sectionLabel(t:String, size:Float, color:Int)=label(t,size,color).apply {
        setTypeface(typeface, Typeface.BOLD)
    }
    private fun button(t:String, action:()->Unit)=Button(this).apply { text=t; setOnClickListener { action() } }
    private fun redButton(t:String, active:Boolean=true, action:()->Unit)=Button(this).apply { text=t; textSize=10f; setTextColor(Color.WHITE); backgroundTintList=ColorStateList.valueOf(if(active) Color.rgb(190,35,42) else Color.rgb(105,35,40)); setOnClickListener { action() } }
    private fun circleAction(symbol:String, diameter:Int, action:()->Unit):View = TextView(this).apply {
        text=symbol; textSize=(if(diameter>=48)16f else 11f)*phoneUiScale; setTextColor(Color.WHITE)
        gravity=Gravity.CENTER; contentDescription=when(symbol){"F"->"Flat";"0"->"Reset";else->"Return"}
        background=android.graphics.drawable.GradientDrawable().apply {
            shape=android.graphics.drawable.GradientDrawable.OVAL
            setColor(colorButtons); setStroke(dp(1),Color.rgb(255,235,100))
        }
        setTextColor(Color.BLACK)
        setOnClickListener{action()}
    }

    private fun roundAction(symbol:String, caption:String, active:Boolean=true, action:()->Unit):View {
        val narrowPhone = phonePortrait && !wideLayout
        return LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
            val dot=TextView(this@MainActivity).apply {
                text=symbol;gravity=Gravity.CENTER;textSize=(if(symbol=="F")9f else 11f)*phoneUiScale
                setTextColor(Color.WHITE)
                background=android.graphics.drawable.GradientDrawable().apply {
                    shape=android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if(active)Color.rgb(25,150,65) else Color.rgb(190,35,42))
                    setStroke(dp(1),if(active)Color.rgb(100,230,130) else Color.rgb(245,100,105))
                }
                setOnClickListener { action() }
            }
            addView(dot,LinearLayout.LayoutParams(dp(if(narrowPhone)18 else 26),dp(if(narrowPhone)20 else 24)))
            val txt=TextView(this@MainActivity).apply {
                text=caption;textSize=(if(narrowPhone)8f else 9f)*phoneUiScale;setTextColor(Color.WHITE);gravity=Gravity.CENTER_VERTICAL
                setPadding(dp(if(narrowPhone)3 else 5),0,dp(2),0);setOnClickListener { action() }
            }
            addView(txt,LinearLayout.LayoutParams(-2,dp(24)))
        }
    }
    private fun gearButton():View = object : View(this) {
        private val gearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorOptions; style = Paint.Style.FILL }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val outer = min(width, height) * 0.43f
            val root = outer * 0.76f
            val path = android.graphics.Path()
            for (i in 0 until 32) {
                val radius = if (i % 4 == 0 || i % 4 == 1) outer else root
                val angle = Math.toRadians((-90.0 + i * 360.0 / 32.0))
                val x = cx + cos(angle).toFloat() * radius
                val y = cy + sin(angle).toFloat() * radius
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, gearPaint)
            gearPaint.color = bg
            canvas.drawCircle(cx, cy, outer * 0.37f, gearPaint)
            gearPaint.color = colorOptions
            canvas.drawCircle(cx, cy, outer * 0.17f, gearPaint)
        }
        init {
            contentDescription = "Impostazioni"
            setOnClickListener { showOptions() }
            setOnLongClickListener {
                freeLayoutHost?.let { host ->
                    host.setEditMode(!host.isEditMode())
                    Toast.makeText(
                        this@MainActivity,
                        if (host.isEditMode()) "LAYOUT DESIGNER: seleziona gli elementi e usa i comandi laterali per spostarli e ridimensionarli"
                        else "MODALITÀ LAYOUT DISATTIVATA",
                        Toast.LENGTH_LONG
                    ).show()
                }
                true
            }
        }
    }

    private fun appPowerControl():Button = Button(this).apply {
        fun paintState(){
            text=if(appEnabled)"● ON" else "● OFF"
            backgroundTintList=ColorStateList.valueOf(if(appEnabled)Color.rgb(25,150,65) else Color.rgb(190,35,42))
        }
        textSize=11f*phoneUiScale;isAllCaps=false;setTextColor(Color.WHITE);minHeight=dp(30);minimumHeight=dp(30)
        setPadding(dp(3),0,dp(3),0);paintState();contentDescription="Interruttore generale audio"
        setOnClickListener { appEnabled=!appEnabled;paintState();save();scheduleUpdate() }
    }

    private fun save() {
        prefs.edit().putBoolean("app_enabled",appEnabled).putBoolean("mini",compact).putInt("master_mode",masterMode).putFloat("bass_boost",bassBoost).putFloat("loudness",loudness).putBoolean("bass_boost_on",bassBoostOn).putBoolean("loudness_on",loudnessOn).putFloat("previous_bass_boost",previousBassBoost).putFloat("previous_loudness",previousLoudness).putBoolean("limiter",limiterOn).putBoolean("isolator_limiter",isoLimiterOn).putBoolean("mouse_wheel_adjust_on",mouseWheelAdjustOn).putFloat("mouse_wheel_sensitivity",mouseWheelSensitivity)
            .putBoolean("compressor_on",compressorOn).putFloat("comp_threshold",compThreshold).putFloat("comp_ratio",compRatio).putFloat("comp_attack",compAttack).putFloat("comp_release",compRelease).putFloat("comp_makeup",compMakeup)
            .putInt("color_eq",colorEq).putInt("color_iso",colorIso).putInt("color_filters",colorFilters).putInt("color_master",colorMaster).putInt("color_reverb",colorReverb).putInt("color_delay",colorDelay).putInt("color_buttons",colorButtons).putInt("color_background",colorBackground).putInt("color_titles",colorTitles).putInt("color_options",colorOptions)
            .putBoolean("eq_on",eqOn).putBoolean("iso_on",isoOn).putBoolean("filters_on",filtersOn).putFloat("gain",gain).putFloat("ui_scale",uiScale)
            .putBoolean("default_settings_on_start",defaultSettingsOnStart)
            .putBoolean("reverb_on",reverbOn).putInt("reverb_fade_ms",reverbFadeMs).putInt("reverb_mix",reverbMix).putInt("reverb_size_t2",reverbSize).putInt("reverb_beat_percent",reverbBeatPercent).putInt("reverb_feedback",reverbFeedbackPercent).putInt("reverb_color",reverbColorPercent).putInt("reverb_hp_hz",reverbHpHz).putInt("reverb_lp_hz",reverbLpHz).putInt("reverb_delay_mix",delayMix).putInt("beat_fx_delay_feedback",delayFeedbackPercent).putInt("beat_fx_send_tone_v10",delayTonePercent).putInt("beat_fx_historical_bands",historicalFxBands).putBoolean("reverb_low_enabled",reverbLowEnabled).putBoolean("reverb_mid_enabled",reverbMidEnabled).putBoolean("reverb_high_enabled",reverbHighEnabled).putFloat("reverb_delay_bpm",delayBpm).putFloat("reverb_delay_tap_bpm",delayTapBpm).putFloat("reverb_delay_bpm_correction",delayBpmCorrection).putBoolean("auto_bpm_enabled",autoBpmEnabled).putBoolean("dub_delay_on",delayOn).putInt("dub_delay_fade_ms",delayFadeMs).putInt("dub_delay_division",delayDivision).putInt("dub_delay_mode",delayMode).putInt("beat_fx_selected",selectedBeatFx).putBoolean("dub_delay_manual_mode",delayManualMode).putFloat("dub_delay_continuous_time_percent",delayManualTimePercent)
            .apply {
                for(i in 0..2){putFloat("eq_$i",eq[i]);putFloat("iso_$i",iso[i])}
                putFloat("eq_3",eq[3]).putBoolean("eq_double_mid",eqDoubleMid)
                putFloat("hpf",filters[0]);putFloat("resonance",resonance)
                                for(i in 0..2){putBoolean("eq_control_$i",eqControlOn[i]);putBoolean("iso_control_$i",isoControlOn[i])}
                for(i in 0..1)putBoolean("filter_control_$i",filterControlOn[i])
                for(i in 0..3){putFloat("previous_eq_$i",previousEq[i]);putFloat("section_previous_eq_$i",sectionPreviousEq[i])}
                for(i in 0..2){putFloat("previous_iso_$i",previousIso[i]);putFloat("section_previous_iso_$i",sectionPreviousIso[i])}
                putFloat("previous_hpf",previousFilters[0]).putFloat("previous_resonance",previousFilters[2])
                putFloat("section_previous_hpf",sectionPreviousFilters[0]).putFloat("section_previous_resonance",sectionPreviousFilters[2])
                modes.forEach{(k,v)->putBoolean("mode_$k",v)}
                // FX phase trims are intentionally not persisted across app restarts.
            }.apply()
    }

    // Active BPM always green, independent of view construction or refresh.
    private fun bpmButtonBackground(): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            cornerRadius=dp(6).toFloat()
            setColor(if(bpmAnalyzerOn) Color.rgb(38,105,70) else Color.rgb(55,62,72))
            setStroke(dp(1),if(bpmAnalyzerOn) Color.rgb(125,245,155) else colorDelay)
        }
    private fun paintBpmState() {
        bpmButton?.text=if(bpmAnalyzerOn) "BPM STOP" else "BPM START"
        bpmButton?.background=bpmButtonBackground()
    }
    private fun buildUi(reason:String="explicit") {
        lastUiConfiguration=Configuration(resources.configuration)
        resizeRebuild?.let { handler.removeCallbacks(it) }
        resizeRebuild=null
        layoutRebuildPending=false
        uiGeneration++
        captureDiag("UI REBUILD reason=$reason generation=$uiGeneration running=$captureRunning bpm=$bpmAnalyzerOn delay=$delayOn mode=$delayMode div=$delayDivision mix=$delayMix fb=$delayFeedbackPercent tone=$delayTonePercent")
        // Preserve the live Designer geometry before rebuilding the Android view tree.
        // The next host restores placements by stable source-tree IDs.
        freeLayoutHost?.saveProfile()
        bandUiRefreshers.clear()
        isolatorUiRefreshers.clear()
        masterUiRefreshers.clear()
        val compactPhone = phonePortrait && !wideLayout
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(if(compactPhone)3 else 8),dp(if(compactPhone)1 else 4),dp(if(compactPhone)3 else 8),dp(if(compactPhone)1 else 4));setBackgroundColor(bg);clipChildren=false;clipToPadding=false}
        val titleBar=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
        titleBar.addView(appPowerControl(),LinearLayout.LayoutParams(dp(if(compactPhone)72 else 82),dp(if(compactPhone)30 else 36)).apply{rightMargin=dp(5)})
        val bpmPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(2), 0, dp(2), 0)
        }
        bpmButton = TextView(this).apply {
            text = if (bpmAnalyzerOn) "BPM STOP" else "BPM START"
            textSize = if (compactPhone) 8f else 10f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = bpmButtonBackground()
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener { if (bpmAnalyzerOn) stopBpmAnalyzer() else startBpmAnalyzer() }
        }
        bpmPanel.addView(bpmButton, LinearLayout.LayoutParams(dp(if(compactPhone)76 else 90), dp(if(compactPhone)30 else 36)))
        bpmReadout = label("— BPM", if (compactPhone) 8f else 10f, Color.WHITE)
        bpmPanel.addView(bpmReadout, LinearLayout.LayoutParams(0, -1, 1f))
        bpmBeat = label("●", 22f, Color.rgb(75,85,95)).apply { includeFontPadding = false }
        titleBar.addView(bpmPanel, LinearLayout.LayoutParams(0, dp(if(compactPhone)34 else 40), 1f))
        titleBar.addView(gearButton(),LinearLayout.LayoutParams(dp(54),dp(if(compactPhone)36 else 42)).apply{leftMargin=dp(5)})
        root.addView(titleBar)
        content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;clipChildren=false;clipToPadding=false}
        // Tutte le sezioni restano nella stessa schermata: nessuno scrolling.
        root.addView(content,LinearLayout.LayoutParams(-1,0,1f))
        sections.clear()
        // Tablet portrait gets a dedicated vertical composition. Landscape and phone
        // layouts retain the established four-quadrant structure unchanged.
        if (!phonePortrait && !wideLayout) {
            val upper = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
            }
            val middle = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
            }
            val fxHost = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                clipChildren = false
                clipToPadding = false
            }
            // EQ + Isolator share the upper band; FILTER + MASTER form a compact
            // middle strip; REVERB + DELAY get the full width in the lower band.
            content.addView(upper, LinearLayout.LayoutParams(-1, 0, 0.34f))
            content.addView(middle, LinearLayout.LayoutParams(-1, 0, 0.36f))
            content.addView(fxHost, LinearLayout.LayoutParams(-1, 0, 0.30f))
            addSection("EQ", "EQ", eq, -14f..14f, { eqOn }, upper)
            addSection("ISOLATOR", "ISOLATOR", iso, -24f..24f, { isoOn }, upper)
            addFilterSection(middle)
            addGainSection(middle)
            addEffectsSection(fxHost)
        } else if (!phonePortrait && wideLayout) {
            // Tablet landscape: EQ/ISOLATOR builders remain unchanged; FILTER keeps only its dials.
            val upper=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;clipChildren=false;clipToPadding=false}
            val lower=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;clipChildren=false;clipToPadding=false}
            content.addView(upper,LinearLayout.LayoutParams(-1,0,0.94f))
            content.addView(lower,LinearLayout.LayoutParams(-1,0,1.06f))
            addSection("EQ","EQ",eq,-14f..14f,{eqOn},upper)
            addSection("ISOLATOR","ISOLATOR",iso,-24f..24f,{isoOn},upper)
            val filterHost=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;clipChildren=false;clipToPadding=false}
            lower.addView(filterHost,LinearLayout.LayoutParams(0,-1,0.20f))
            addFilterSection(filterHost)
            addEffectsSection(lower)
        } else {
            // Existing non-landscape composition.
            val upper=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;clipChildren=false;clipToPadding=false}
            val lower=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;clipChildren=false;clipToPadding=false}
            content.addView(upper,LinearLayout.LayoutParams(-1,0,0.94f))
            content.addView(lower,LinearLayout.LayoutParams(-1,0,1.06f))
            addSection("EQ","EQ",eq,-14f..14f,{eqOn},upper)
            addSection("ISOLATOR","ISOLATOR",iso,-24f..24f,{isoOn},upper)
            val lowerLeft=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;clipChildren=false;clipToPadding=false}
            lower.addView(lowerLeft,LinearLayout.LayoutParams(0,-1,1f))
            addFilterSection(lowerLeft)
            addGainSection(lowerLeft)
            addEffectsSection(lower)
        }
        status=label("Connecting audio engine…",if(compactPhone)7f else 9f)
        root.addView(status,LinearLayout.LayoutParams(-1,dp(if(compactPhone)13 else 18)))
        container=FrameLayout(this).apply{clipChildren=false;clipToPadding=false}
        container.addView(root,FrameLayout.LayoutParams(-1,-1,Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val configuration = resources.configuration
        val layoutProfile = UiLayoutProfile.detect(
            configuration.smallestScreenWidthDp,
            configuration.screenWidthDp,
            configuration.screenHeightDp
        )
        // Precarica i due layout tablet del progetto definitivo solo nei profili ancora vuoti.
        // I layout già salvati dall'utente non vengono mai sovrascritti.
        seedDefaultTabletLayoutsIfNeeded()
        restorePhaseFaderGeometryOnce()
        val freeHost = FreeLayoutHost(this, layoutProfile, uiLayoutProfileStore)
        freeLayoutHost = freeHost
        freeHost.setProjectActions(
            onExport = { launchLayoutProjectExport() },
            onImport = { launchLayoutProjectImport() }
        )
        container.addView(freeHost, FrameLayout.LayoutParams(-1,-1,Gravity.TOP or Gravity.START))
        setContentView(container)
        // Ignore callbacks from detached view trees.
        val currentContainer=container
        container.addOnLayoutChangeListener { view,_,_,_,_,_,_,_,_ ->
            if(view !== container || view !== currentContainer) return@addOnLayoutChangeListener
            if (view.width > 0 && view.height > 0) {
                val newWide = view.width > view.height
                val density = resources.displayMetrics.density
                val newPhone = min(view.width,view.height) / density < 600f
                val newPhoneScale = if(newPhone && newWide) min((view.width/density)/1280f,(view.height/density)/800f).coerceIn(0.42f,1f) else 1f
                val scaleChanged = abs(newPhoneScale-phoneUiScale) > 0.01f
                val resized = lastWindowWidthPx > 0 &&
                    (abs(view.width-lastWindowWidthPx) > dp(12) || abs(view.height-lastWindowHeightPx) > dp(12))
                if(resized)captureDiag("UI WINDOW generation=$uiGeneration old=${lastWindowWidthPx}x${lastWindowHeightPx} new=${view.width}x${view.height}")
                lastWindowWidthPx=view.width
                lastWindowHeightPx=view.height
                if (newWide != wideLayout || newPhone != phonePortrait || resized || scaleChanged || layoutRebuildPending) {
                    resizeRebuild?.let { handler.removeCallbacks(it) }
                    layoutRebuildPending=true
                    val nextWidth=view.width
                    val nextHeight=view.height
                    val rebuild=Runnable {
                        layoutRebuildPending=false
                        resizeRebuild=null
                        if(container !== currentContainer || currentContainer.width!=nextWidth || currentContainer.height!=nextHeight) return@Runnable
                        // Same-profile system bar/inset changes are handled
                        // by the existing host, with live knobs intact.
                        if(newWide!=wideLayout || newPhone!=phonePortrait || abs(newPhoneScale-phoneUiScale)>0.01f) {
                            phoneUiScale=newPhoneScale
                            wideLayout=newWide
                            phonePortrait=newPhone
                            buildUi("window-profile")
                        } else fitUiToWindow()
                    }
                    resizeRebuild=rebuild
                    handler.postDelayed(rebuild,350L)
                } else fitUiToWindow()
            }
        }
        root.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> fitUiToWindow() }
        // First lay out the reference composition, then detach its individual
        // controls into the full-window free host. The legacy rows/sections are
        // used only to calculate initial positions and are removed afterwards.
        val currentRoot=root
        currentContainer.post {
            if(container !== currentContainer || root !== currentRoot) return@post
            currentRoot.post {
                if(container !== currentContainer || root !== currentRoot) return@post
                fitUiToWindow()
                freeHost.post {
                    if (container === currentContainer && root === currentRoot && currentRoot.parent === currentContainer && freeHost.parent === currentContainer) {
                        freeHost.adoptLaidOutTree(currentRoot, currentRoot.scaleX.coerceAtLeast(0.01f))
                        // Apply the same stable-ID migration used by manual JSON import,
                        // but only after every live control (including all Beat keyboard
                        // keys) has been adopted into the host. This makes first-launch
                        // preload identical to re-importing the exact same project.
                        freeHost.reloadProfile()
                        currentContainer.removeView(currentRoot)
                        freeHost.bringToFront()
                        captureDiag("UI ADOPT generation=$uiGeneration reason=$reason")
                    }
                }
            }
        }
    }

    private fun scheduleFxSave() {
        handler.removeCallbacks(saveUpdate)
        handler.postDelayed(saveUpdate, 220L)
    }

    private fun scheduleUpdate() {
        // Update DSP at display cadence; persist settings off the hot interaction path.
        // Give audio parameter changes priority over UI work and persistence.
        dspHandler.removeCallbacks(dspUpdate)
        dspHandler.postAtFrontOfQueue(dspUpdate)
        handler.removeCallbacks(saveUpdate)
        handler.postDelayed(saveUpdate, 220L)
    }

    private fun addSection(key:String,title:String,values:FloatArray,range:ClosedFloatingPointRange<Float>,enabled:()->Boolean,parent:LinearLayout=content) {
        val active = if(key=="EQ") eqControlOn else isoControlOn
        val sectionAccent = accentFor(key)
        val compactHeader = phonePortrait && !wideLayout
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.TOP;setPadding(dp(if(compactHeader)1 else 4),dp(if(compactHeader)1 else 4),dp(if(compactHeader)1 else 4),dp(1))}
        val actionReturnSize=if(compactHeader)18 else 42
        val actionFlatSize=if(compactHeader)22 else 56
        val actionGap=if(compactHeader)1 else 8
        val actionHeight=if(compactHeader)24 else 58
        box.addView(sectionLabel(title,if(compactHeader)11f else 13f,titleTint(sectionAccent)),LinearLayout.LayoutParams(-1,dp(if(compactHeader)24 else 32)).apply { gravity=Gravity.CENTER_HORIZONTAL })
        val header=LinearLayout(this).apply{orientation=if(compactHeader)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
        val headerControls=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
        box.addView(header)
        // In tablet portrait, stack LOW / MID / HIGH as full-width mixer strips.
        // Phone layouts keep their compact three-column arrangement.
        val useVerticalRows=!wideLayout
        // Size portrait strips from their actual count: EQ has four rows in
        // double-mid mode, while the Isolator has three. This prevents the last
        // strip from being clipped by the quadrant boundary.
        val indices = if(key=="EQ" && eqDoubleMid) listOf(2,3,1,0) else listOf(2,1,0)
        // Tablet portrait uses measured, weighted rows instead of guessed dp heights.
        // Every band receives exactly the same share of the real section height.
        val verticalRowHeight = ((windowHeightDp()*0.35f-76f)/indices.size).roundToInt().coerceIn(48,112)
        val verticalDialHeight = if(useVerticalRows) dp(verticalRowHeight) else dialHeight()
        val row=LinearLayout(this).apply{orientation=if(useVerticalRows)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL;gravity=Gravity.CENTER;weightSum=if(useVerticalRows)0f else if(key=="EQ" && eqDoubleMid)4f else 3f}
        val names = if(key=="EQ" && eqDoubleMid) listOf("HIGH","MID HIGH","MID LOW","LOW") else listOf("HIGH","MID","LOW")
        for(pos in indices.indices){
            val i=indices[pos]
            val bandCeiling = if (key == "ISOLATOR" && isoLimiterOn) (if (i == 0) 0f else 6f) else range.endInclusive
            val bandRange = range.start..bandCeiling
            val col=LinearLayout(this).apply{orientation=if(useVerticalRows)LinearLayout.HORIZONTAL else LinearLayout.VERTICAL;gravity=Gravity.CENTER}
            val vLabel=label("${names[pos]}  ${fmt(values[i])} dB", if(compactHeader && key=="EQ" && eqDoubleMid)7f else if(compactHeader)8.5f else if(compact)10f else 12f,Color.WHITE)
            val controlHeader=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            if(useVerticalRows) vLabel.gravity=Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
            controlHeader.addView(vLabel,if(useVerticalRows)LinearLayout.LayoutParams(0,-1,1f) else LinearLayout.LayoutParams(0,dp(if(compactHeader)19 else 28),1f))
            val controlRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
            if(modes[key]==true) {
                val seekHalf=(max(abs(bandRange.start),abs(bandRange.endInclusive))*10f).roundToInt().coerceAtLeast(1)
                val seek=SeekBar(this).apply{
                    max=seekHalf*2
                    progress=if(values[i]<=0f) {
                        (seekHalf + values[i]/abs(bandRange.start).coerceAtLeast(0.0001f)*seekHalf).roundToInt()
                    } else {
                        (seekHalf + values[i]/bandRange.endInclusive.coerceAtLeast(0.0001f)*seekHalf).roundToInt()
                    }.coerceIn(0,max)
                    isEnabled=active[i]
                    setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                        override fun onProgressChanged(s:SeekBar?,p:Int,user:Boolean){
                            if(user){
                                values[i]=if(p<=seekHalf) bandRange.start+(p.toFloat()/seekHalf)*(0f-bandRange.start)
                                    else ((p-seekHalf).toFloat()/seekHalf)*bandRange.endInclusive
                                values[i]=values[i].coerceIn(bandRange.start,bandRange.endInclusive)
                                vLabel.text="${names[pos]}  ${fmt(values[i])} dB"
                                scheduleUpdate()
                            }
                        }
                        override fun onStartTrackingTouch(s:SeekBar?){if(key=="EQ")previousEq[i]=values[i] else previousIso[i]=values[i]}
                        override fun onStopTrackingTouch(s:SeekBar?){scheduleUpdate()}
                    })
                }
                bandUiRefreshers.add {
                    seek.progress = if (values[i] <= 0f) {
                        (seekHalf + values[i] / abs(bandRange.start).coerceAtLeast(0.0001f) * seekHalf).roundToInt()
                    } else {
                        (seekHalf + values[i] / bandRange.endInclusive.coerceAtLeast(0.0001f) * seekHalf).roundToInt()
                    }.coerceIn(0, seek.max)
                    seek.isEnabled = active[i]
                    vLabel.text = "${names[pos]}  ${fmt(values[i])} dB"
                }
                controlRow.addView(seek,LinearLayout.LayoutParams(0,dp(48),1f))
            } else {
                val knob=RotaryControl(this,names[pos],values[i],bandRange.start,bandRange.endInclusive,sectionAccent,{v->values[i]=v.coerceIn(bandRange.start,bandRange.endInclusive);vLabel.text="${names[pos]}  ${fmt(values[i])} dB";scheduleUpdate()},{fmt(values[i])+" dB"},onStart={if(key=="EQ")previousEq[i]=values[i] else previousIso[i]=values[i]},wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f},portraitDialFit=false,bottomTextLift=0f,spaciousText=false,labelScale=1f,zeroCentered=key=="ISOLATOR")
                knob.isEnabled=active[i]
                // In portrait each dial occupies the same flexible column; the
                // control measures itself from its row, never from a guessed width.
                val knobParams = if(useVerticalRows) LinearLayout.LayoutParams(-1,-1) else LinearLayout.LayoutParams(-1,verticalDialHeight)
                controlRow.addView(knob,knobParams)
                bandUiRefreshers.add {
                    knob.setValueExternally(values[i])
                    knob.isEnabled = active[i]
                    vLabel.text = "${names[pos]}  ${fmt(values[i])} dB"
                }
                if (key == "ISOLATOR") {
                    isolatorUiRefreshers.add {
                        knob.setValueExternally(values[i])
                        knob.isEnabled = active[i]
                        vLabel.text = "${names[pos]}  ${fmt(values[i])} dB"
                    }
                }
            }
            col.addView(controlRow,if(useVerticalRows)LinearLayout.LayoutParams(0,-1,1f) else LinearLayout.LayoutParams(-1,dialHeight()))
            val bandActions=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER }
            val returnButton = circleAction("↶",actionReturnSize) {
                val old=if(key=="EQ")previousEq[i] else previousIso[i]
                if(key=="EQ")previousEq[i]=values[i] else previousIso[i]=values[i]
                values[i]=old.coerceIn(bandRange.start,bandRange.endInclusive); save(); refreshBandControls(); scheduleUpdate()
            }.apply { contentDescription = "$key ${names[pos]} return" }
            bandActions.addView(returnButton,LinearLayout.LayoutParams(dp(actionReturnSize),dp(actionReturnSize)).apply{rightMargin=dp(actionGap)})
            val flatButton = circleAction("F",actionFlatSize) {
                if(key=="EQ")previousEq[i]=values[i] else previousIso[i]=values[i]
                values[i]=0f
                save()
                scheduleUpdate()
                refreshBandControls()
            }.apply { contentDescription = "$key ${names[pos]} flat" }
            bandActions.addView(flatButton,LinearLayout.LayoutParams(dp(actionFlatSize),dp(actionFlatSize)))
            col.addView(bandActions,if(useVerticalRows)LinearLayout.LayoutParams(dp(actionReturnSize+actionFlatSize+actionGap),-1) else LinearLayout.LayoutParams(-1,dp(actionHeight)))
            row.addView(col,if(useVerticalRows)LinearLayout.LayoutParams(-1,0,1f) else LinearLayout.LayoutParams(0,-2,1f))
        }
        box.addView(row,if(useVerticalRows)LinearLayout.LayoutParams(-1,0,1f).apply{topMargin=dp(4)} else LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(if(compactHeader)4 else 7)})
        val sectionPower = Button(this).apply {
            fun paintState() {
                val on = if(key=="EQ") eqOn else isoOn
                text = if(on) "ON" else "OFF"
                backgroundTintList = ColorStateList.valueOf(
                    if(on) Color.rgb(25,150,65) else Color.rgb(190,35,42)
                )
            }
            textSize=(if(compactHeader)8f else 9f)*phoneUiScale; isAllCaps=false; setTextColor(Color.WHITE)
            minHeight=dp(if(compactHeader)24 else 27); minimumHeight=dp(if(compactHeader)24 else 27)
            setPadding(dp(3),0,dp(3),0)
            paintState()
            contentDescription = "$key on/off"
            setOnClickListener {
                if(key=="EQ") eqOn=!eqOn else isoOn=!isoOn
                paintState()
                save(); scheduleUpdate()
                val activeNow = if(key=="EQ") eqOn else isoOn
                status.text = if(activeNow) "$key ON" else "$key OFF"
                // Update existing controls in place; do not rebuild/reposition the screen.
                refreshBandControls()
            }
        }
        headerControls.addView(sectionPower,LinearLayout.LayoutParams(dp(if(compactHeader)38 else 48),dp(if(compactHeader)24 else 28)).apply{rightMargin=dp(5)})
        if (key == "ISOLATOR") {
            val isoLimiterButton = Button(this).apply {
                fun paintLimiter() {
                    text = if (isoLimiterOn) "LIMITER ON" else "LIMITER OFF"
                    backgroundTintList = ColorStateList.valueOf(
                        if (isoLimiterOn) Color.rgb(25,150,65) else Color.rgb(105,55,55)
                    )
                }
                textSize = (if (compactHeader) 7f else 8.5f) * phoneUiScale
                isAllCaps = false
                setTextColor(Color.WHITE)
                minWidth = 0
                minimumWidth = 0
                minHeight = dp(if (compactHeader) 24 else 27)
                minimumHeight = dp(if (compactHeader) 24 else 27)
                setPadding(dp(2), 0, dp(2), 0)
                paintLimiter()
                contentDescription = "ISOLATOR LIMITER on/off"
                setOnClickListener {
                    isoLimiterOn = !isoLimiterOn
                    if (isoLimiterOn) {
                        for (i in 0..2) {
                            val ceiling = if (i == 0) 0f else 6f
                            iso[i] = iso[i].coerceIn(-24f, ceiling)
                            previousIso[i] = previousIso[i].coerceIn(-24f, ceiling)
                            sectionPreviousIso[i] = sectionPreviousIso[i].coerceIn(-24f, ceiling)
                        }
                    }
                    save()
                    scheduleUpdate()
                    refreshUi()
                }
            }
            headerControls.addView(
                isoLimiterButton,
                LinearLayout.LayoutParams(dp(if (compactHeader) 66 else 82), dp(if (compactHeader) 24 else 28))
                    .apply { rightMargin = dp(5) }
            )
        }
        val sectionFlatButton = circleAction("F",if(compactHeader)30 else 38) {
            val previous=if(key=="EQ")sectionPreviousEq else sectionPreviousIso
            for(i in 0..(if(key=="EQ")3 else 2)){previous[i]=values[i];values[i]=0f}
            save()
            scheduleUpdate()
            if (key == "ISOLATOR") {
                isolatorUiRefreshers.forEach { refresh -> try { refresh() } catch (error: Exception) {
                    android.util.Log.w("FREQUALIZER_UI", "Isolator control refresh failed", error)
                } }
            } else refreshBandControls()
        }.apply { contentDescription = "$key flat all" }
        headerControls.addView(sectionFlatButton,LinearLayout.LayoutParams(dp(if(compactHeader)30 else 38),dp(if(compactHeader)30 else 38)))
        header.addView(headerControls,if(compactHeader)LinearLayout.LayoutParams(-1,dp(36)) else if(useVerticalRows)LinearLayout.LayoutParams(-2,dp(44)).apply { gravity=Gravity.CENTER_HORIZONTAL } else LinearLayout.LayoutParams(-1,dp(44)))
        parent.addView(box,if(parent===content) LinearLayout.LayoutParams(-1,-2) else LinearLayout.LayoutParams(0,-1,1f));sections[key]=box
    }

    private fun addFilterSection(parent:LinearLayout=content){
        val compactFilter=phonePortrait && !wideLayout
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.TOP;setPadding(dp(if(compactFilter)1 else 4),dp(4),dp(if(compactFilter)1 else 4),dp(1))}
        val accent=accentFor("FILTERS")
        val vertical=!wideLayout || (!phonePortrait && wideLayout)
        box.addView(sectionLabel("FILTER",if(compactFilter)11f else 13f,titleTint(accent)),LinearLayout.LayoutParams(-1,dp(32)))
        val row=LinearLayout(this).apply{orientation=if(vertical)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
        val names=listOf("HPF","RESONANCE")
        for(i in 0..1){
            val col=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER}
            val current=if(i==1)resonance else filters[0]
            col.addView(label(names[i],if(compactFilter)8f else 10f,Color.WHITE).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,dp(18)))
            if(modes["FILTERS"]==true){
                val seek=SeekBar(this).apply{max=100;progress=(current*100).roundToInt()
                    setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                        override fun onProgressChanged(b:SeekBar?,p:Int,user:Boolean){if(user){if(i==1)resonance=p/100f else filters[0]=p/100f;scheduleUpdate()}}
                        override fun onStartTrackingTouch(b:SeekBar?){previousFilters[i]=if(i==1)resonance else filters[0]}
                        override fun onStopTrackingTouch(b:SeekBar?){save();scheduleUpdate()}
                    })
                }
                col.addView(seek,LinearLayout.LayoutParams(-1,dp(48)))
            }else{
                val knob=RotaryControl(this,names[i],current,0f,1f,accent,{v->if(i==1)resonance=v else filters[0]=v;scheduleUpdate()},
                    {((if(i==1)resonance else filters[0])*100).roundToInt().toString()+"%"},
                    onStart={previousFilters[i]=if(i==1)resonance else filters[0]},onEnd={save()},
                    wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f},portraitDialFit=vertical)
                col.addView(knob,LinearLayout.LayoutParams(-1,if(vertical)0 else if(wideLayout)dp(210) else dialHeight(),if(vertical)1f else 0f))
            }
            row.addView(col,if(vertical)LinearLayout.LayoutParams(-1,0,1f) else LinearLayout.LayoutParams(0,-1,1f))
        }
        box.addView(row,LinearLayout.LayoutParams(-1,0,1f).apply{topMargin=dp(4)})
        parent.addView(box,if(parent===content)LinearLayout.LayoutParams(-1,-1) else LinearLayout.LayoutParams(0,-1,1f))
        sections["FILTERS"]=box
    }

    private fun addGainSection(parent:LinearLayout=content){
        val accent=accentFor("MASTER")
        val compact=phonePortrait && !wideLayout
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.TOP;setPadding(dp(if(compact)1 else 4),dp(4),dp(if(compact)1 else 4),dp(1))}
        box.addView(sectionLabel("MASTER",if(compact)11f else 13f,titleTint(accent)),LinearLayout.LayoutParams(-1,dp(if(compact)24 else 32)))
        val row=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
        val gainDial:View=if(modes["GAIN"]==true)SeekBar(this).apply{
            max=240;progress=((gain+12f)*10f).roundToInt()
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(b:SeekBar?,p:Int,user:Boolean){if(user){gain=p/10f-12f;scheduleUpdate()}}
                override fun onStartTrackingTouch(b:SeekBar?){}
                override fun onStopTrackingTouch(b:SeekBar?){save()}
            })
        }else RotaryControl(this,"GAIN",gain,-12f,12f,accent,{v->gain=v;scheduleUpdate()},{fmt(gain)+" dB"},titleInside=false,wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f})
        val compDial=RotaryControl(this,"COMP",compMakeup,0f,100f,accent,{v->compMakeup=v.coerceIn(0f,100f);scheduleUpdate()},{compMakeup.roundToInt().toString()+"%"},titleInside=false,onEnd={save()},wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f})
        val loudDial=RotaryControl(this,"LOUDNESS",loudness,0f,100f,accent,{v->loudness=v.coerceIn(0f,100f);scheduleUpdate()},{loudness.roundToInt().toString()+"%"},titleInside=false,onEnd={save()},wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f})
        val masterItemHeight=if(compact)dp(110) else -1
        row.addView(gainDial,LinearLayout.LayoutParams(0,masterItemHeight,1f))
        if(!wideLayout){
            val compColumn=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            val compToggle=roundAction("",if(compressorOn)"ON" else "OFF",compressorOn){
                compressorOn=!compressorOn;save();refreshUi();scheduleUpdate()
            }
            compColumn.addView(compDial,LinearLayout.LayoutParams(0,-1,1f))
            compColumn.addView(compToggle,LinearLayout.LayoutParams(dp(34),dp(34)).apply{leftMargin=dp(3)})
            row.addView(compColumn,LinearLayout.LayoutParams(0,masterItemHeight,1f).apply{leftMargin=dp(4);rightMargin=dp(4)})
            val loudColumn=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
            val loudToggle=roundAction("",if(loudnessOn)"ON" else "OFF",loudnessOn){
                loudnessOn=!loudnessOn;save();refreshUi();scheduleUpdate()
            }
            loudColumn.addView(loudDial,LinearLayout.LayoutParams(0,-1,1f))
            loudColumn.addView(loudToggle,LinearLayout.LayoutParams(dp(34),dp(34)).apply{leftMargin=dp(3)})
            row.addView(loudColumn,LinearLayout.LayoutParams(0,masterItemHeight,1f).apply{leftMargin=dp(4)})
        }else{
            row.addView(compDial,LinearLayout.LayoutParams(0,masterItemHeight,1f).apply{leftMargin=dp(4);rightMargin=dp(4)})
            row.addView(loudDial,LinearLayout.LayoutParams(0,masterItemHeight,1f).apply{leftMargin=dp(4)})
        }
        box.addView(row,LinearLayout.LayoutParams(-1,0,1f))
        parent.addView(box,if(parent===content)LinearLayout.LayoutParams(-1,-1) else LinearLayout.LayoutParams(0,-1,1f))
        sections["GAIN"]=box
    }

    private fun masterToneControl(
        title:String,value:Float,enabled:Boolean,setValue:(Float)->Unit,setEnabled:(Boolean)->Unit,
        remember:()->Unit,restore:()->Unit,compactActions:Boolean=false
    ):View{
        val col=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER}
        // Percentage label removed; master values remain adjustable.
        val actions=LinearLayout(this).apply{orientation=if(compactActions)LinearLayout.VERTICAL else LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
        val onAction=roundAction("",if(enabled)"ON" else "OFF",enabled){
            setEnabled(!enabled);save();refreshUi();scheduleUpdate()
        }
        val returnAction=roundAction("↶","RETURN",true){
            restore();save();refreshMasterControls();scheduleUpdate()
        }.apply { contentDescription = "$title return" }
        if(compactActions){
            actions.addView(onAction,LinearLayout.LayoutParams(-1,dp(24)).apply{bottomMargin=dp(5)})
            actions.addView(returnAction,LinearLayout.LayoutParams(-1,dp(24)))
        }else{
            actions.addView(onAction,LinearLayout.LayoutParams(-2,dp(24)).apply{rightMargin=dp(8)})
            actions.addView(returnAction,LinearLayout.LayoutParams(-2,dp(24)).apply{leftMargin=dp(8)})
        }
        col.addView(actions,LinearLayout.LayoutParams(-1,dp(if(compactActions)56 else 28)))
        val masterDial = RotaryControl(this,title,value,0f,100f,accentFor("MASTER"),{v->setValue(v);scheduleUpdate()},{if(title=="BASS BOOST")"${bassBoost.roundToInt()}%" else "${loudness.roundToInt()}%"},onStart=remember,wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f})
        col.addView(masterDial, LinearLayout.LayoutParams(-1,masterDialHeight()).apply{topMargin=dp(6)})
        masterUiRefreshers.add {
            masterDial.setValueExternally(if(title=="BASS BOOST") bassBoost else loudness)
        }
        return col
    }

    private fun masterDialHeight():Int {
        if(phonePortrait && wideLayout) return dialHeight()
        if(phonePortrait && !wideLayout){
            val section=(windowHeightDp()-64f)/2f
            val row=(section-18f)/2f
            return dp((row-64f).roundToInt().coerceIn(24,88))
        }
        // Give MASTER dials a little more vertical room so their faces sit
        // centrally in each control column without changing the four-column layout.
        return (dialHeight()*0.94f).roundToInt()
    }

    private fun masterCompControl():View{
        val col=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER}
        // Percentage label removed; COMP remains adjustable.
        val actions=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
        actions.addView(roundAction("",if(compressorOn)"ON" else "OFF",compressorOn){
            compressorOn=!compressorOn
            save()
            refreshUi()
            scheduleUpdate()
        })
        col.addView(actions,LinearLayout.LayoutParams(-1,dp(24)))
        col.addView(RotaryControl(this,"COMP",compMakeup,0f,100f,accentFor("MASTER"),{v->
            compMakeup=v.coerceIn(0f,100f)
            scheduleUpdate()
        },{"${compMakeup.roundToInt()}%"},wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f}),
            LinearLayout.LayoutParams(-1,masterDialHeight()).apply{topMargin=dp(6)})
        return col
    }

    private fun refreshMasterControls() {
        masterUiRefreshers.forEach { refresh -> try { refresh() } catch (error: Exception) {
            android.util.Log.w("FREQUALIZER_UI", "Master control refresh failed", error)
        } }
    }

    private fun refreshBandControls() {
        bandUiRefreshers.forEach { refresh -> try { refresh() } catch (error: Exception) {
            android.util.Log.w("FREQUALIZER_UI", "Band control refresh failed", error)
        } }
    }

    private fun refreshUi(){ buildUi("control-refresh") }

    private fun resetAllControls(){
        for(i in 0..3){eq[i]=0f;previousEq[i]=0f;sectionPreviousEq[i]=0f}
        for(i in 0..2){iso[i]=0f;previousIso[i]=0f;sectionPreviousIso[i]=0f}
        filters[0]=0f;filters[1]=0f;resonance=0f
        for(i in 0..2){previousFilters[i]=0f;sectionPreviousFilters[i]=0f}
        gain=0f;compMakeup=0f;compressorOn=false
        bassBoost=0f;loudness=0f;bassBoostOn=false;loudnessOn=false
        eqOn=true;isoOn=true;filtersOn=true
        for(i in 0..3)eqControlOn[i]=true
        for(i in 0..2)isoControlOn[i]=true
        for(i in 0..1)filterControlOn[i]=true
        save();refreshUi();scheduleUpdate()
    }

    private fun showColorOptions(){
        val categories=arrayOf("EQ","ISOLATOR","FILTRI","MASTER / MANOPOLE","REVERB","DELAY / ECHO","PULSANTI","SFONDO","TITOLI","OPZIONI")
        AlertDialog.Builder(this).setTitle("PERSONALIZZA COLORI")
            .setItems(categories){_,which->
                val key=arrayOf("EQ","ISOLATOR","FILTERS","MASTER","REVERB","DELAY","BUTTONS","BACKGROUND","TITLES","OPTIONS")[which]
                val names=arrayOf("Giallo oro","Azzurro","Arancione","Verde","Rosso","Viola","Bianco","Grigio","Nero","Antracite","Blu notte","Blu elettrico","Turchese","Rosa","Magenta","Verde lime","Ambra")
                val colors=intArrayOf(Color.rgb(214,179,106),Color.rgb(80,180,220),Color.rgb(230,135,70),Color.rgb(70,190,120),Color.rgb(220,70,75),Color.rgb(165,115,220),Color.WHITE,Color.rgb(105,115,130),Color.BLACK,Color.rgb(17,19,23),Color.rgb(20,30,55),Color.rgb(35,90,210),Color.rgb(35,190,180),Color.rgb(235,125,170),Color.rgb(190,55,175),Color.rgb(145,205,55),Color.rgb(235,175,45))
                val current=when(key){"EQ"->colorEq;"ISOLATOR"->colorIso;"FILTERS"->colorFilters;"MASTER"->colorMaster;"REVERB"->colorReverb;"DELAY"->colorDelay;"BUTTONS"->colorButtons;"TITLES"->colorTitles;"OPTIONS"->colorOptions;else->colorBackground}
                val selected=colors.indexOf(current).coerceAtLeast(0)
                AlertDialog.Builder(this).setTitle("COLORE • ${categories[which]}")
                    .setSingleChoiceItems(names,selected){dialog,index->
                        when(key){"EQ"->colorEq=colors[index];"ISOLATOR"->colorIso=colors[index];"FILTERS"->colorFilters=colors[index];"MASTER"->colorMaster=colors[index];"REVERB"->colorReverb=colors[index];"DELAY"->colorDelay=colors[index];"BUTTONS"->colorButtons=colors[index];"BACKGROUND"->colorBackground=colors[index];"TITLES"->colorTitles=colors[index];"OPTIONS"->colorOptions=colors[index]}
                        save();refreshUi();dialog.dismiss()
                    }.setNegativeButton("ANNULLA",null).show()
            }.setNegativeButton("CHIUDI",null).show()
    }


    // Delay capture starts only when its mix is above zero; an ON switch alone must not seize audio output.
    private fun effectsActive() = reverbOn || (delayOn && delayMix > 0)
    // AUTO BPM also needs the system-audio capture, even when no FX is audible.
    private fun captureNeeded() = effectsActive() || autoBpmEnabled || bpmAnalyzerOn

    private fun startBpmAnalyzer() {
        if (bpmAnalyzerOn) return
        bpmAnalyzerOn = true
        // Explicit BPM START should also acquire the clock for beat FX.
        autoArmedByAnalyzer = !autoBpmEnabled
        autoBpmEnabled = true
        paintAutoBpmButton()
        bpmLastBeatIndex = Long.MIN_VALUE
        bpmUiLastUpdate = 0L
        validatedBeatEngine.reset()
        autoPhaseSynced = false
        delaySyncOffsetMs = 0f
        delayClockLocked = false
        // BPM START is a fresh acquisition, not a resumption of old track trim.
        // Preserve the physical route calibration and the user's HOLD snapshots.
        delayBpmCorrection = 0f
        bpmFineSeek?.progress = 100
        parallelReverbProcessor?.requestDelayReset()
        lockBpmButton?.let { button ->
            button.text = "LOCK"
            button.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.rgb(55,62,72))
                setStroke(dp(1), colorDelay)
            }
        }
        bpmReadout?.text = "RICERCA BPM…"
        bpmButton?.text = "BPM STOP"
        paintBpmState()
        updateEffectsCapture(true)
    }

    private fun stopBpmAnalyzer() {
        bpmAnalyzerOn = false
        if (autoArmedByAnalyzer) {
            autoArmedByAnalyzer = false
            autoBpmEnabled = false
            paintAutoBpmButton()
        }
        bpmButton?.text = "BPM START"
        paintBpmState()
        bpmReadout?.text = "— BPM"
        bpmBeat?.setTextColor(Color.rgb(75,85,95))
        if (!captureNeeded()) stopAudioCaptureTest()
    }

    private fun processValidatedBpm(samples: ShortArray, count: Int, nowMs: Long) {
        if (!bpmAnalyzerOn && !autoBpmEnabled) return
        if (count <= 0) return
        val required = count * 2
        if (bpmStereoBuffer.size < required) bpmStereoBuffer = ShortArray(required)
        // The effects capture is mono. Duplicate each sample into L/R so the
        // validated stereo engine receives the same 48 kHz timeline and tempo.
        var out = 0
        for (i in 0 until count) {
            val sample = samples[i]
            bpmStereoBuffer[out++] = sample
            bpmStereoBuffer[out++] = sample
        }
        validatedBeatEngine.setPitchPercent(delayBpmCorrection)
        validatedBeatEngine.process(bpmStereoBuffer, required, nowMs)
        val detected = validatedBeatEngine.getDetectedBpm()
        val confidence = validatedBeatEngine.getConfidence()
        var period = validatedBeatEngine.getPeriodMs()
        var phase = validatedBeatEngine.getPhaseMs()
        // AUTO is a phase-acquisition mode, not just a BPM display switch.
        // Wait for a stable tempo estimate, then align once to the same onset
        // engine used by the main clock. Never run a second independent detector.
        if (autoBpmEnabled && !delayClockLocked && !autoPhaseSynced && detected > 0f &&
            period > 0.0 && confidence >= 0.30f && validatedBeatEngine.isTempoStable()) {
            autoPhaseSynced = validatedBeatEngine.sync(nowMs)
            phase = validatedBeatEngine.getPhaseMs()
            period = validatedBeatEngine.getPeriodMs()
        }
        if (detected > 0f && period > 0.0 && phase > 0L) {
            val beatIndex = kotlin.math.floor((nowMs - phase).toDouble() / period).toLong()
            if (bpmLastBeatIndex != Long.MIN_VALUE && beatIndex > bpmLastBeatIndex) {
                handler.post {
                    bpmBeat?.setTextColor(Color.rgb(45,235,105))
                    bpmBeat?.postDelayed({ bpmBeat?.setTextColor(Color.rgb(75,85,95)) }, 110L)
                }
            }
            bpmLastBeatIndex = beatIndex
            // The FX lamp follows its own phase reference. The master phase and
            // period remain untouched; only this visual FX phase includes the
            // independent manual trim.
            // The two lamps represent the shared one-beat clocks, not the
            // division-wrapped output tap. A wrapped correction can differ
            // by e.g. half a master beat without being an audio timing error.
            // Report the requested reference, not a physical speaker measurement.
            val fxPeriodMs = period.toFloat().coerceAtLeast(1f)
            val fxPhaseDelay = fxPhaseTrim.masterReferenceErrorMs(
                delayDivision.coerceIn(0, 9), delayManualMode,
                fxAutoPhaseCompensationMs.toDouble(), fxOutputLatencyMs.toDouble(),
                delaySyncOffsetMs.toDouble(), fxPeriodMs.toDouble()).toFloat()
            val fxPhase = phase + fxPhaseDelay.roundToLong()
            val fxBeatIndex = kotlin.math.floor((nowMs - fxPhase).toDouble() / fxPeriodMs).toLong()
            if (fxBpmLastBeatIndex != Long.MIN_VALUE && fxBeatIndex > fxBpmLastBeatIndex) {
                handler.post {
                    fxBpmBeat?.setTextColor(Color.rgb(255,205,0))
                    fxBpmBeat?.postDelayed({ fxBpmBeat?.setTextColor(Color.rgb(75,85,95)) }, 110L)
                }
            }
            fxBpmLastBeatIndex = fxBeatIndex
            autoBpmNextBeatMs = phase + ((beatIndex + 1).coerceAtLeast(0) * period).toLong()
            // LOCK owns the tempo supplied to every beat effect. The analyser
            // may keep observing the track, but it must never retune the locked
            // delay clock or move its phase while effects/divisions are changed.
            if (delayClockLocked || autoBpmEnabled) {
                val clock = validatedBeatEngine.getClockBpm()
                if (clock > 0f) {
                    delayBpm = clock.coerceIn(60f,180f)
                    if (autoBpmEnabled && !delayClockLocked) {
                        delayTapBpm = detected.coerceIn(60f,180f)
                    }
                }
            }
            // Display actual effect tempo even in manual clock mode.
            handler.post {
                bpmUiLabel?.text = String.format(java.util.Locale.US, "%.1f", delayBpm)
            }
        }
        if (nowMs - bpmUiLastUpdate >= 250L) {
            bpmUiLastUpdate = nowMs
            handler.post {
                if (bpmAnalyzerOn || autoBpmEnabled) {
                    bpmReadout?.text = if (detected > 0f)
                        String.format(java.util.Locale.US, "%.1f BPM  %d%%", detected, (confidence * 100f).roundToInt().coerceIn(0,100))
                    else "RICERCA BPM…"
                    bpmButton?.text = if (bpmAnalyzerOn) "BPM STOP" else "BPM START"
                    // Re-track the hand as the selected beat period and the DSP's
                    // smoothed phase delay change. Never fight a manual finger drag.
                    syncFxPhaseSeekToMeasuredPhase()
                }
            }
        }
    }

    private fun paintAutoBpmButton() {
        autoBpmButton?.let { button ->
            button.text = if (autoBpmEnabled) "AUTO ON" else "AUTO"
            button.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(if (autoBpmEnabled) colorDelay else Color.rgb(55,62,72))
                setStroke(dp(1), colorDelay)
            }
        }
    }

    // Autonomous beat detector: derive a 10 ms low-frequency onset envelope
    // directly from captured PCM, then search its periodicity over a rolling window.
    // It does not depend on TAP and never modifies the audio being played.
    private fun analyzeAutoBpm(samples: ShortArray, count: Int, nowMs: Long, sampleRate: Int) {
        if (!autoBpmEnabled || count <= 0) return

        val frameSamples = (sampleRate / 100).coerceAtLeast(1) // 10 ms
        val alpha = (1.0 - kotlin.math.exp(-2.0 * Math.PI * 150.0 / sampleRate)).toFloat()
        var offset = 0
        while (offset < count) {
            val end = minOf(offset + frameSamples, count)
            var bassEnergy = 0.0
            var n = 0
            for (i in offset until end) {
                val input = samples[i].toFloat() / 32768f
                autoBpmLowpassState += alpha * (input - autoBpmLowpassState)
                bassEnergy += autoBpmLowpassState.toDouble() * autoBpmLowpassState.toDouble()
                n++
            }
            if (n > 0) {
                val bassRms = kotlin.math.sqrt(bassEnergy / n).toFloat()
                val onset = (bassRms - autoBpmPreviousBass * 0.90f).coerceAtLeast(0f)
                autoBpmPreviousBass = bassRms
                autoBpmHistory.addLast(onset)
                while (autoBpmHistory.size > 1000) autoBpmHistory.removeFirst()
            }
            offset = end
        }

        if (autoBpmHistory.size < 400 || nowMs - autoBpmLastAnalysisMs < 500L) return
        autoBpmLastAnalysisMs = nowMs

        val values = autoBpmHistory.toList()
        val mean = values.average().toFloat()
        val centered = FloatArray(values.size) { values[it] - mean }
        val minLag = 33 // 180 BPM at 10 ms/frame
        val maxLag = minOf(100, centered.size / 3) // 60 BPM; use >= 3 cycles
        var bestLag = -1
        var bestScore = 0f
        val scores = FloatArray(maxLag + 1)
        for (lag in minLag..maxLag) {
            var cross = 0.0
            var left = 0.0
            var right = 0.0
            for (i in lag until centered.size) {
                val a = centered[i].toDouble()
                val b = centered[i - lag].toDouble()
                cross += a * b
                left += a * a
                right += b * b
            }
            val score = if (left > 1e-12 && right > 1e-12)
                (cross / kotlin.math.sqrt(left * right)).toFloat() else 0f
            scores[lag] = score
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }

        // Prefer the faster fundamental when a slower half-tempo candidate is
        // almost as correlated (a common ambiguity with kick/snare patterns).
        if (bestLag > 0) {
            for (lag in minLag until bestLag) {
                if (bestLag % lag == 0 && scores[lag] >= bestScore * 0.92f) {
                    bestLag = lag
                    break
                }
            }
        }

        if (bestLag > 0 && bestScore >= 0.12f) {
            val detected = (6000f / bestLag).coerceIn(60f, 180f)
            delayTapBpm = if (autoBpmHasEstimate)
                delayTapBpm * 0.78f + detected * 0.22f else detected
            autoBpmHasEstimate = true
            delayBpm = (delayTapBpm * (1f + delayBpmCorrection / 100f)).coerceIn(60f, 180f)

            // Anchor the phase to the strongest onset in the most recent beat window.
            var strongestIndex = values.lastIndex
            var strongest = Float.NEGATIVE_INFINITY
            val searchStart = (values.size - bestLag * 2).coerceAtLeast(0)
            for (i in searchStart..values.lastIndex) {
                if (values[i] > strongest) {
                    strongest = values[i]
                    strongestIndex = i
                }
            }
            val ageMs = ((values.lastIndex - strongestIndex) * 10L)
            autoBpmNextBeatMs = nowMs - ageMs

            handler.post {
                bpmUiLabel?.text = String.format(java.util.Locale.US, "%.1f", delayBpm)
            }
        }
    }

    private fun registerDelayTap(): Float {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastDelayTapMs != 0L) {
            val interval = now - lastDelayTapMs
            if (interval in 250L..1500L) {
                delayTapIntervals.addLast(interval)
                while (delayTapIntervals.size > 4) delayTapIntervals.removeFirst()
                val sorted = delayTapIntervals.toList().sorted()
                val median = if (sorted.size % 2 == 0)
                    (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2L
                else sorted[sorted.size / 2]
                delayTapBpm = (60000.0 / median.toDouble()).toFloat().coerceIn(60f,180f)
                delayBpm = (delayTapBpm * (1f + delayBpmCorrection / 100f)).coerceIn(60f,180f)
                prefs.edit().putFloat("reverb_delay_tap_bpm", delayTapBpm).putFloat("reverb_delay_bpm", delayBpm).apply()
            } else delayTapIntervals.clear()
        } else delayTapIntervals.clear()
        lastDelayTapMs = now
        return delayBpm
    }

    private fun updateEffectsCapture(allowNewConsent: Boolean = false) {
        // Only an explicit ON action can start a new Android consent flow.
        // Temporary stream errors reuse the current MediaProjection token.
        if (!captureNeeded() || captureRunning || captureRestartPending) return
        if (captureProjection != null) startAudioCaptureTest()
        else if (allowNewConsent) {
            captureConsentLocked = false
            startAudioCaptureTest()
        }
    }

    private fun buildEffectsPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 0)
            setBackgroundColor(Color.TRANSPARENT)
        }
        fun styleToggle(view: TextView, enabled: Boolean, accent: Int) {
            view.text = if (enabled) "ON" else "OFF"
            view.setTextColor(if (enabled) Color.BLACK else Color.WHITE)
            view.textSize = 10f
            view.setTypeface(view.typeface, Typeface.BOLD)
            view.gravity = Gravity.CENTER
            view.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(if (enabled) accent else Color.rgb(55,62,72))
                setStroke(dp(1), accent)
            }
        }
        fun fadeRow(title: String, initial: Int, update: (Int) -> Unit): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(2), 0, dp(2), 0)
            }
            val caption = label("$title  " + "%.1f".format(initial / 1000f) + " s", 10f, colorReverb)
            caption.gravity = Gravity.CENTER_VERTICAL
            val seek = SeekBar(this).apply {
                max = 5700
                progress = (initial - 300).coerceIn(0,5700)
                setPadding(0, 0, 0, 0)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) {
                            val value = 300 + progress
                            caption.text = "$title  " + "%.1f".format(value / 1000f) + " s"
                            update(value)
                            scheduleUpdate()
                        }
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) {}
                    override fun onStopTrackingTouch(bar: SeekBar?) { save() }
                })
            }
            row.addView(caption, LinearLayout.LayoutParams(-1, dp(17)))
            row.addView(seek, LinearLayout.LayoutParams(-1, dp(25)))
            return row
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP or Gravity.START
        }
        val reverbPower = TextView(this).apply {
            styleToggle(this, reverbOn, colorReverb)
            setOnClickListener {
                reverbOn = !reverbOn
                styleToggle(this, reverbOn, colorReverb)
                save(); scheduleUpdate()
                if (reverbOn) updateEffectsCapture(true)
            }
        }
        val reverbTitle = label("REVERB", 13f, colorReverb)
        reverbTitle.gravity = Gravity.CENTER_VERTICAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.addView(reverbTitle, LinearLayout.LayoutParams(-2, -1).apply { rightMargin = dp(8) })
        header.addView(reverbPower, LinearLayout.LayoutParams(dp(42), dp(20)))
        if (phonePortrait || !wideLayout) panel.addView(header, LinearLayout.LayoutParams(-1, dp(24)))

        // Restore the original four Reverb controls and their original parameter mappings.
        val sendDial = RotaryControl(
            this, "SEND", reverbMix.toFloat(), 0f, 100f, colorReverb,
            { value -> reverbMix = value.roundToInt().coerceIn(0,100); scheduleUpdate() },
            { "${reverbMix}%" }, onEnd = { save() }, titleInside = false,
            wheelMultiplier = { if (mouseWheelAdjustOn) mouseWheelSensitivity else 1f }, labelScale = 1.1f
        )
        val toneDial = RotaryControl(
            this, "TONE", reverbColorPercent.toFloat(), 0f, 100f, colorReverb,
            { value -> reverbColorPercent = value.roundToInt().coerceIn(0,100); scheduleUpdate() },
            { "${reverbColorPercent}%" }, onEnd = { save() }, titleInside = false,
            wheelMultiplier = { if (mouseWheelAdjustOn) mouseWheelSensitivity else 1f }, labelScale = 1.1f
        )
        val reverbFeedbackDial = RotaryControl(
            this, "FEEDBACK", reverbFeedbackPercent.toFloat(), 0f, 100f, colorReverb,
            { value -> reverbFeedbackPercent = value.roundToInt().coerceIn(0,100); scheduleUpdate() },
            { "${reverbFeedbackPercent}%" }, onEnd = { save() }, titleInside = false,
            wheelMultiplier = { if (mouseWheelAdjustOn) mouseWheelSensitivity else 1f }, labelScale = 1.1f
        )
        val reverbRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val reverbTopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val reverbBottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // Three controls only: SEND / TONE above, FEEDBACK centered below.
        // Keep the original panel geometry and the remaining rotary's size.
        reverbTopRow.addView(sendDial, LinearLayout.LayoutParams(0, -1, 1f))
        reverbTopRow.addView(toneDial, LinearLayout.LayoutParams(0, -1, 1f))
        reverbBottomRow.addView(View(this), LinearLayout.LayoutParams(0, -1, 0.5f))
        reverbBottomRow.addView(reverbFeedbackDial, LinearLayout.LayoutParams(0, -1, 1f))
        reverbBottomRow.addView(View(this), LinearLayout.LayoutParams(0, -1, 0.5f))
        reverbRow.addView(reverbTopRow, LinearLayout.LayoutParams(-1, 0, 1f))
        reverbRow.addView(reverbBottomRow, LinearLayout.LayoutParams(-1, 0, 1f))
        // Dedicated Reverb LOW / MID / HIGH selectors, independent from Beat FX.
        val reverbBandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun addReverbBandButton(caption: String, isSelected: () -> Boolean, toggle: () -> Unit) {
            val button = TextView(this).apply {
                text = caption
                textSize = 8f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                fun paint() {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(4).toFloat()
                        setColor(if (isSelected()) colorReverb else Color.rgb(55,62,72))
                        setStroke(dp(1), colorReverb)
                    }
                    setTextColor(if (isSelected()) Color.BLACK else Color.WHITE)
                }
                paint()
                setOnClickListener {
                    val selectedCount = listOf(reverbLowEnabled, reverbMidEnabled, reverbHighEnabled).count { it }
                    if (isSelected() && selectedCount <= 1) {
                        Toast.makeText(this@MainActivity, "Seleziona almeno una banda REVERB", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    toggle()
                    paint()
                    save(); scheduleUpdate()
                }
            }
            reverbBandRow.addView(button, LinearLayout.LayoutParams(0, dp(25), 1f).apply {
                if (reverbBandRow.childCount > 0) leftMargin = dp(3)
            })
        }
        addReverbBandButton("LOW", { reverbLowEnabled }, { reverbLowEnabled = !reverbLowEnabled })
        addReverbBandButton("MID", { reverbMidEnabled }, { reverbMidEnabled = !reverbMidEnabled })
        addReverbBandButton("HIGH", { reverbHighEnabled }, { reverbHighEnabled = !reverbHighEnabled })
        reverbRow.addView(reverbBandRow, LinearLayout.LayoutParams(-1, dp(28)))
        // The Reverb fade strip is intentionally replaced by this third rotary control.
        // The existing smooth Reverb fade remains internal to the DSP.
        val delayDial = RotaryControl(
            this, "DELAY LEVEL", delayMix.toFloat(), 0f, 100f, colorDelay,
            { value ->
                val previousMix = delayMix
                delayMix = value.roundToInt().coerceIn(0,100)
                scheduleFxSave()
                // DELAY may be switched ON at zero level; opening the send later
                // must start capture from this direct user interaction.
                if (delayOn && previousMix == 0 && delayMix > 0) updateEffectsCapture(true)
            },
            { "$delayMix%" }, onEnd = { save() }, titleInside = false, spaciousText = true,
            wheelMultiplier = { if (mouseWheelAdjustOn) mouseWheelSensitivity else 1f }
        )
        val delayControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val delayTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val bpmLabel = TextView(this).apply {
            text = String.format(java.util.Locale.US, "%.1f", delayBpm)
            textSize = 10f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        bpmUiLabel = bpmLabel
        val tapButton = TextView(this).apply {
            text = "TAP"
            textSize = 9f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.rgb(55,62,72))
                setStroke(dp(1), colorDelay)
            }
            setOnClickListener {
                autoArmedByAnalyzer = false
                autoBpmEnabled = false
                paintAutoBpmButton()
                delayBpm = registerDelayTap()
                bpmLabel.text = String.format(java.util.Locale.US, "%.1f", delayBpm)
                save(); scheduleUpdate()
            }
        }
        var phaseJogSeek: PhaseMarkerSeekBar? = null
        fun paintClockButton(button: TextView, active: Boolean) {
            button.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(if (active) colorDelay else Color.rgb(55,62,72))
                setStroke(dp(1), colorDelay)
            }
            button.setTextColor(if (active) Color.BLACK else Color.WHITE)
        }
        val autoButton = TextView(this).apply {
            text = if (autoBpmEnabled) "AUTO ON" else "AUTO"
            textSize = 8f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            paintClockButton(this, autoBpmEnabled)
            setOnClickListener {
                autoArmedByAnalyzer = false
                autoBpmEnabled = !autoBpmEnabled
                if (autoBpmEnabled) {
                    autoBpmHistory.clear()
                    autoBpmPreviousBass = 0f
                    autoBpmLowpassState = 0f
                    autoBpmLastAnalysisMs = 0L
                    autoBpmNextBeatMs = 0L
                    autoPhaseSynced = false
                } else {
                    autoPhaseSynced = false
                }
                text = if (autoBpmEnabled) "AUTO ON" else "AUTO"
                paintClockButton(this, autoBpmEnabled)
                save()
                if (autoBpmEnabled) updateEffectsCapture(true)
            }
        }
        autoBpmButton = autoButton
        val lockButton = TextView(this).apply {
            text = if(delayClockLocked) "LOCK ON" else "LOCK"
            textSize = 8f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            paintClockButton(this, delayClockLocked)
            setOnClickListener {
                if (!delayClockLocked && validatedBeatEngine.getPeriodMs() <= 0.0) {
                    bpmReadout?.text = "ATTENDI BPM"
                } else {
                    delayClockLocked = !delayClockLocked
                    validatedBeatEngine.setClockLocked(delayClockLocked)
                    if (delayClockLocked) {
                        // LOCK freezes tempo, not the initial transport calibration.
                        // Only an explicit manual phase operation claims ownership.
                        // Keep AUTO from re-acquiring the master clock while locked.
                        autoPhaseSynced = true
                        delayBpm = validatedBeatEngine.getClockBpm().coerceIn(60f,180f)
                        // LOCK changes only the tempo clock. Keep the FX jog at
                        // its current phase position; never snap it to MASTER green.
                        syncFxPhaseSeekToMeasuredPhase()

                    }
                    text = if (delayClockLocked) "LOCK ON" else "LOCK"
                    paintClockButton(this, delayClockLocked)
                    save(); scheduleUpdate()
                }
            }
        }
        lockBpmButton = lockButton
        fun phaseNudge(direction: Float) {
            // Same physical correction per click, independent of selected beat
            // division. Do not disable manual correction while BPM is acquiring.
            val stepMs = -direction * 2f
            adjustCurrentFxPhaseOffsetMs(stepMs)
            refreshFxPhaseUi()
            // Keep the jog handle locked to the same measured phase used by
            // the yellow FX marker. The requested trim alone can point the hand
            // the wrong way while DSP smoothing/latency is still being applied.
            syncFxPhaseSeekToMeasuredPhase()

            fxBpmLastBeatIndex = Long.MIN_VALUE
            scheduleUpdate()
        }
        fun alignFxPhaseToYellowTarget() {
            // ALIGN uses the absolute transport target, never a modulo-cycle
            // coordinate. All non-HOLD divisions receive the same correction.
            val target = currentFxPhaseMarkerMs()
            if (!target.isFinite()) {
                fxPhaseCaption?.text = "ATTENDI MISURA FASE"
                return
            }
            if (!delayManualMode) fxPhaseTrim.clearFlip(delayDivision.coerceIn(0, 9))
            setCurrentFxPhaseOffsetMs(target)
            syncFxPhaseSeekToMeasuredPhase()

            refreshFxPhaseUi()
            scheduleUpdate()
        }
        val autoCenterButton = TextView(this).apply {
            text = "ALIGN"
            textSize = 8f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.rgb(55,62,72))
                setStroke(dp(1), Color.rgb(255,190,45))
            }
            setTextColor(Color.rgb(255,190,45))
            contentDescription = "FREQUALIZER_FIXED_ALIGN_REFERENCE"
            setOnTouchListener { view, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        alignFxPhaseToYellowTarget()
                        (view.background as? android.graphics.drawable.GradientDrawable)?.setColor(Color.rgb(255,190,45))
                        (view as TextView).setTextColor(Color.BLACK)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        (view.background as? android.graphics.drawable.GradientDrawable)?.setColor(Color.rgb(55,62,72))
                        (view as TextView).setTextColor(Color.rgb(255,190,45))
                        true
                    }
                    else -> true
                }
            }
        }

        val phaseBackButton = TextView(this).apply {
            text = "◀"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            paintClockButton(this, false)
            setOnClickListener { phaseNudge(-1f) }
        }
        val phaseForwardButton = TextView(this).apply {
            text = "▶"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            paintClockButton(this, false)
            setOnClickListener { phaseNudge(1f) }
        }
        val skipBeatButton = TextView(this).apply {
            text = "PHASE 180°"
            textSize = 8f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            // Keep the original SKIP path identity for saved Designer geometry.
            paintClockButton(this, false)
            setOnClickListener {
                if (!delayManualMode) {
                    claimFxStartupPhase()
                    fxPhaseTrim.toggleFlip(delayDivision.coerceIn(0, 9))
                    refreshFxPhaseUi()
                    scheduleUpdate()
                }
            }
        }
        repaintPhaseFlip = {
            val active = !delayManualMode && fxPhaseTrim.isFlipped(delayDivision.coerceIn(0, 9))
            paintClockButton(skipBeatButton, active)
            skipBeatButton.isEnabled = !delayManualMode
            skipBeatButton.alpha = if (delayManualMode) 0.38f else 1f
        }
        repaintPhaseFlip?.invoke()
        val resetButton = TextView(this).apply {
            text = "RST"
            textSize = 8f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            paintClockButton(this, false)
            setOnClickListener {
                // RST also clears the old delay feedback history; otherwise
                // long repeats from the previous phase keep playing against the new clock.
                parallelReverbProcessor?.requestDelayReset()
                delayBpmCorrection = 0f
                validatedBeatEngine.setPitchPercent(0f)
                delayClockLocked = false
                validatedBeatEngine.setClockLocked(false)
                // RST means a genuinely clean phase restart: discard detector history,
                // all manual division trims and any previous AUTO acquisition.
                validatedBeatEngine.reset()
                autoPhaseSynced = false
                autoBpmHistory.clear()
                autoBpmPreviousBass = 0f
                autoBpmLowpassState = 0f
                autoBpmLastAnalysisMs = 0L
                autoBpmHasEstimate = false
                autoBpmNextBeatMs = 0L
                delayTapIntervals.clear()
                // A track change starts a new TAP session as well: never let the
                // first tap on the next record inherit the last tap timestamp.
                lastDelayTapMs = 0L
                // Do not carry the previous record's tempo into the new session.
                // AUTO/LOCK will populate these values again from the fresh track.
                delayTapBpm = 120f
                delayBpm = 120f
                delaySyncOffsetMs = 0f
                fxPhaseTrim.reset()
                repaintDivisionButtons?.invoke()
                // Invalidate both the published value and the worker's old samples.
                clearFxLatencyCalibration()
                fxBpmLastBeatIndex = Long.MIN_VALUE
                bpmLastBeatIndex = Long.MIN_VALUE
                refreshFxPhaseUi()
                fxPhaseSeek?.progress = FxPhaseTrim.RAIL_MAX / 2

                fxPhaseSeek?.invalidate()
                bpmReadout?.text = "ATTENDI BPM STABILE"
                bpmFineSeek?.progress = 100
                lockButton.text = "LOCK"
                paintClockButton(lockButton, false)
                save(); scheduleUpdate()
            }
        }
        val delayPower = TextView(this).apply {
            styleToggle(this, delayOn, colorDelay)
            setOnClickListener {
                delayOn = !delayOn
                styleToggle(this, delayOn, colorDelay)
                save(); scheduleUpdate()
                if (delayOn) {
                    if (delayMix > 0) updateEffectsCapture(true)
                } else {
                    // Flush the Delay/Echo history with its short DSP fade. The
                    // Reverb and BPM capture paths remain untouched.
                    parallelReverbProcessor?.requestDelayReset()
                }
            }
        }
        val delayHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val delayTitle = label("BEAT EFFECTS", 13f, colorDelay)
        delayTitle.gravity = Gravity.CENTER_VERTICAL
        delayHeader.addView(delayTitle, LinearLayout.LayoutParams(-2, -1).apply { rightMargin = dp(8) })
        delayHeader.addView(delayPower, LinearLayout.LayoutParams(dp(42), dp(20)))
        
        val fxBeatLamp = TextView(this).apply {
            text = "●"
            textSize = 22f
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(75,85,95))
            contentDescription = "FX beat indicator, one flash per full master beat"
        }
        fxBpmBeat = fxBeatLamp
        // Reference layout: TAP and ALIGN share the upper row; the two beat
        // lamps and BPM readout remain to their right. Keep this geometry intact.
        delayTop.addView(tapButton, LinearLayout.LayoutParams(dp(48), dp(46)).apply { leftMargin = dp(4); rightMargin = dp(2) })
        delayTop.addView(autoCenterButton, LinearLayout.LayoutParams(dp(48), dp(46)).apply { leftMargin = dp(2); rightMargin = dp(4) })
        delayTop.addView(bpmBeat, LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(2) })
        delayTop.addView(fxBeatLamp, LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(4) })
        delayTop.addView(bpmLabel, LinearLayout.LayoutParams(0, dp(46), 1f))
        delayControls.addView(delayTop, LinearLayout.LayoutParams(-1, 0, 1.25f))
        val clockControlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // Original control order: AUTO, LOCK, phase arrows, SKIP, RST.
        listOf(autoButton, lockButton, phaseBackButton, phaseForwardButton, skipBeatButton, resetButton).forEachIndexed { index, control ->
            clockControlRow.addView(control, LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                if (index > 0) leftMargin = dp(3)
            })
        }
        delayControls.addView(clockControlRow, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(2) })
        val bpmFineCaption = label("PITCH  −10%  |  0  |  +10%", 8f, colorDelay).apply {
            gravity = Gravity.CENTER_VERTICAL
            // Keep the complete PITCH scale readable in portrait as well as landscape.
            maxLines = 1
            isSingleLine = true
            includeFontPadding = false
            minHeight = dp(16)
            setPadding(dp(2), 0, dp(2), 0)
            contentDescription = "PITCH: correzione velocità da meno 10 percento a più 10 percento"
        }
        delayControls.addView(bpmFineCaption, LinearLayout.LayoutParams(-1, dp(16)).apply { topMargin = dp(2) })
        val fineSeek = SeekBar(this).apply {
            max = 200
            progress = (100 + (delayBpmCorrection * 10f).roundToInt()).coerceIn(0,200)
            setPadding(0, 0, 0, 0)
            splitTrack = false
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        delayBpmCorrection = (progress - 100) * 0.1f
                        validatedBeatEngine.setPitchPercent(delayBpmCorrection)
                        delayBpm = if (delayClockLocked) {
                            validatedBeatEngine.getClockBpm().coerceIn(60f,180f)
                        } else {
                            (delayTapBpm * (1f + delayBpmCorrection / 100f)).coerceIn(60f,180f)
                        }
                        bpmLabel.text = String.format(java.util.Locale.US, "%.1f", delayBpm)
                        scheduleUpdate()
                    }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) { save() }
            })
        }
        bpmFineSeek = fineSeek
        delayControls.addView(fineSeek, LinearLayout.LayoutParams(-1, 0, 0.9f).apply { topMargin = dp(2); bottomMargin = dp(2) })

        // Independent FX phase jog. Dragging changes the FX phase trim;
        // the hand stays at its selected phase after release. The yellow target
        // remains fixed, and the existing PITCH fader above is untouched.
        val fxPhaseTitle = label("FX PHASE JOG  •  MISURA…", 8f, colorDelay).apply {
            contentDescription = "FX phase caption"
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        fxPhaseCaption = fxPhaseTitle
        refreshFxPhaseUi()
        phaseJogSeek = PhaseMarkerSeekBar().apply {
            max = FxPhaseTrim.RAIL_MAX
            // Keep the original semantic ID: saved Designer layout coordinates depend on it.
            contentDescription = "Allineamento fase: riferimento MASTER verde e riferimento FX giallo"
            progress = max / 2
            // An explicit neutral thumb, never the default yellow round thumb.
            // Draw the two markers separately, with the exact same rail mapping.
            thumbTintList = null
            thumb = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(3).toFloat()
                setColor(Color.rgb(235, 238, 241))
                setStroke(dp(1), Color.rgb(75, 85, 95))
                setSize(dp(14), dp(18))
            }
            thumbOffset = dp(7)
            setPadding(dp(9), 0, dp(9), 0)
            splitTrack = false
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val auto = fxAutoPhaseCompensationMs.toDouble()
                    setCurrentFxPhaseOffsetMs(FxPhaseTrim.railPositionMs(progress, auto).toFloat())
                    refreshFxPhaseUi()
                    fxBpmLastBeatIndex = Long.MIN_VALUE
                    scheduleUpdate()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    syncFxPhaseSeekToMeasuredPhase(true)
                    save()
                }
            })
        }
        fxPhaseSeek = phaseJogSeek
        syncFxPhaseSeekToMeasuredPhase(true)
        delayControls.addView(fxPhaseTitle, LinearLayout.LayoutParams(-1, dp(15)).apply {
            topMargin = dp(1)
        })
        phaseJogSeek?.let { seek ->
            delayControls.addView(seek, LinearLayout.LayoutParams(-1, dp(25)).apply {
                topMargin = dp(1)
                bottomMargin = dp(2)
            })
        }

        var delayTimeDial: RotaryControl? = null
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val modeLabels = arrayOf("SHORT DELAY", "LONG DELAY", "DUB ECHO")
        val modeViews = ArrayList<TextView>()
        fun paintModeButtons() {
            modeViews.forEachIndexed { index, button ->
                val selected = selectedBeatFx == index
                button.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(if (selected) colorDelay else Color.rgb(55,62,72))
                    setStroke(dp(1), colorDelay)
                }
                button.setTextColor(if (selected) Color.BLACK else Color.WHITE)
            }
        }
        modeLabels.forEachIndexed { index, caption ->
            val button = TextView(this).apply {
                text = caption
                textSize = 9f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(3), 0, dp(3), 0)
                setOnClickListener {
                    // Preserve the actual manual delay time when changing voicing,
                    // then map it into the new effect's own TIME range.
                    val previousManualTimeMs = if (delayManualMode) manualDelayTimeMs() else 0f
                    selectedBeatFx = index
                    delayMode = index
                    if (delayManualMode) {
                        delayManualTimePercent = timePercentForManualDelayMs(previousManualTimeMs, index)
                        delayTimeDial?.setValueExternally(delayManualTimePercent)
                    }
                    paintModeButtons()
                    scheduleFxSave()
                }
            }
            modeViews.add(button)
            modeRow.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (index > 0) leftMargin = dp(3)
            })
        }
        paintModeButtons()
        delayControls.addView(modeRow, LinearLayout.LayoutParams(-1, 0, 1.1f).apply { topMargin = dp(3); bottomMargin = dp(3) })

        val divisions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // Full V10 division scale, including the restored 1/16 and 1/8 options.
        val divisionLabels = arrayOf("1/16", "1/8", "1/4", "1/2", "3/4", "1", "2", "4", "8", "16")
        val divisionViews = ArrayList<TextView>()
        fun paintDivisionButtons() {
            divisionViews.forEachIndexed { index, button ->
                val selected = !delayManualMode && delayDivision == index
                val held = fxPhaseTrim.isHeld(index)
                button.isEnabled = true
                button.alpha = if (held) 1f else if (delayManualMode) 0.38f else 1f
                button.background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    // Green fill identifies only the currently selected/active division.
                    // Yellow outline independently identifies every division in PHASE HOLD.
                    setColor(if (selected) colorDelay else Color.rgb(55,62,72))
                    setStroke(dp(if (held) 2 else 1), if (held) Color.YELLOW else colorDelay)
                }
                button.setTextColor(if (selected) Color.BLACK else Color.WHITE)
            }
        }
        repaintDivisionButtons = { paintDivisionButtons() }
        fun togglePhaseHold(index: Int) {
            // HOLD snapshots the currently shared correction. Release follows common again.
            claimFxStartupPhase()
            fxPhaseTrim.toggleHold(index)
            paintDivisionButtons()
            refreshFxPhaseUi()
            syncFxPhaseSeekToMeasuredPhase()
            fxBpmLastBeatIndex = Long.MIN_VALUE
            save()
            scheduleUpdate()
        }
        divisionLabels.forEachIndexed { index, caption ->
            val button = TextView(this).apply {
                text = caption
                textSize = 8.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(1), 0, dp(1), 0)
                setOnLongClickListener {
                    togglePhaseHold(index)
                    true
                }
                setOnClickListener {
                    // A BEAT touch immediately takes ownership of delay time:
                    // disable manual TIME and zero its dial before selecting this division.
                    delayManualMode = false
                    // Keep the TIME pointer on the rhythmic value just selected.
                    delayManualTimePercent = timePercentForBeatDelayMs(fxPeriodMsForDivision(index))
                    delayTimeDial?.setValueExternally(delayManualTimePercent)
                    // Only the DSP projects the shared trim onto the new period.
                    // The hand and target keep their absolute rail coordinates.
                    delayDivision = index
                    syncFxPhaseSeekToMeasuredPhase()

                    refreshFxPhaseUi()
                    fxBpmLastBeatIndex = Long.MIN_VALUE
                    paintDivisionButtons()
                    scheduleFxSave()
                }
            }
            divisionViews.add(button)
            divisions.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (index > 0) leftMargin = dp(3)
            })
        }
        paintDivisionButtons()
        delayTimeDial = RotaryControl(
            this, "TIME", delayManualTimePercent, 0f, 100f, colorDelay,
            { value ->
                delayManualTimePercent = value.coerceIn(0f,100f)
                syncFxPhaseSeekToMeasuredPhase()
                refreshFxPhaseUi()
                scheduleUpdate()
            },
            { manualDelayDivisionLabel() },
            onStart = {
                // Initialize from the selected BEAT division only when TIME first
                // takes control. Mouse-wheel events also call onStart; reinitializing
                // on every detent would snap the dial back to the BEAT value and
                // prevent smooth, cumulative TIME adjustment.
                if (!delayManualMode) {
                    delayManualTimePercent = timePercentForManualDelayMs(currentFxPeriodMs())
                    delayTimeDial?.setValueExternally(delayManualTimePercent)
                    delayManualMode = true
                    paintDivisionButtons()
                    syncFxPhaseSeekToMeasuredPhase()
                    refreshFxPhaseUi()
                    save(); scheduleUpdate()
                }
            },
            onEnd = { save() }, titleInside = false, spaciousText = true,
            wheelMultiplier = { if (mouseWheelAdjustOn) mouseWheelSensitivity else 1f },
            continuousEncoder = true
        )
        delayControls.addView(divisions, LinearLayout.LayoutParams(-1, 0, 1.15f).apply { topMargin = dp(3); bottomMargin = dp(3) })

        // Restore the historical FX buttons in the reserved row, without moving the clock.
        val frequencyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun addFrequencyButton(caption: String, bit: Int) {
            val button = TextView(this).apply {
                text = caption
                textSize = 9f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                fun paintBand() {
                    val selected = (historicalFxBands and bit) != 0
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(4).toFloat()
                        setColor(if (selected) colorDelay else Color.rgb(55,62,72))
                        setStroke(dp(1), colorDelay)
                    }
                    setTextColor(if (selected) Color.BLACK else Color.WHITE)
                }
                paintBand()
                setOnClickListener {
                    val next = historicalFxBands xor bit
                    if (next == 0) {
                        Toast.makeText(this@MainActivity, "Seleziona almeno una banda FX", Toast.LENGTH_SHORT).show()
                    } else {
                        historicalFxBands = next
                        paintBand()
                        save()
                    }
                }
            }
            frequencyRow.addView(button, LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (frequencyRow.childCount > 0) leftMargin = dp(4)
            })
        }
        addFrequencyButton("FX LOW", 1)
        addFrequencyButton("FX MID", 2)
        addFrequencyButton("FX HIGH", 4)
        delayControls.addView(frequencyRow, LinearLayout.LayoutParams(-1, 0, 1.15f).apply { topMargin = dp(3); bottomMargin = dp(3) })

        val delayFeedbackDial = RotaryControl(
            this, "FEEDBACK", delayFeedbackPercent.toFloat(), 0f, 90f, colorDelay,
            { value -> delayFeedbackPercent = value.roundToInt().coerceIn(0,90); scheduleFxSave() },
            { "${delayFeedbackPercent}%" }, onEnd = { save() }, titleInside = false, spaciousText = true,
            wheelMultiplier = { if (mouseWheelAdjustOn) mouseWheelSensitivity else 1f }
        )
        val delayToneDial = RotaryControl(
            this, "TONE", delayTonePercent.toFloat(), 0f, 100f, colorDelay,
            { value -> delayTonePercent = value.roundToInt().coerceIn(0,100); scheduleFxSave() },
            { "${delayTonePercent}%" }, onEnd = { save() }, titleInside = false, spaciousText = true,
            wheelMultiplier = { if (mouseWheelAdjustOn) mouseWheelSensitivity else 1f }
        )
        val delayRow = LinearLayout(this).apply {
            orientation = if (!phonePortrait && wideLayout) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        if (!phonePortrait && wideLayout) {
            val topDials=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
            val bottomDials=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER}
            topDials.addView(delayDial,LinearLayout.LayoutParams(0,-1,1f))
            topDials.addView(delayFeedbackDial,LinearLayout.LayoutParams(0,-1,1f))
            bottomDials.addView(delayToneDial,LinearLayout.LayoutParams(0,-1,1f))
            delayTimeDial?.let{bottomDials.addView(it,LinearLayout.LayoutParams(0,-1,1f))}
            delayRow.addView(topDials,LinearLayout.LayoutParams(-1,0,1f))
            delayRow.addView(bottomDials,LinearLayout.LayoutParams(-1,0,1f))
        } else {
            delayRow.addView(delayDial,LinearLayout.LayoutParams(0,-1,1f))
            delayRow.addView(delayFeedbackDial,LinearLayout.LayoutParams(0,-1,1f))
            delayRow.addView(delayToneDial,LinearLayout.LayoutParams(0,-1,1f))
            delayTimeDial?.let{delayRow.addView(it,LinearLayout.LayoutParams(0,-1,1f))}
        }
        val reverbColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(if (!phonePortrait && wideLayout) 4 else 2), dp(2), dp(2))
        }
        if (!phonePortrait && wideLayout) {
            reverbColumn.addView(header, LinearLayout.LayoutParams(-1, dp(32)))
        }
        reverbColumn.addView(reverbRow, LinearLayout.LayoutParams(-1, 0, 1f))
        val delayColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(2), dp(3), dp(2))
        }
        val delaySection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }

        val effectsBody = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        if (!phonePortrait && wideLayout) {
            delaySection.setPadding(0, dp(4), 0, 0)
            delaySection.addView(delayHeader, LinearLayout.LayoutParams(-1, dp(32)))
            delaySection.addView(delayRow, LinearLayout.LayoutParams(-1, 0, 1f))
            val masterColumn=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER;setPadding(dp(2),dp(4),dp(2),dp(2))}
            masterColumn.addView(sectionLabel("MASTER",13f,titleTint(colorMaster)),LinearLayout.LayoutParams(-1,dp(32)))
            val gainKnob=RotaryControl(this,"GAIN",gain,-12f,12f,colorMaster,{v->gain=v;scheduleUpdate()},{fmt(gain)+" dB"},titleInside=false,spaciousText=true,wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f})
            val compKnob=RotaryControl(this,"COMP",compMakeup,0f,100f,colorMaster,{v->compMakeup=v.coerceIn(0f,100f);scheduleUpdate()},{compMakeup.roundToInt().toString()+"%"},titleInside=false,spaciousText=true,onEnd={save()},wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f})
            val loudKnob=RotaryControl(this,"LOUDNESS",loudness,0f,100f,colorMaster,{v->loudness=v.coerceIn(0f,100f);scheduleUpdate()},{loudness.roundToInt().toString()+"%"},titleInside=false,spaciousText=true,onEnd={save()},wheelMultiplier={if(mouseWheelAdjustOn)mouseWheelSensitivity else 1f})
            fun masterKnobWithSwitch(knob: View, isOn: () -> Boolean, setOn: (Boolean) -> Unit): View {
                val frame = FrameLayout(this)
                frame.addView(knob, FrameLayout.LayoutParams(-1, -1))
                val dot = View(this)
                fun refreshDot() {
                    dot.background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(if (isOn()) Color.rgb(40, 220, 90) else Color.rgb(225, 45, 45))
                        setStroke(dp(1), Color.WHITE)
                    }
                }
                refreshDot()
                dot.contentDescription = if (isOn()) "COMPRESSOR ON" else "COMPRESSOR OFF"
                dot.setOnClickListener {
                    setOn(!isOn())
                    refreshDot()
                    dot.contentDescription = if (isOn()) "ON" else "OFF"
                    save()
                    scheduleUpdate()
                }
                frame.addView(dot, FrameLayout.LayoutParams(dp(14), dp(14), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    leftMargin = dp(44)
                    bottomMargin = dp(25)
                })
                return frame
            }
            val compSlot = masterKnobWithSwitch(compKnob, { compressorOn }) { compressorOn = it }
            val loudSlot = masterKnobWithSwitch(loudKnob, { loudnessOn }) { loudnessOn = it }
            masterColumn.addView(gainKnob, LinearLayout.LayoutParams(-1, 0, 1f))
            masterColumn.addView(compSlot, LinearLayout.LayoutParams(-1, 0, 1f))
            masterColumn.addView(loudSlot, LinearLayout.LayoutParams(-1, 0, 1f))
            // Add a small visual gutter after REVERB: its four dials sit
            // slightly farther left, clearly separated from the DELAY dials.
            effectsBody.addView(reverbColumn,LinearLayout.LayoutParams(0,-1,0.25f).apply {
                rightMargin = dp(6)
            })
            val effectsDivider = View(this).apply {
                setBackgroundColor(Color.rgb(92, 102, 112))
                alpha = 0.85f
            }
            effectsBody.addView(effectsDivider, LinearLayout.LayoutParams(dp(1), -1).apply {
                leftMargin = dp(5)
                rightMargin = dp(5)
            })
            // Preserve the original full-width BEAT FX keyboard column.
            // Do not translate the container or add horizontal padding:
            // both would disturb its layout width or touch-target geometry.
            effectsBody.addView(delaySection,LinearLayout.LayoutParams(0,-1,0.25f))
            delayControls.gravity = Gravity.CENTER
            delayControls.setPadding(0, dp(36), 0, 0)
            // Give BEAT FX the previously unused visual gap before MASTER.
            // The MASTER dials remain height-limited, preserving their drawn diameter.
            delayControls.setPadding(0, dp(36), 0, 0)
            effectsBody.addView(delayControls,LinearLayout.LayoutParams(0,-1,0.30f))
            // Dedicated non-interactive divider keeps every touch target on its own side.
            val beatFxMasterDivider = View(this).apply {
                setBackgroundColor(Color.rgb(92, 102, 112))
                alpha = 0.9f
                isClickable = false
                isFocusable = false
            }
            // The divider sits in the exact center of a balanced 16dp gutter
            // between the BEAT FX keyboard and MASTER controls.
            effectsBody.addView(beatFxMasterDivider, LinearLayout.LayoutParams(dp(1), -1).apply {
                leftMargin = dp(8)
                rightMargin = dp(8)
            })
            effectsBody.addView(masterColumn,LinearLayout.LayoutParams(0,-1,0.20f))
        } else {
            delayColumn.addView(delayHeader, LinearLayout.LayoutParams(-1, dp(24)))
            delayColumn.addView(delayRow, LinearLayout.LayoutParams(-1, 0, 0.36f))
            delayColumn.addView(delayControls, LinearLayout.LayoutParams(-1, 0, 0.64f))
            effectsBody.addView(reverbColumn,LinearLayout.LayoutParams(0,-1,if(!phonePortrait && !wideLayout)0.37f else 0.43f))
            val effectsDivider = View(this).apply {
                setBackgroundColor(Color.rgb(92, 102, 112))
                alpha = 0.85f
            }
            effectsBody.addView(effectsDivider, LinearLayout.LayoutParams(dp(1), -1).apply {
                leftMargin = dp(5)
                rightMargin = dp(5)
            })
            effectsBody.addView(delayColumn,LinearLayout.LayoutParams(0,-1,if(!phonePortrait && !wideLayout)0.63f else 0.57f))
        }
        panel.addView(effectsBody,LinearLayout.LayoutParams(-1,0,1f))

        return panel
    }

    private fun addEffectsSection(parent: LinearLayout) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            setPadding(0, 0, 0, 0)
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
        }
        box.addView(buildEffectsPanel(), LinearLayout.LayoutParams(-1, -1))
        parent.addView(box, LinearLayout.LayoutParams(0, -1, 1f))
        sections["FX"] = box
    }
    private fun startAudioCaptureTest() {
        // A previous blocking AudioRecord read may still be unwinding after stop().
        // Wait asynchronously; never block the UI thread or overlap capture streams.
        if (captureCleanupPending) {
            handler.postDelayed({ startAudioCaptureTest() }, 100L)
            return
        }
        // Reuse the existing MediaProjection session after a track/route switch.
        // Only request Android approval when no live session exists.
        if (captureRunning || captureRestartPending) return
        captureProjection?.let { existingProjection ->
            captureRestartAttempts = 0
            beginAudioCapture(existingProjection)
            return
        }
        if (Build.VERSION.SDK_INT < 29) {
            AlertDialog.Builder(this).setTitle("TEST NON SUPPORTATO")
                .setMessage("La cattura audio interna richiede Android 10 o superiore.")
                .setPositiveButton("OK", null).show()
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), capturePermissionRequestCode)
            return
        }
        try {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), captureRequestCode)
        } catch (t: Throwable) {
            showCaptureError("IMPOSSIBILE AVVIARE LA RICHIESTA DI CATTURA", t)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == capturePermissionRequestCode) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startAudioCaptureTest()
            } else {
                bpmAnalyzerOn = false
                bpmButton?.text = "BPM START"
                paintBpmState()
                bpmReadout?.text = "— BPM"
                AlertDialog.Builder(this).setTitle("PERMESSO NEGATO")
                    .setMessage("Senza il permesso microfono Android non consente di avviare il test di cattura audio.")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun launchLayoutProjectExport() {
        val intent = android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(android.content.Intent.EXTRA_TITLE, "FREQUALIZER-layout-project.json")
        }
        try {
            startActivityForResult(intent, layoutExportRequestCode)
        } catch (error: Exception) {
            Toast.makeText(this, "Impossibile aprire il salvataggio file: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * First-launch bootstrap for the definitive tablet project bundled with DESIGNER FREQUALIZER.
     * Existing user profiles are preserved; only missing tablet orientations are initialized.
     * This touches the dedicated layout store only, never audio/DSP preferences.
     */
    // Recover only the two affected controls from the user's definitive tablet project.
    // No other saved positions, dimensions, or audio preferences are replaced.
    private fun restorePhaseFaderGeometryOnce() {
        val marker = getSharedPreferences("frequalizer_phase_geometry_repair", MODE_PRIVATE)
        if (marker.getBoolean("v1", false)) return
        try {
            val root = org.json.JSONObject(assets.open("frequalizer-default-tablet-layout.json").bufferedReader(Charsets.UTF_8).use { it.readText() })
            val profiles = root.getJSONObject("profiles")
            val railId = "element_desc_allineamento_fase_riferimento_master_verde_e_riferimento_fx_giallo"
            val captionId = "element_desc_fx_phase_caption"
            for (profile in listOf(UiLayoutProfile.TABLET_LANDSCAPE, UiLayoutProfile.TABLET_PORTRAIT)) {
                val saved = LinkedHashMap(uiLayoutProfileStore.load(profile))
                if (saved.isEmpty()) return
                val source = profiles.getJSONObject(profile.storageKey)
                val oldCaptionId = if (profile == UiLayoutProfile.TABLET_LANDSCAPE) "element_path_1_1_1_0_0_3_4" else "element_path_1_2_0_0_1_2_2_4"
                for ((id, oldId) in listOf(railId to railId, captionId to oldCaptionId)) {
                    val item = source.getJSONObject(oldId)
                    saved[id] = UiElementPlacement(id, item.getDouble("x").toFloat(), item.getDouble("y").toFloat(),
                        item.getDouble("width").toFloat(), item.getDouble("height").toFloat(),
                        item.optInt("zOrder", 0), item.optInt("sizePreset", 2), item.optBoolean("visible", true))
                }
                check(uiLayoutProfileStore.save(profile, saved.values))
            }
            marker.edit().putBoolean("v1", true).commit()
        } catch (error: Exception) {
            captureDiag("Phase fader geometry repair failed: ${error.message}")
        }
    }

    private fun seedDefaultTabletLayoutsIfNeeded() {
        val bootstrap = getSharedPreferences("frequalizer_designer_default_layout_seed_v1", MODE_PRIVATE)
        // One-time migration: Build 1301 could keep an older non-empty tablet profile
        // and therefore skip the definitive project bundled with the app. Apply the
        // user's definitive tablet JSON once, then never overwrite later edits.
        if (bootstrap.getBoolean("definitive_tablet_layout_v2_applied", false)) return
        try {
            val json = assets.open("frequalizer-default-tablet-layout.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val project = org.json.JSONObject(json)
            val profiles = project.optJSONObject("profiles")
                ?: throw IllegalStateException("Profili del layout definitivo mancanti")
            require((profiles.optJSONObject(UiLayoutProfile.TABLET_LANDSCAPE.storageKey)?.length() ?: 0) > 0) {
                "Layout tablet orizzontale mancante"
            }
            require((profiles.optJSONObject(UiLayoutProfile.TABLET_PORTRAIT.storageKey)?.length() ?: 0) > 0) {
                "Layout tablet verticale mancante"
            }
            // importProject validates the complete JSON and atomically updates only
            // non-empty profiles. Empty phone profiles do not erase existing data.
            val count = uiLayoutProfileStore.importProject(project.toString())
            check(count == 269) { "Numero elementi del progetto definitivo inatteso: $count" }
            check(bootstrap.edit().putBoolean("definitive_tablet_layout_v2_applied", true).commit()) {
                "Impossibile registrare la migrazione del layout definitivo"
            }
            captureDiag("DESIGNER definitive tablet layouts applied once: $count elements")
        } catch (error: Exception) {
            // Leave the marker unset so a later launch can retry safely.
            captureDiag("DESIGNER definitive tablet layout migration failed: ${error.message}")
        }
    }

    private fun launchLayoutProjectImport() {
        AlertDialog.Builder(this)
            .setTitle("IMPORTA PROGETTO")
            .setMessage("L'importazione sostituirà i quattro layout attualmente salvati. Prima puoi annullare; esporta un backup se vuoi conservare anche la versione attuale.")
            .setNegativeButton("ANNULLA", null)
            .setPositiveButton("CONTINUA") { _, _ ->
                val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(android.content.Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                }
                try {
                    startActivityForResult(intent, layoutImportRequestCode)
                } catch (error: Exception) {
                    Toast.makeText(this, "Impossibile aprire i file: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    @Deprecated("Deprecated in Android API  Activity Result migration is not required for this diagnostic")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == layoutExportRequestCode) {
            if (resultCode != RESULT_OK || data?.data == null) return
            try {
                check(freeLayoutHost?.saveProfile() == true) { "Salvataggio layout non riuscito: esportazione annullata" }
                val project = uiLayoutProfileStore.exportProject()
                val output = contentResolver.openOutputStream(data.data!!)
                    ?: throw IllegalStateException("Impossibile creare il file")
                output.bufferedWriter(Charsets.UTF_8).use { it.write(project); it.flush() }
                val counts = org.json.JSONObject(project).getJSONObject("elementCounts")
                val currentProfile = UiLayoutProfile.detect(
                    resources.configuration.smallestScreenWidthDp,
                    resources.configuration.screenWidthDp,
                    resources.configuration.screenHeightDp
                )
                val exportedCount = counts.optInt(currentProfile.storageKey, 0)
                check(exportedCount > 0) { "Il profilo corrente risulta vuoto nell'esportazione" }
                Toast.makeText(this, "Progetto esportato e verificato: $exportedCount elementi nel layout corrente", Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(this, "Esportazione non riuscita: ${error.message}", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == layoutImportRequestCode) {
            if (resultCode != RESULT_OK || data?.data == null) return
            try {
                val json = contentResolver.openInputStream(data.data!!)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: throw IllegalStateException("Impossibile leggere il file")
                val count = uiLayoutProfileStore.importProject(json)
                freeLayoutHost?.reloadProfile()
                Toast.makeText(this, "Progetto importato: $count elementi ripristinati nei quattro layout", Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                Toast.makeText(this, "Importazione annullata: ${error.message}", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode != captureRequestCode) return
        if (resultCode != RESULT_OK || data == null) {
            captureConsentLocked = true
            if (bpmAnalyzerOn) {
                bpmAnalyzerOn = false
                bpmButton?.text = "BPM START"
                paintBpmState()
                bpmReadout?.text = "— BPM"
            }
            Toast.makeText(this, "Cattura non autorizzata • attiva BPM START oppure ON su Reverb/Delay per riprovare", Toast.LENGTH_LONG).show()
            return
        }
        if (!captureNeeded()) return
        try {
            // Start a clean service trace for this explicit user-authorized session.
            prefs.edit().putString("capture_service_diag", "").apply()
            captureDiag("AVVIO SESSIONE: ActivityResult autorizzato; taskId=$taskId finishing=$isFinishing changingConfig=$isChangingConfigurations")
            // Promote the mediaProjection foreground service before consuming the one-shot consent token.
            val serviceIntent = android.content.Intent(this, AudioCaptureForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
            captureDiag("FOREGROUND SERVICE richiesto; SDK=${Build.VERSION.SDK_INT}")
            handler.postDelayed({
                try {
                    captureDiag("CREAZIONE MediaProjection dopo promozione servizio; taskId=$taskId finishing=$isFinishing")
                    val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                    val projection = manager.getMediaProjection(resultCode, data)
                    if (projection == null) {
                        showCaptureError("ANDROID NON HA RESTITUITO LA SESSIONE DI CATTURA", null)
                        stopAudioCaptureTest()
                        return@postDelayed
                    }
                    intentionallyStoppingProjection = null
                    captureProjection = projection
                    captureDiag("MediaProjection ottenuta; id=${System.identityHashCode(projection)}; captureNeeded=${captureNeeded()}")
                    projection.registerCallback(object : android.media.projection.MediaProjection.Callback() {
                        override fun onStop() {
                            runOnUiThread {
                                // Ignore the callback caused by our own stop/cleanup.
                                if (intentionallyStoppingProjection === projection) {
                                    intentionallyStoppingProjection = null
                                    return@runOnUiThread
                                }
                                // A delayed callback from an older projection must never tear down
                                // a newer capture session that is already active.
                                if (captureProjection !== projection) {
                                    captureDiag("MEDIA_PROJECTION onStop ignorato: callback di sessione non corrente; activeProjectionPresent=${captureProjection != null} captureRunning=$captureRunning")
                                    return@runOnUiThread
                                }
                                captureDiag("MEDIA_PROJECTION onStop della sessione corrente; captureRunning=$captureRunning restartPending=$captureRestartPending projectionId=${System.identityHashCode(projection)}")
                                captureRunning = false
                                captureRestartPending = false
                                captureProjection = null
                                // A revoked capture must never leave a wet return playing
                                // or FX switches latched ON with no controllable audio stream.
                                reverbOn = false
                                delayOn = false
                                bpmAnalyzerOn = false
                                bpmButton?.text = "BPM START"
                                paintBpmState()
                                bpmReadout?.text = "— BPM"
                                releaseCaptureIoOnly() // stop + flush + release AudioTrack immediately
                                save()                  // preserve all knob values, persist safe OFF state
                                refreshUi()
                                captureConsentLocked = true
                                try { stopService(android.content.Intent(this@MainActivity, AudioCaptureForegroundService::class.java)) } catch (_: Throwable) {}
                                showCaptureRevokedDialog()
                            }
                        }
                    }, handler)
                    beginAudioCapture(projection)
                } catch (t: Throwable) {
                    showCaptureError("ERRORE CREAZIONE SESSIONE DI CATTURA", t)
                    stopAudioCaptureTest()
                }
            }, 500)
        } catch (t: Throwable) {
            showCaptureError("IMPOSSIBILE AVVIARE IL SERVIZIO MEDIA PROJECTION", t)
            stopAudioCaptureTest()
        }
    }

    private fun beginAudioCapture(projection: android.media.projection.MediaProjection) {
        // The old I/O worker owns its local streams until it has left read()/write().
        if (captureCleanupPending) {
            handler.postDelayed({
                if (captureProjection === projection && captureNeeded() && !captureRunning) {
                    beginAudioCapture(projection)
                }
            }, 100L)
            return
        }
        try {
            val sampleRate = 48000
            // I/J share the same stereo streams. K deliberately recreates
            // native mono capture/playback, keeping the DSP in stereo internally.
            val nativeMono = audioRouteTest == 2
            val channels = if (nativeMono) 1 else 2
            val inputMask = if (nativeMono) android.media.AudioFormat.CHANNEL_IN_MONO else android.media.AudioFormat.CHANNEL_IN_STEREO
            val outputMask = if (nativeMono) android.media.AudioFormat.CHANNEL_OUT_MONO else android.media.AudioFormat.CHANNEL_OUT_STEREO
            val format = android.media.AudioFormat.Builder()
                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(inputMask)
                .build()
            val minBuffer = android.media.AudioRecord.getMinBufferSize(
                sampleRate,
                inputMask,
                android.media.AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) throw IllegalStateException("AudioRecord buffer non valido: $minBuffer")
            val config = android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(android.media.AudioAttributes.USAGE_GAME)
                // Capture other apps (Morphe), never FREQUALIZER's own wet return.
                .excludeUid(android.os.Process.myUid())
                .build()
            val record = android.media.AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer * 2, 8192 * channels))
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (record.state != android.media.AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("AudioRecord non inizializzato sul dispositivo")
            }
            val minOut = android.media.AudioTrack.getMinBufferSize(
                sampleRate, outputMask,
                android.media.AudioFormat.ENCODING_PCM_16BIT
            )
            if (minOut <= 0) throw IllegalStateException("AudioTrack buffer non valido: $minOut")
            val outputFormat = android.media.AudioFormat.Builder()
                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(outputMask)
                .build()
            // Route the wet return as normal media so it follows the selected
            // music output (including Bluetooth). The capture config excludes
            // this app UID to prevent recursive feedback.
            val outputAttributes = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val track = android.media.AudioTrack.Builder()
                .setAudioAttributes(outputAttributes)
                .setAudioFormat(outputFormat)
                .setBufferSizeInBytes(maxOf(minOut * 2, 8192 * channels))
                .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                .build()
            if (track.state != android.media.AudioTrack.STATE_INITIALIZED) {
                track.release()
                throw IllegalStateException("AudioTrack non inizializzato sull'uscita audio")
            }
            captureTrack = track
            parallelReverbProcessor = StereoFxProcessor(sampleRate, historicalSelectableSend = true, restored1506Audio = true)
            clearFxLatencyCalibration()
            fxAppliedPhaseDelayMs = 0f
            handler.post { refreshFxPhaseUi() }
            captureRecord = record
            track.play()
            record.startRecording()
            captureDiag("I/O avviato: rate=$sampleRate minInBuffer=$minBuffer inBuffer=${maxOf(minBuffer * 2, 8192 * channels)} minOutBuffer=$minOut outBuffer=${maxOf(minOut * 2, 8192 * channels)} recordState=${record.state} recordingState=${record.recordingState} trackState=${track.state} playState=${track.playState}")
            captureRunning = true
            captureThread = Thread({
                // Smaller audio blocks reduce FX band-switch command latency without changing BPM logic.
                val buffer = ShortArray(1024) // unchanged mono BPM block
                val stereoBuffer = ShortArray(buffer.size * 2)
                val wetBuffer = ShortArray(stereoBuffer.size)
                val monoWetBuffer = ShortArray(buffer.size)
                val processor = parallelReverbProcessor ?: return@Thread
                var lastUi = 0L
                var lastFxStatusMs=0L
                var lastFxGeneration=-1
                var lastReadCompleted = 0L
                var inputFramesRead = 0L
                var outputFramesWritten = 0L
                val latencyEstimator = FrameLatencyEstimator(sampleRate)
                val startupConfirmation = StartupLatencyConfirmation()
                val phaseTracking = StartupLatencyConfirmation.Tracking()
                val audioCheck = AudioCheck(sampleRate)
                activeAudioCheck = audioCheck
                var checkWasEnabled = false
                var latencyEpoch = fxLatencyEpoch
                var lastLatencyPoll = 0L
                var lastLatencyDiagnostic = 0L
                var previousInputRoute = -1
                var previousOutputRoute = -1
                val inputTs = android.media.AudioTimestamp()
                val outputTs = android.media.AudioTimestamp()
                try {
                    while (captureRunning) {
                        val readStarted = android.os.SystemClock.elapsedRealtime()
                        val shortCount = if (nativeMono) record.read(buffer, 0, buffer.size)
                            else record.read(stereoBuffer, 0, stereoBuffer.size)
                        val count = if (shortCount > 0 && !nativeMono) StereoFxProcessor.frames(shortCount) else shortCount
                        val readCompleted = android.os.SystemClock.elapsedRealtime()
                        if (lastReadCompleted > 0L && readCompleted - lastReadCompleted > 100L) {
                            captureDiag("GAP tra letture AudioRecord: ${readCompleted - lastReadCompleted}ms; readDuration=${readCompleted - readStarted}ms count=$count recordState=${record.state} recordingState=${record.recordingState} trackPlayState=${track.playState}")
                        }
                        lastReadCompleted = readCompleted
                        if (count > 0) {
                            inputFramesRead += count.toLong()
                            // Feed the BPM/clock engine immediately from the untouched
                            // capture PCM. Do this before FX DSP and blocking AudioTrack
                            // writes so FX-band changes/output backpressure cannot delay
                            // the detector's streaming timeline.
                            if (nativeMono) StereoFxProcessor.expandMono(buffer, stereoBuffer, count)
                            else StereoFxProcessor.downmix(stereoBuffer, buffer, count)
                            processValidatedBpm(buffer, count, readCompleted)
                            captureRestartAttempts = 0
                            var peak = 0
                            var sum = 0.0
                            for (i in 0 until count) {
                                val sample = buffer[i].toInt()
                                val absolute = kotlin.math.abs(sample)
                                if (absolute > peak) peak = absolute
                                sum += sample.toDouble() * sample.toDouble()
                            }
                            // Keep period, phase projection and DSP parameters coherent within this block.
                            val blockDivision = delayDivision
                            val blockBpm = delayBpm
                            val blockManual = delayManualMode
                            val blockMode = delayMode
                            val blockFxBands = historicalFxBands
                            val blockManualMs = manualDelayTimeMs(blockMode)
                            val blockPeriod = if (blockManual) blockManualMs else fxPeriodMsForDivision(blockDivision, blockBpm)
                            val observeAudio = audioCheckEnabled
                            if (observeAudio != checkWasEnabled) {
                                audioCheck.resetHistory()
                                checkWasEnabled = observeAudio
                            }
                            val blockLimiterTest = limiterTestMode
                            processor.setLimiterTestMode(blockLimiterTest)
                            processor.beginAudioCheck(observeAudio)
                            val stageSample=stagePending
                            processor.stageProbeEnabled=stageSample!=null && blockLimiterTest in 11..12
                            processor.stageProbeUpstream=stageSample?.upstream==true
                            processor.stageProbeRequest=if(processor.stageProbeEnabled) stageSample else null
                            val checkStart = if (observeAudio) System.nanoTime() else 0L
                            processor.process(
                                stereoBuffer, wetBuffer, count,
                                reverbMix, reverbSize, reverbHpHz, reverbLpHz, false,
                                reverbOn, reverbFadeMs, delayMix, blockBpm,
                                delayOn, delayFadeMs, blockDivision, blockManualMs, blockManual, blockMode, delayFeedbackPercent, delayTonePercent,
                                (blockFxBands and 1) != 0, (blockFxBands and 2) != 0, (blockFxBands and 4) != 0,
                                reverbLowEnabled, reverbMidEnabled, reverbHighEnabled,
                                reverbFeedbackPercent, 50, reverbColorPercent,
                                delaySyncOffsetMs, currentFxPhaseOffsetMs(blockDivision, blockPeriod, blockManual), reverbBeatPercent
                            )
                            val checkDspNs = if (observeAudio) System.nanoTime() - checkStart else 0L
                            // Bounded passive diagnostic: the actual native return and
                            // live control values, not the knob drawings. No DSP changes.
                            if(readCompleted-lastFxStatusMs>=1500L || lastFxGeneration!=uiGeneration) {
                                lastFxStatusMs=readCompleted
                                lastFxGeneration=uiGeneration
                                var wetSquare=0.0
                                for(i in 0 until count*2) { val v=wetBuffer[i].toDouble();wetSquare+=v*v }
                                val dryDb=20.0*kotlin.math.log10((kotlin.math.sqrt(sum/count)/32768.0).coerceAtLeast(1e-6))
                                val wetDb=20.0*kotlin.math.log10((kotlin.math.sqrt(wetSquare/(count*2))/32768.0).coerceAtLeast(1e-6))
                                liveFxStatus="UI=$lastFxGeneration I/O=$captureRunning BPM=$bpmAnalyzerOn FX=$delayOn mode=$blockMode div=$blockDivision manual=$blockManual test=$blockLimiterTest mix=$delayMix fb=$delayFeedbackPercent tone=$delayTonePercent bands=$blockFxBands tapMs=${processor.rawTapMs()} dryDb=${dryDb.roundToInt()} wetDb=${wetDb.roundToInt()} underruns=${track.underrunCount}"
                                captureDiag("LIVE FX $liveFxStatus")
                            }
                            fxAppliedPhaseDelayMs = processor.getFxPhaseDelayMs()
                            // I: native stereo. J: same capture and DSP, average
                            // the wet L/R channels only. K: mono native output.
                            val routeLabel = if(nativeMono) "K MONO NATIVO" else if(audioRouteTest == 1) "J DOPPIO MONO" else "I STEREO"
                            if (nativeMono || routeLabel.startsWith("J")) {
                                StereoFxProcessor.downmix(wetBuffer, monoWetBuffer, count)
                                StereoFxProcessor.expandMono(monoWetBuffer, wetBuffer, count)
                            }
                            activeAudioRouteLabel = routeLabel
                            val playbackBuffer = if(nativeMono) monoWetBuffer else wetBuffer
                            var written = 0
                            while (written < shortCount && captureRunning) {
                                val writeStarted = android.os.SystemClock.elapsedRealtime()
                                val n = track.write(playbackBuffer, written, shortCount - written, android.media.AudioTrack.WRITE_BLOCKING)
                                val writeDuration = android.os.SystemClock.elapsedRealtime() - writeStarted
                                if (writeDuration > 80L || n <= 0) captureDiag("AudioTrack.write: n=$n duration=${writeDuration}ms written=$written/$shortCount trackState=${track.state} playState=${track.playState}")
                                if (n <= 0) throw IllegalStateException("AudioTrack write non riuscita: $n")
                                written += n
                                outputFramesWritten += (if(nativeMono) n else StereoFxProcessor.frames(n)).toLong()
                            }

                            stageSample?.let { sample ->
                                if(stagePending===sample) {
                                    val valid=blockLimiterTest in 11..12 && routeLabel=="I STEREO" && delayOn && !reverbOn && sample.key==auditionKey() && (!(sample.feedbackTest || sample.repeatTest) || (blockMode==1 && blockDivision==8))
                                    if(!valid) {
                                        stagePending=null
                                        handler.post { Toast.makeText(this,"Confronto stadi interrotto: impostazioni cambiate.",Toast.LENGTH_LONG).show() }
                                    } else if(processor.offerReturnStages(sample,count)) {
                                        stageReady=sample;stagePending=null
                                        handler.post { Toast.makeText(this,if(sample.phaseTest) "Confronto pronto. Metti Morphe in pausa e apri ASCOLTA FREQUENZE." else if(sample.overlapTest) "Confronto pronto. Metti Morphe in pausa e apri ASCOLTA SOVRAPPOSIZIONE." else if(sample.repeatTest) "Confronto pronto. Metti Morphe in pausa e apri ASCOLTA RIPETIZIONI." else if(sample.feedbackTest) "Confronto pronto. Metti Morphe in pausa e apri ASCOLTA FEEDBACK." else if(sample.bufferProbe) "Confronto pronto. Metti Morphe in pausa e apri ASCOLTA LETTURE." else if(sample.upstream) "Stadi pronti. Metti Morphe in pausa e apri ASCOLTA BUFFER." else "Stadi pronti. Metti Morphe in pausa e apri ASCOLTA STADI WET.",Toast.LENGTH_LONG).show() }
                                    }
                                }
                            }
                            auditionPending?.let { sample ->
                                val valid = blockLimiterTest in 9..12 && routeLabel=="I STEREO" && delayOn && !reverbOn &&
                                    fxOutputLatencyMs.isFinite() &&
                                    kotlin.math.abs(fxOutputLatencyMs*sampleRate/1000f-sample.lagFrames)<sampleRate*0.01f &&
                                    sample.key==auditionKey()
                                if (!valid) {
                                    if(auditionPending===sample) {
                                        auditionPending=null
                                        handler.post { Toast.makeText(this,"Confronto interrotto: impostazioni o latenza cambiate.",Toast.LENGTH_LONG).show() }
                                    }
                                } else if(sample.offer(stereoBuffer,wetBuffer,count)) {
                                    if(auditionPending===sample) {
                                        auditionReady=sample
                                        auditionPending=null
                                        handler.post { Toast.makeText(this,"Confronto pronto. Metti Morphe in pausa e apri ASCOLTA CONFRONTO.",Toast.LENGTH_LONG).show() }
                                    }
                                }
                            }
                            if (observeAudio) {
                                audioCheck.offer(stereoBuffer, wetBuffer, count, fxOutputLatencyMs,
                                    blockDivision, blockMode, blockBpm, delayFeedbackPercent, delayTonePercent,
                                    blockFxBands, delayMix, delayOn, reverbOn,
                                    processor.observedMinGain(), processor.observedFraction(count),
                                    blockLimiterTest, processor.observedSafetyFraction(count), processor.rawTapMs(), processor.rawHandoffFraction(count), processor.rawReadStats(),
                                    processor.observedPrePeak(), processor.observedRegenPeak(), checkDspNs,
                                    track.underrunCount, inputFramesRead, outputFramesWritten)
                            }

                            // Calibrate transport using matching frame ordinals, not
                            // arbitrary timestamp differences. Track only confirmed stable
                            // changes in transport latency, not individual timestamp jitter.
                            val latencyNow = android.os.SystemClock.elapsedRealtime()
                            if (latencyNow - lastLatencyPoll >= 200L) {
                                lastLatencyPoll = latencyNow
                                try {
                                    val inputRoute = record.routedDevice?.id ?: -1
                                    val outputRoute = track.routedDevice?.id ?: -1
                                    val changed = (inputRoute >= 0 && previousInputRoute >= 0 && inputRoute != previousInputRoute) ||
                                        (outputRoute >= 0 && previousOutputRoute >= 0 && outputRoute != previousOutputRoute)
                                    if (inputRoute >= 0) previousInputRoute = inputRoute
                                    if (outputRoute >= 0) previousOutputRoute = outputRoute
                                    if (changed) {
                                        clearFxLatencyCalibration()
                                        captureDiag("LATENCY: cambio route, nuova acquisizione")
                                        handler.post { refreshFxPhaseUi() }
                                    }
                                    val epoch = fxLatencyEpoch
                                    if (latencyEpoch != epoch) {
                                        latencyEstimator.reset()
                                        startupConfirmation.reset()
                                        phaseTracking.reset()
                                        latencyEpoch = epoch
                                    }
                                    val inputStatus = record.getTimestamp(inputTs, android.media.AudioTimestamp.TIMEBASE_MONOTONIC)
                                    val outputValid = track.getTimestamp(outputTs)
                                    if (inputStatus == 0 && outputValid) {
                                        val rawMs = latencyEstimator.observe(
                                            inputTs.framePosition, inputTs.nanoTime,
                                            outputTs.framePosition, outputTs.nanoTime,
                                            inputFramesRead, outputFramesWritten, System.nanoTime()
                                        )
                                        val acceptedMs = latencyEstimator.estimateMs()
                                        var newlyAligned = false
                                        var confirmedMs = Double.NaN
                                        var trackedMs = Double.NaN
                                        synchronized(fxLatencyStateLock) {
                                            if (epoch == fxLatencyEpoch) {
                                                if (acceptedMs.isFinite() && !fxStartupPhaseAligned) {
                                                    // Always report a valid measurement. Do not shift
                                                    // an absolute correction already made by ear.
                                                    if (!fxStartupUserOwned) {
                                                        fxAutoPhaseCompensationMs = -acceptedMs.toFloat()
                                                    }
                                                    fxOutputLatencyMs = acceptedMs.toFloat()
                                                    fxStartupPhaseAligned = true
                                                    newlyAligned = true
                                                }
                                                if (fxStartupPhaseAligned) {
                                                    confirmedMs = startupConfirmation.observe(
                                                        rawMs, latencyNow,
                                                        (autoBpmEnabled && autoPhaseSynced) || delayClockLocked,
                                                        fxStartupUserOwned,
                                                        fxOutputLatencyMs.toDouble())
                                                    if (confirmedMs.isFinite()) {
                                                        fxAutoPhaseCompensationMs = -confirmedMs.toFloat()
                                                        fxOutputLatencyMs = confirmedMs.toFloat()
                                                        newlyAligned = true
                                                        phaseTracking.reset()
                                                    } else if ((autoBpmEnabled && autoPhaseSynced) || delayClockLocked) {
                                                        // Adjust only transport drift; never overwrite the DJ's manual trim, HOLD or flip.
                                                        val previousMs = fxOutputLatencyMs.toDouble()
                                                        trackedMs = phaseTracking.observe(rawMs, latencyNow, previousMs)
                                                        if (trackedMs.isFinite()) {
                                                            fxAutoPhaseCompensationMs -= (trackedMs - previousMs).toFloat()
                                                            fxOutputLatencyMs = trackedMs.toFloat()
                                                            newlyAligned = true
                                                        }
                                                    } else {
                                                        phaseTracking.reset()
                                                    }
                                                }
                                            }
                                        }
                                        if (newlyAligned) {
                                            captureDiag("LATENCY: ${if (trackedMs.isFinite()) "mantenimento fase" else if (confirmedMs.isFinite()) "conferma avvio" else "calibrazione iniziale"} ${fxOutputLatencyMs}ms; inFrame=${inputTs.framePosition}; outFrame=${outputTs.framePosition}")
                                            handler.post {
                                                if (epoch == fxLatencyEpoch && captureRunning) {
                                                    syncFxPhaseSeekToMeasuredPhase()
                                                    refreshFxPhaseUi()
                                                    scheduleUpdate()
                                                }
                                            }
                                        }
                                        if (latencyNow - lastLatencyDiagnostic >= 2000L) {
                                            lastLatencyDiagnostic = latencyNow
                                            captureDiag("LATENCY: raw=${rawMs}ms accepted=${acceptedMs}ms applied=${fxAppliedPhaseDelayMs}ms")
                                        }
                                    } else if (latencyNow - lastLatencyDiagnostic >= 2000L) {
                                        lastLatencyDiagnostic = latencyNow
                                        captureDiag("LATENCY: timestamp non disponibile")
                                    }
                                } catch (_: Throwable) {
                                    // Some routes cannot report timestamps; never invent a value.
                                }
                            }
                            val rms = kotlin.math.sqrt(sum / count)
                            val rmsDb = if (rms > 0.0) 20.0 * kotlin.math.log10(rms / 32768.0) else -120.0
                            val peakDb = if (peak > 0) 20.0 * kotlin.math.log10(peak / 32768.0) else -120.0
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastUi >= 400) {
                                lastUi = now
                                handler.post {
                                    captureStatusView?.text =
                                        "REVERB PARALLELO ATTIVO • 48 kHz $routeLabel\n" +
                                        "Ingresso Morphe RMS: ${"%.1f".format(rmsDb)} dBFS\n" +
                                        "Picco: ${"%.1f".format(peakDb)} dBFS\n" +
                                        "DISSOLVENZA: ${"%.1f".format(reverbFadeMs / 1000f)} s • ${if (reverbOn) "ON" else "OFF"}\n\n" +
                                        "La traccia originale resta attiva; FREQUALIZER riproduce il ritorno riverberato."
                                }
                            }
                        } else if (count < 0 && captureRunning) {
                            captureDiag("AudioRecord.read errore: $count recordState=${record.state} recordingState=${record.recordingState}")
                            throw IllegalStateException("AudioRecord read: $count")
                        }
                    }
                } catch (t: Throwable) {
                    if (captureRunning) scheduleCaptureRestart(projection, t)
                } finally {
                    processor.closeNative()
                    audioCheck.close()
                    if (activeAudioCheck === audioCheck) activeAudioCheck = null
                    captureRunning = false
                }
            }, "Frequalizer-ReverbReturn").apply { priority = Thread.MAX_PRIORITY; start() }
        } catch (t: Throwable) {
            scheduleCaptureRestart(projection, t)
        }
    }

    // Stop the streams first to unblock any blocking read()/write(), but do not
    // release either object while the capture worker may still be using it.
    // Cleanup runs off the UI thread and completes only after the worker exits.
    private fun releaseCaptureIoOnly() {
        stagePending = null
        auditionPending = null
        captureRunning = false

        // A cleanup worker already owns the detached streams. Do not release them twice.
        if (captureCleanupPending && captureThread == null && captureRecord == null && captureTrack == null) {
            return
        }

        val worker = captureThread
        val record = captureRecord
        val track = captureTrack
        captureThread = null
        captureRecord = null
        captureTrack = null

        if (worker != null && worker !== Thread.currentThread() && worker.isAlive) {
            captureCleanupPending = true
            // stop() is the cancellation signal for blocking AudioRecord.read() and
            // AudioTrack.write(). Actual release is deferred until after join().
            try { record?.stop() } catch (_: Throwable) {}
            try { track?.stop() } catch (_: Throwable) {}

            Thread({
                try { worker.join() } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                try { record?.release() } catch (_: Throwable) {}
                try { track?.pause() } catch (_: Throwable) {}
                try { track?.flush() } catch (_: Throwable) {}
                try { track?.release() } catch (_: Throwable) {}
                parallelReverbProcessor = null
                clearFxLatencyCalibration()
                fxAppliedPhaseDelayMs = 0f
                captureCleanupPending = false
                if (!isFinishing) handler.post { refreshFxPhaseUi() }
            }, "Frequalizer-CaptureCleanup").apply {
                isDaemon = true
                start()
            }
            return
        }

        try { record?.stop() } catch (_: Throwable) {}
        try { record?.release() } catch (_: Throwable) {}
        try { track?.pause() } catch (_: Throwable) {}
        try { track?.flush() } catch (_: Throwable) {}
        try { track?.stop() } catch (_: Throwable) {}
        try { track?.release() } catch (_: Throwable) {}
        parallelReverbProcessor = null
        clearFxLatencyCalibration()
        fxAppliedPhaseDelayMs = 0f
        handler.post { refreshFxPhaseUi() }
    }

    private fun scheduleCaptureRestart(projection: android.media.projection.MediaProjection, error: Throwable) {
        captureDiag("RESTART richiesto: ${error.javaClass.simpleName}: ${error.message}; projectionSame=${captureProjection === projection} effectsActive=${effectsActive()}")
        captureRunning = false
        handler.post {
            releaseCaptureIoOnly()
            if (captureProjection !== projection || !captureNeeded()) {
                captureRestartPending = false
                return@post
            }
            if (captureRestartAttempts >= 20) {
                // Keep the user's MediaProjection consent and foreground service alive.
                // A temporary AudioRecord/AudioTrack failure must not destroy the
                // projection token: the next effect ON or route retry can rebuild I/O
                // without showing Android's consent dialog again.
                captureRestartPending = false
                showCaptureError("FLUSSO AUDIO MOMENTANEAMENTE NON DISPONIBILE • SESSIONE AUTORIZZATA CONSERVATA", error)
                return@post
            }
            captureRestartAttempts++
            val waitMs = (250L + captureRestartAttempts * 250L).coerceAtMost(5000L)
            captureRestartPending = true
            handler.postDelayed({
                captureRestartPending = false
                if (captureProjection === projection && captureNeeded() && !captureRunning) {
                    beginAudioCapture(projection)
                }
            }, waitMs)
        }
    }

    private fun showCaptureMeter() {
        val view = TextView(this).apply {
            text = "Richiesta di avvio Reverb parallelo…\n\nApri YouTube Morphe e fai partire un brano. FREQUALIZER elaborerà la copia catturata e riprodurrà il ritorno riverberato. L'audio originale continuerà a suonare."
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        captureStatusView = view
        // If the capture is already running, simply reopen its status window.
        captureDialog?.let { if (it.isShowing) { it.dismiss() } }
        val dialog = AlertDialog.Builder(this)
            .setTitle("TEST CATTURA AUDIO")
            .setView(view)
            .setPositiveButton("FERMA TEST", null)
            .setNegativeButton("NASCONDI", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                stopAudioCaptureTest()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { dialog.dismiss() }
        }
        // Dismissing or hiding this window no longer ends MediaProjection.
        dialog.setOnDismissListener {
            if (captureDialog === dialog) captureDialog = null
            if (captureStatusView === view) captureStatusView = null
        }
        captureDialog = dialog
        dialog.show()
    }

    // A revoked MediaProjection token cannot be reused on Android 14+.
    // Keep the user's FX/AUTO selections intact and offer a fresh, explicit
    // consent flow instead of leaving the user with only a generic error dialog.
    private fun showCaptureRevokedDialog() {
        val detail = "Android ha terminato la sessione di cattura.\\n" +
            "Le impostazioni degli effetti sono conservate, ma il flusso audio resta fermo finché non autorizzi una nuova sessione.\\n\\n" +
            "DIAGNOSTICA CATTURA (ultimi eventi):\\n" + captureDiagSnapshot()
        val dialog = AlertDialog.Builder(this)
            .setTitle("SESSIONE DI CATTURA INTERROTTA")
            .setMessage(detail)
            .setPositiveButton("RIATTIVA CATTURA") { _, _ ->
                captureConsentLocked = false
                if (captureNeeded()) {
                    startAudioCaptureTest()
                } else {
                    Toast.makeText(this, "Attiva prima Reverb, Delay o AUTO BPM.", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("CHIUDI", null)
            .setNeutralButton("COPIA DETTAGLI", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("FREQUALIZER Capture Error", detail))
                Toast.makeText(this, "Dettagli copiati", Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
    }

    private fun showCaptureError(title: String, error: Throwable?) {
        val detail = buildString {
            append(title)
            if (error != null) {
                append("\n\n")
                append(error.javaClass.name)
                append(": ")
                append(error.message ?: "(nessun messaggio)")
                append("\n\nDETTAGLI TECNICI:\n")
                append(android.util.Log.getStackTraceString(error))
            }
            append("\\n\\nDIAGNOSTICA CATTURA (ultimi eventi):\\n")
            append(captureDiagSnapshot())
        }
        val detailsView = ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = detail
                textSize = 12f
                setTextColor(Color.WHITE)
                setTextIsSelectable(true)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("TEST CATTURA AUDIO • ERRORE")
            .setView(detailsView)
            .setPositiveButton("CHIUDI", null)
            .setNeutralButton("COPIA DETTAGLI", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("FREQUALIZER Capture Error", detail))
                Toast.makeText(this, "Dettagli copiati", Toast.LENGTH_SHORT).show()
            }
        }
        dialog.show()
    }

    private fun stopAudioCaptureTest() {
        captureRunning = false
        captureRestartPending = false
        releaseCaptureIoOnly()
        captureRestartAttempts = 0
        val projection = captureProjection
        captureProjection = null
        if (projection != null) {
            intentionallyStoppingProjection = projection
            try { projection.stop() } catch (_: Throwable) {}
        }
        try { stopService(android.content.Intent(this, AudioCaptureForegroundService::class.java)) } catch (_: Throwable) {}
        captureStatusView = null
        captureDialog = null
    }


    private fun connectAudio(){
        if(Build.VERSION.SDK_INT<28){status.text="Dynamics Processing richiede Android 9 o superiore";return}
        try{
            val cfg=DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,2,true,4,true,1,true,3,limiterOn).build()
            dpEffect=DynamicsProcessing(10,0,cfg).also{it.enabled=false}
            audioReady=true;status.text="Audio engine disponibile • verifica uscita globale sul dispositivo";applyDsp()
        }catch(t:Throwable){
            audioReady=false
            android.util.Log.e("FREQUALIZER_AUDIO_INIT","DynamicsProcessing initialization failed",t)
            status.text="DSP NON DISPONIBILE • ${t.javaClass.simpleName}: ${t.message ?: "errore senza dettagli"}"
        }
    }

    private fun applyDsp(){ scheduleUpdate() }

    private fun applyDspNow(){
        val fx=dpEffect?:return
        if(Build.VERSION.SDK_INT<28)return
        try{
            // The stable app and Designer are installed side by side and both use
            // the global output-mix DynamicsProcessing session (session 0). Give
            // Designer a higher control priority than the stable app's priority 0.
            if (!fx.hasControl()) {
                android.util.Log.e("FREQUALIZER_DSP", "Designer DynamicsProcessing has no control of global output mix (priority 10)")
                runOnUiThread {
                    if (::status.isInitialized) status.text = "DSP CONTROL NON DISPONIBILE • chiudi l'altra istanza audio"
                }
                return
            }
            val eqFreqs = if(eqDoubleMid) floatArrayOf(100f,250f,2500f,10000f) else floatArrayOf(250f,4000f,20000f)
            val eqCount = if(eqDoubleMid) 4 else 3
            for(ch in 0..1){
                for(i in 0 until eqCount){
                    val valueIndex = if(eqDoubleMid) listOf(0,1,3,2)[i] else i
                    var eqGain=if(eqOn && eqControlOn[valueIndex])eq[valueIndex].coerceIn(-14f,14f) else 0f
                    val hpfActive = filters[0]>.01f
                    if(hpfActive && valueIndex==0) {
                        // Keep the original EQ layout, but turn its LOW band into
                        // a cutoff-tracking resonant peak while HPF resonance is raised.
                        // The boost offsets the HPF attenuation so the kick remains audible.
                        eqGain -= filters[0]*36f
                        eqGain += 3.2f * resonance.coerceIn(0f,1f).pow(1.8f)
                    }
                    val bandFrequency = if(hpfActive && resonance>.001f && valueIndex==0)
                        20f * Math.pow(50.0, filters[0].toDouble()).toFloat()
                    else eqFreqs[i]
                    fx.setPreEqBandByChannelIndex(ch,i,DynamicsProcessing.EqBand(true,bandFrequency,eqGain.coerceIn(-36f,12f)))
                }
                val isoFreqs=floatArrayOf(250f,4000f,20000f)
                for(i in 0..2){
                    val isoCeiling = if (isoLimiterOn) (if (i == 0) 0f else 6f) else 24f
                    val isoGain=if(isoOn && isoControlOn[i])iso[i].coerceIn(-24f,isoCeiling) else 0f
                    fx.setPostEqBandByChannelIndex(ch,i,DynamicsProcessing.EqBand(true,isoFreqs[i],isoGain))
                }
            }
            // LOUDNESS is bypassed at zero.
            val loudnessLevel=if(loudnessOn) loudness.coerceIn(0f,100f)/100f else 0f
            val masterLow=if(loudnessLevel>0f)loudnessLevel*12f else 0f
            val masterHigh=if(loudnessLevel>0f)loudnessLevel*8f else 0f
            for(ch in 0..1){
                val lowCeiling = if (isoLimiterOn) 0f else 24f
                val midHighCeiling = if (isoLimiterOn) 6f else 24f
                val low=if(isoOn && isoControlOn[0])iso[0].coerceIn(-24f,lowCeiling) else 0f
                val mid=if(isoOn && isoControlOn[1])iso[1].coerceIn(-24f,midHighCeiling) else 0f
                val high=if(isoOn && isoControlOn[2])iso[2].coerceIn(-24f,midHighCeiling) else 0f
                fx.setPostEqBandByChannelIndex(ch,0,DynamicsProcessing.EqBand(true,250f,low+masterLow))
                fx.setPostEqBandByChannelIndex(ch,1,DynamicsProcessing.EqBand(true,4000f,mid))
                fx.setPostEqBandByChannelIndex(ch,2,DynamicsProcessing.EqBand(true,20000f,high+masterHigh))
            }
            fx.setInputGainAllChannelsTo(gain.coerceIn(-12f,12f))
            // Smooth single-knob compressor curve: at 0% the band is neutral;
            // as COMP rises, compression ratio and make-up gain both increase
            // continuously, reaching the tuned 3:1 / +12 dB setting at 100%.
            // Attack, release and threshold remain fixed for consistent behavior.
            val compLevel = (compMakeup.coerceIn(0f,100f) / 100f)
            val compActive = compressorOn && compLevel > 0f
            val compRatioNow = 1f + 2f * compLevel
            val makeupDb = 12f * compLevel
            val compBand = DynamicsProcessing.MbcBand(
                true,20000f,10f,150f,
                if(compActive) compRatioNow else 1f,
                -18f,
                6f,-90f,1f,0f,
                if(compActive) makeupDb else 0f
            )
            for(ch in 0..1) fx.setMbcBandByChannelIndex(ch,0,compBand)
            if(limiterOn){
                val lim=DynamicsProcessing.Limiter(true,true,0,5f,80f,20f,-1f,0f)
                fx.setLimiterAllChannelsTo(lim)
            }
            fx.enabled=appEnabled && (eqOn||isoOn||filters[0]>.01f||resonance>.001f||abs(gain)>.01f||limiterOn||(loudnessOn && loudness>0.001f)||compActive)

            val message=if(!appEnabled)"APP OFF • BYPASS" else if(fx.enabled)"Processing ON • EQ / ISO / COMP" else "BYPASS"
            runOnUiThread { if(::status.isInitialized) status.text=message }
        }catch(t:Throwable){
            android.util.Log.e("FREQUALIZER_DSP","DynamicsProcessing update failed",t)
            runOnUiThread {
                if(::status.isInitialized) status.text="DSP UPDATE ERROR • ${t.javaClass.simpleName}: ${t.message ?: "errore senza dettagli"}"
            }
        }
    }

    @Volatile private var audioCheckEnabled = false
    @Volatile private var limiterTestMode = 17
    @Volatile private var audioRouteTest = 0
    @Volatile private var activeAudioRouteLabel = "I STEREO"
    private val audioRouteNames = arrayOf("I: STEREO", "J: DOPPIO MONO (uscita stereo)", "K: MONO NATIVO Android")
    private fun selectAudioRoute(choice: Int) {
        val old = audioRouteTest
        audioRouteTest = choice.coerceIn(0,2)
        // Only changes to the native stream format need an I/O restart.
        // Reuse the existing projection and cleanup guard; no new consent.
        if ((old == 2) != (audioRouteTest == 2)) {
            val projection = captureProjection
            if (projection != null && captureNeeded() && !captureRestartPending) {
                releaseCaptureIoOnly()
                beginAudioCapture(projection)
            }
        }
    }
    @Volatile private var stagePending: ReturnStageAudition? = null
    @Volatile private var stageReady: ReturnStageAudition? = null
    @Volatile private var auditionPending: DiagnosticAudition? = null
    @Volatile private var auditionReady: DiagnosticAudition? = null
    private var auditionPlayer: android.media.AudioTrack? = null
    private var auditionMutedTrack: android.media.AudioTrack? = null
    private fun auditionKey() = "$delayDivision/$delayMode/$historicalFxBands/$delayMix/$delayFeedbackPercent/$delayTonePercent/$delayManualMode/$fxLatencyEpoch/$limiterTestMode"
    private fun beginStageCapture(upstream:Boolean=false,bufferProbe:Boolean=false,feedbackTest:Boolean=false,repeatTest:Boolean=false,overlapTest:Boolean=false,phaseTest:Boolean=false) {
        if(!captureRunning || limiterTestMode !in 11..12 || audioRouteTest!=0 || !delayOn || reverbOn) {
            Toast.makeText(this,"Serve Delay N oppure O attivo, STEREO, Reverb OFF.",Toast.LENGTH_LONG).show();return
        }
        if(stagePending!=null || auditionPending!=null) {
            Toast.makeText(this,"Registrazione gia in corso.",Toast.LENGTH_SHORT).show();return
        }
        if((feedbackTest || repeatTest) && (delayMode!=1 || delayDivision!=8)) { Toast.makeText(this,"Per questa prova scegli LONG e 8 beat.",Toast.LENGTH_LONG).show();return }
        stageReady=null
        stagePending=ReturnStageAudition(48000,240000,auditionKey(),upstream,bufferProbe,feedbackTest,repeatTest,overlapTest,phaseTest)
        Toast.makeText(this,if(phaseTest) "Confronto FREQUENZE: 40 s riempimento + 5 s registrazione. Lascia i controlli invariati." else if(overlapTest) "Confronto SOVRAPPOSIZIONE: 40 s riempimento + 5 s registrazione. Lascia i controlli invariati." else if(repeatTest) "Confronto RIPETIZIONI: 40 s riempimento + 5 s registrazione. Lascia i controlli invariati." else if(feedbackTest) "Confronto FEEDBACK: 40 s riempimento + 5 s registrazione. Lascia i controlli invariati." else if(bufferProbe) "Confronto letture: 18 s riempimento + 5 s registrazione. Lascia i controlli invariati." else if(upstream) "Registrazione buffer 5 secondi. Non cambiare i controlli." else "Registrazione stadi WET 5 secondi. Non cambiare i controlli.",Toast.LENGTH_LONG).show()
    }
    private fun beginAuditionCapture() {
        val latency=fxOutputLatencyMs
        if(!captureRunning || limiterTestMode !in 9..12 || audioRouteTest!=0 || !delayOn || reverbOn ||
            !latency.isFinite() || latency<0f || latency>2000f) {
            Toast.makeText(this,"Serve Delay L, M, N o O attivo, STEREO, Reverb OFF e latenza calibrata.",Toast.LENGTH_LONG).show()
            return
        }
        if(auditionPending!=null || stagePending!=null) {
            Toast.makeText(this,"Registrazione gia in corso.",Toast.LENGTH_SHORT).show()
            return
        }
        auditionReady=null
        auditionPending=DiagnosticAudition(48000,(latency*48f).roundToInt(),480000,auditionKey())
        Toast.makeText(this,"Registrazione 10 secondi. Lascia Morphe e Delay attivi, non cambiare i controlli.",Toast.LENGTH_LONG).show()
    }
    private fun stopAuditionPlayback() {
        val player=auditionPlayer
        auditionPlayer=null
        try { player?.stop() } catch (_:Throwable) {}
        try { player?.release() } catch (_:Throwable) {}
        val muted=auditionMutedTrack
        auditionMutedTrack=null
        try { muted?.setVolume(1f) } catch (_:Throwable) {}
    }
    private fun playAudition(sample:DiagnosticAudition,kind:Int) = playAuditionPcm(sample.render(kind),sample.rate)
    private fun playAuditionPcm(pcm:ShortArray,rate:Int) {
        stopAuditionPlayback()
        try {
            val player=android.media.AudioTrack.Builder()
                .setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(android.media.AudioFormat.Builder()
                    .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(pcm.size*2)
                .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                .build()
            auditionPlayer=player
            check(player.write(pcm,0,pcm.size)==pcm.size) {"Scrittura PCM incompleta"}
            check(player.state==android.media.AudioTrack.STATE_INITIALIZED)
            // Exclude the live wet stream only during audition; its DSP continues.
            // User pauses Morphe to isolate the locally recorded signals.
            auditionMutedTrack=captureTrack
            auditionMutedTrack?.setVolume(0f)
            player.play()
        } catch(t:Throwable) {
            stopAuditionPlayback()
            Toast.makeText(this,"Ascolto non riuscito: "+(t.message ?: "AudioTrack"),Toast.LENGTH_LONG).show()
        }
    }
    private fun showStageAudition(upstream:Boolean=false,bufferProbe:Boolean=false,feedbackTest:Boolean=false,repeatTest:Boolean=false,overlapTest:Boolean=false,phaseTest:Boolean=false) {
        val sample=stageReady
        if(sample==null || sample.upstream!=upstream || sample.bufferProbe!=bufferProbe || sample.feedbackTest!=feedbackTest || sample.repeatTest!=repeatTest || sample.overlapTest!=overlapTest || sample.phaseTest!=phaseTest) {
            Toast.makeText(this,if(stagePending!=null) "Registrazione in corso." else if(upstream) "Registra prima il buffer." else "Registra prima gli stadi WET.",Toast.LENGTH_LONG).show();return
        }
        val panel=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(10),dp(18),dp(10)) }
        val report=sample.summary()
        panel.addView(TextView(this).apply {text=(if(upstream) "Metti Morphe in pausa. Sorgente e SEND a confronto con il buffer e il TONE. Volume RMS uguale; nessuna somma con DRY.\n\n" else "Metti Morphe in pausa. Stesso estratto WET, stesso volume RMS. Nessuna somma con DRY.\n\n")+report})
        val names=if(phaseTest) arrayOf("1 SOMMA ORIGINALE","2 ALL-PASS COMPLETO","3 FASE SOTTO 700 Hz","4 FASE 700-3500 Hz","5 FASE SOPRA 3500 Hz") else if(overlapTest) arrayOf("1 ECO SINGOLA","2 SOMMA ORIGINALE 4 ECO","3 MICRO-OFFSET ECO 2-4","4 FASE ALL-PASS ECO 2-4","5 CONTROLLO SOVRAPPOSIZIONE") else if(repeatTest) arrayOf("1 PRIMA ECO ISOLATA","2 SECONDA ECO ISOLATA","3 SOMMA DI 2 ECO","4 SOMMA DI 4 ECO","5 FB REALE") else if(feedbackTest) arrayOf("1 FB FISSO SENZA FILTRO","2 FB FISSO FILTRATO","3 FB MOBILE SENZA FILTRO","4 FB MOBILE FILTRATO","5 FB REALE") else if(bufferProbe) arrayOf("1 DRY","2 NO FB - FISSA","3 NO FB - MOBILE INTERA","4 NO FB - MOBILE INTERPOLATA","5 BUFFER REALE CON FB") else if(upstream) arrayOf("1 SORGENTE DRY","2 SEND BANDE","3 BUFFER LETTURA SINGOLA","4 BUFFER LETTURA MISCELATA","5 DOPO TONE") else arrayOf("1 PRIMA LIMITER","2 DOPO LIMITER","3 PRIMA TAGLIO FINALE","4 DOPO TAGLIO FINALE")
        names.forEachIndexed { index,name -> panel.addView(Button(this).apply {text=name;setOnClickListener{playAuditionPcm(sample.render(index),sample.rate)}}) }
        panel.addView(Button(this).apply {text="STOP";setOnClickListener{stopAuditionPlayback()}})
        val dlg=AlertDialog.Builder(this).setTitle(if(phaseTest) "FREQUENZE — VOLUME UGUALE" else if(overlapTest) "SOVRAPPOSIZIONE — VOLUME UGUALE" else if(repeatTest) "RIPETIZIONI — VOLUME UGUALE" else if(feedbackTest) "FEEDBACK — VOLUME UGUALE" else if(bufferProbe) "LETTURE — VOLUME UGUALE" else if(upstream) "BUFFER — VOLUME UGUALE" else "STADI WET — VOLUME UGUALE").setView(ScrollView(this).apply{addView(panel)}).setNeutralButton("COPIA RISULTATO",null).setPositiveButton("CHIUDI",null).create()
        dlg.setOnDismissListener { stopAuditionPlayback() }
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val clipboard=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("FREQUALIZER STADI WET",report))
            Toast.makeText(this,"Risultato copiato",Toast.LENGTH_SHORT).show()
        }
    }
    private fun showAudition() {
        val sample=auditionReady
        if(sample==null) {
            Toast.makeText(this,if(auditionPending!=null) "Registrazione in corso." else "Registra prima il confronto.",Toast.LENGTH_LONG).show()
            return
        }
        val panel=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(10),dp(18),dp(10)) }
        panel.addView(TextView(this).apply {
            text="Prima metti Morphe in pausa. Stesso estratto, WET reale prima del mixer e somma stimata. DRY, WET e SOMMA hanno lo stesso margine fisso anti-clipping. WET ORIGINALE usa il livello PCM senza attenuazione."
        })
        val names=arrayOf("DRY SOLO","WET SOLO","DRY + WET (SOMMA STIMATA)","WET ORIGINALE")
        names.forEachIndexed { index,name ->
            panel.addView(Button(this).apply {text=name;setOnClickListener{playAudition(sample,index)}})
        }
        panel.addView(Button(this).apply {text="STOP";setOnClickListener{stopAuditionPlayback()}})
        val dlg=AlertDialog.Builder(this).setTitle("CONFRONTO AUDIO L/M/N/O").setView(panel).setPositiveButton("CHIUDI",null).create()
        dlg.setOnDismissListener { stopAuditionPlayback() }
        dlg.show()
    }
    @Volatile private var activeAudioCheck: AudioCheck? = null
    private fun showAudioCheck() {
        val content = TextView(this).apply {
            textSize = 12f
            setPadding(dp(12),dp(10),dp(12),dp(10))
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val dlg = AlertDialog.Builder(this).setTitle("AUDIO CHECK")
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton("CHIUDI",null)
            .setNeutralButton("COPIA",null).create()
        val refresh = object : Runnable {
            override fun run() {
                if (!dlg.isShowing) return
                content.text = if (!audioCheckEnabled) "Attiva AUDIO CHECK nelle OPTIONS."
                    else "I/O ATTIVO: $activeAudioRouteLabel\n" + (activeAudioCheck?.report ?: "Avvia la musica e il Delay. In attesa di audio...")
                handler.postDelayed(this, 750L)
            }
        }
        dlg.setOnDismissListener { handler.removeCallbacks(refresh) }
        dlg.show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("FREQUALIZER AUDIO CHECK",content.text))
            Toast.makeText(this,"Diagnostica copiata",Toast.LENGTH_SHORT).show()
        }
        refresh.run()
    }

    private fun showOptions(){
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(4))}
        val names=listOf("Controlli EQ","Controlli Isolator","Controlli Filtri","Controlli Gain","Personalizza colori")
        names.forEachIndexed{index,name->
            val b=Button(this).apply{text=name;textSize=13f;setOnClickListener{
                when(index){
                    in 0..3->{
                        val key=listOf("EQ","ISOLATOR","FILTERS","GAIN")[index]
                        val opts=arrayOf("Manopole rotative","Slider")
                        AlertDialog.Builder(this@MainActivity).setTitle(key+" • tipo controllo").setSingleChoiceItems(opts,if(modes[key]==true)1 else 0){a,c->modes[key]=c==1;save();refreshUi();applyDsp();a.dismiss()}.setNegativeButton("Annulla",null).show()
                    }
                    4->showColorOptions()
                }
            }}
            panel.addView(b,LinearLayout.LayoutParams(-1,dp(44)))
        }
        val checkSwitch = Switch(this).apply {
            text = "AUDIO CHECK • diagnostica passiva"
            isChecked = audioCheckEnabled
            setOnCheckedChangeListener { _, checked -> audioCheckEnabled = checked }
        }
        panel.addView(checkSwitch,LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {
            text="STATO FLUSSO AUDIO"
            setOnClickListener {
                val detail="Cattura attuale: $captureRunning\n$liveFxStatus\n\n"+captureDiagSnapshot()
                AlertDialog.Builder(this@MainActivity).setTitle("STATO FLUSSO AUDIO").setMessage(detail)
                    .setPositiveButton("CHIUDI",null).setNeutralButton("COPIA"){_,_->
                        val cb=getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cb.setPrimaryClip(android.content.ClipData.newPlainText("FREQUALIZER STATUS",detail))
                    }.show()
            }
        },LinearLayout.LayoutParams(-1,dp(44)))
        val limiterTestNames = arrayOf("NORMALE (1558)", "A: LIMITER FX ON / -8 dB", "B: LIMITER FX BYPASS / -8 dB", "C: RAW PCM / SINGOLO TAP", "D: RAW PCM + LOW/MID/HIGH", "E: RAW + BANDS + SYNC/FADER", "F: RAW + BANDS + SINGLE TAP", "G: RAW + BANDS + INTEGER TAP", "H: RAW + MID/HIGH DIRECT", "L: AUDIO STORICO 1404 / SYNC ATTUALE", "M: L / -12 dB PRIMA DEL LIMITER", "N: M / +6 dB DOPO IL LIMITER", "O: M / +9 dB DOPO IL LIMITER", "P: N / DELAY NEUTRO - TONE OFF", "Q: P / FEEDBACK MODERATO", "R: P / CAMBIO EFFETTO RAPIDO", "S: R / LIMITER DOPO MAKEUP", "LABSOUND NATIVO: 3 FX")
        panel.addView(Button(this).apply {
            text = "TEST FX: " + limiterTestNames[limiterTestMode]
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("TEST FX — solo Delay")
                    .setSingleChoiceItems(limiterTestNames,limiterTestMode) { dialog, choice ->
                        limiterTestMode = choice
                        text = "TEST FX: " + limiterTestNames[choice]
                        dialog.dismiss()
                    }.setNegativeButton("ANNULLA",null).show()
            }
        },LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {
            text = "TEST I/O: " + audioRouteNames[audioRouteTest]
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("TEST I/O — usa TEST FX F per il confronto")
                    .setSingleChoiceItems(audioRouteNames,audioRouteTest) { dialog, choice ->
                        selectAudioRoute(choice)
                        text = "TEST I/O: " + audioRouteNames[choice]
                        dialog.dismiss()
                    }.setNegativeButton("ANNULLA",null).show()
            }
        },LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {
            text = "LEGGI / COPIA AUDIO CHECK"
            setOnClickListener { showAudioCheck() }
        },LinearLayout.LayoutParams(-1,dp(44)))
        panel.addView(Button(this).apply {
            text = "REGISTRA CONFRONTO L/M/N/O (10 s)"
            setOnClickListener { beginAuditionCapture() }
        },LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {
            text = "ASCOLTA CONFRONTO L/M/N/O"
            setOnClickListener { showAudition() }
        },LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="REGISTRA STADI WET (5 s)";setOnClickListener{beginStageCapture()}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="ASCOLTA STADI WET";setOnClickListener{showStageAudition()}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="REGISTRA BUFFER (5 s)";setOnClickListener{beginStageCapture(true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="ASCOLTA BUFFER";setOnClickListener{showStageAudition(true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="REGISTRA LETTURE (23 s)";setOnClickListener{beginStageCapture(true,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="ASCOLTA LETTURE";setOnClickListener{showStageAudition(true,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="REGISTRA FEEDBACK (45 s)";setOnClickListener{beginStageCapture(true,false,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="ASCOLTA FEEDBACK";setOnClickListener{showStageAudition(true,false,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="REGISTRA RIPETIZIONI (45 s)";setOnClickListener{beginStageCapture(true,false,false,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="ASCOLTA RIPETIZIONI";setOnClickListener{showStageAudition(true,false,false,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="REGISTRA SOVRAPPOSIZIONE (45 s)";setOnClickListener{beginStageCapture(true,false,false,true,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="ASCOLTA SOVRAPPOSIZIONE";setOnClickListener{showStageAudition(true,false,false,true,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="REGISTRA FREQUENZE (45 s)";setOnClickListener{beginStageCapture(true,false,false,true,true,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        panel.addView(Button(this).apply {text="ASCOLTA FREQUENZE";setOnClickListener{showStageAudition(true,false,false,true,true,true)}},LinearLayout.LayoutParams(-1,dp(48)))
        val defaultsRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(6),dp(8),dp(4))}
        defaultsRow.addView(label("DEFAULT SETTINGS ALL'AVVIO",13f,Color.WHITE),LinearLayout.LayoutParams(0,dp(46),1f))
        val defaultsSwitch=Switch(this).apply{
            isChecked=defaultSettingsOnStart
            setOnCheckedChangeListener{_,checked->defaultSettingsOnStart=checked;save()}
        }
        defaultsRow.addView(defaultsSwitch)
        panel.addView(defaultsRow)
        val limiterRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(8),dp(8),dp(4))}
        limiterRow.addView(label("LIMITER",14f,Color.WHITE),LinearLayout.LayoutParams(0,dp(48),1f))
        val led=View(this).apply{background=android.graphics.drawable.GradientDrawable().apply{shape=android.graphics.drawable.GradientDrawable.OVAL;setColor(if(limiterOn)Color.rgb(40,220,90) else Color.rgb(75,75,75))}}
        limiterRow.addView(led,LinearLayout.LayoutParams(dp(14),dp(14)).apply{rightMargin=dp(12)})
        val toggle=Switch(this).apply{
            text=if(limiterOn)"ON" else "OFF";isChecked=limiterOn
            setOnCheckedChangeListener{_,checked->
                limiterOn=checked;text=if(checked)"ON" else "OFF"
                (led.background as? android.graphics.drawable.GradientDrawable)?.setColor(if(checked)Color.rgb(40,220,90) else Color.rgb(75,75,75))
                save();rebuildEffect()
            }
        }
        limiterRow.addView(toggle);panel.addView(limiterRow)
        val wheelTitle=label("ROTELLINA MOUSE • VELOCITÀ POTENZIOMETRI",13f,Color.WHITE)
        panel.addView(wheelTitle,LinearLayout.LayoutParams(-1,dp(34)))
        val wheelRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(2),dp(8),dp(2))}
        wheelRow.addView(label("Attiva regolazione con rotellina",13f,Color.WHITE),LinearLayout.LayoutParams(0,dp(48),1f))
        val wheelSwitch=Switch(this).apply{
            isChecked=mouseWheelAdjustOn
            setOnCheckedChangeListener{_,checked->mouseWheelAdjustOn=checked;save()}
        }
        wheelRow.addView(wheelSwitch);panel.addView(wheelRow)
        val wheelValue=label("Velocità: ${"%.1f".format(java.util.Locale.US,mouseWheelSensitivity)}X",12f,gold)
        panel.addView(wheelValue,LinearLayout.LayoutParams(-1,dp(28)))
        val wheelScaleLabels=LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL
            gravity=Gravity.CENTER
            addView(label("−3",10f,Color.LTGRAY),LinearLayout.LayoutParams(0,dp(18),1f))
            addView(label("1X • STANDARD",10f,gold),LinearLayout.LayoutParams(0,dp(18),1f))
            addView(label("+3",10f,Color.LTGRAY),LinearLayout.LayoutParams(0,dp(18),1f))
        }
        panel.addView(wheelScaleLabels,LinearLayout.LayoutParams(-1,dp(20)))
        val wheelSeek=SeekBar(this).apply{
            max=6;progress=((mouseWheelSensitivity-0.7f)*10f).roundToInt().coerceIn(0,6);isEnabled=mouseWheelAdjustOn
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
                override fun onProgressChanged(seek:SeekBar?,progress:Int,fromUser:Boolean){
                    if(fromUser){mouseWheelSensitivity=(0.7f+progress*0.1f).coerceIn(0.7f,1.3f);wheelValue.text="Velocità: ${"%.1f".format(java.util.Locale.US,mouseWheelSensitivity)}X";save()}
                }
                override fun onStartTrackingTouch(seek:SeekBar?){}
                override fun onStopTrackingTouch(seek:SeekBar?){}
            })
        }
        panel.addView(wheelSeek,LinearLayout.LayoutParams(-1,dp(42)))
        wheelSwitch.setOnCheckedChangeListener{_,checked->
            mouseWheelAdjustOn=checked;wheelSeek.isEnabled=checked;save()
        }
        val doubleMidRow=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(8),dp(8),dp(4))}
        doubleMidRow.addView(label("EQ • DOPPIO MEDIO",13f,Color.WHITE),LinearLayout.LayoutParams(0,dp(48),1f))
        val doubleMidSwitch=Switch(this).apply{isChecked=eqDoubleMid;setOnCheckedChangeListener{_,checked->eqDoubleMid=checked;save();refreshUi();applyDsp()}}
        doubleMidRow.addView(doubleMidSwitch);panel.addView(doubleMidRow)
        AlertDialog.Builder(this).setTitle("OPTIONS").setView(ScrollView(this).apply{addView(panel)}).setNegativeButton("CHIUDI",null).show()
    }
    private fun rebuildEffect(){
        try{dpEffect?.release()}catch(_:Throwable){}
        dpEffect=null;connectAudio()
    }
    private fun fmt(v:Float)="%.1f".format(v)
    override fun onDestroy(){
        stagePending=null
        auditionPending=null
        stopAuditionPlayback()
        if (captureProjection != null || captureNeeded()) {
            captureDiag("ACTIVITY onDestroy; projectionPresent=${captureProjection != null} captureRunning=$captureRunning needed=${captureNeeded()} finishing=$isFinishing changingConfig=$isChangingConfigurations taskId=$taskId config=${captureConfigSummary()}")
        }
        // An intentional close starts a fresh session next time; background
        // process reclamation and configuration changes keep the saved state.
        if (isFinishing) {
            prefs.edit().putBoolean("session_in_background", false).apply()
            stopAudioCaptureTest()
        }
        try{dspHandler.removeCallbacksAndMessages(null);dspThread.quitSafely();dpEffect?.enabled=false;dpEffect?.release()}catch(_:Throwable){}
        super.onDestroy()
    }
}

private class RotaryControl(
    context:android.content.Context,
    private val title:String,
    initial:Float,
    private val minV:Float,
    private val maxV:Float,
    private val accent:Int,
    private val changed:(Float)->Unit,
    private val valueText:()->String,
    private val onStart:()->Unit = {},
    private val onEnd:()->Unit = {},
    private val titleInside:Boolean = false,
    private val wheelMultiplier:()->Float = {1f},
    private val portraitDialFit:Boolean = false,
    private val bottomTextLift:Float = 0f,
    private val step:Float = 0f,
    private val spaciousText:Boolean = false,
    private val labelScale:Float = 1f,
    private val wheelStep:Float = 0f,
    private val zeroCentered:Boolean = false,
    private val continuousEncoder:Boolean = false
):android.widget.FrameLayout(context), FreeLayoutVisualBoundsProvider {
    private var v=initial
    private var encoderAngle=initial*14.4f
    private val density get()=resources.displayMetrics.density
    private val layoutScale:Float get() {
        val cfg=resources.configuration
        val w=cfg.screenWidthDp.toFloat(); val h=cfg.screenHeightDp.toFloat()
        return if(min(w,h)<600f && w>h) min(w/1280f,h/800f).coerceIn(0.42f,1f) else 1f
    }
    private fun dp(x:Float)=x*density*layoutScale
    private val titleLabel = android.widget.TextView(context).apply {
        text = title
        textSize = 11f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        maxLines = 1
        includeFontPadding = false
        contentDescription = "$title label"
    }
    private val valueLabel = android.widget.TextView(context).apply {
        text = valueText()
        textSize = 10f
        setTextColor(accent)
        gravity = Gravity.CENTER
        maxLines = 1
        includeFontPadding = false
        contentDescription = "$title value"
    }
    private val dial = object:View(context) {
        private val p=Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect get()={
            val dialTextReserve=dp(18f)
            val side=min(width.toFloat(),(height.toFloat()-dialTextReserve).coerceAtLeast(1f))* .94f
            val cy=(height-dp(26f))/2f
            RectF(width/2f-side/2,cy-side/2,width/2f+side/2,cy+side/2)
        }()
        private var downY=0f
        private var downV=initial
        private var dragged=false
        private var previousAngle=0f
        private fun angleAt(x:Float,y:Float):Float =
            Math.toDegrees(atan2((y-rect.centerY()).toDouble(),(x-rect.centerX()).toDouble())).toFloat()
        private fun encoderMove(degrees:Float) {
            encoderAngle=(encoderAngle+degrees)%360f
            v=quantize(v+degrees*(maxV-minV)/1440f)
            changed(v);invalidate();refreshValueLabel()
        }
        init {
            isFocusable=true
            isClickable=true
            contentDescription="$title rotary control"
        }
        override fun onDraw(c:Canvas){
            super.onDraw(c)
            val r=rect;val cx=r.centerX();val cy=r.centerY();val rad=r.width()/2f
            val arc=RectF(cx-rad+dp(5f),cy-rad+dp(5f),cx+rad-dp(5f),cy+rad-dp(5f))
            p.style=Paint.Style.STROKE;p.strokeWidth=dp(6f);p.strokeCap=Paint.Cap.ROUND;p.color=0xFF454B55.toInt()
            if(continuousEncoder)c.drawOval(arc,p) else c.drawArc(arc,135f,270f,false,p)
            for(i in 0..20){
                val a=Math.toRadians(if(continuousEncoder) i*360.0/21.0 else 135.0+i*270.0/20.0)
                val inner=rad*if(i%5==0) .78f else .84f
                val outer=rad*.98f
                p.color=if(i%5==0)accent else 0xFF9AA2AE.toInt()
                p.strokeWidth=dp(if(i%5==0)2.5f else 1.3f)
                c.drawLine(cx+cos(a).toFloat()*inner,cy+sin(a).toFloat()*inner,cx+cos(a).toFloat()*outer,cy+sin(a).toFloat()*outer,p)
                if(i%5==0){
                    p.style=Paint.Style.FILL
                    c.drawCircle(cx+cos(a).toFloat()*rad*.91f,cy+sin(a).toFloat()*rad*.91f,dp(3.2f),p)
                    p.style=Paint.Style.STROKE
                }
            }
            val n=if(zeroCentered) {
                if(v<=0f) (0.5f*(v-minV)/(0f-minV).coerceAtLeast(0.0001f)).coerceIn(0f,0.5f)
                else (0.5f+0.5f*v/maxV.coerceAtLeast(0.0001f)).coerceIn(0.5f,1f)
            } else ((v-minV)/(maxV-minV)).coerceIn(0f,1f)
            p.color=accent;p.strokeWidth=dp(6f)
            if(!continuousEncoder)c.drawArc(arc,135f,270f*n,false,p)
            p.style=Paint.Style.FILL;p.color=0xFF292E36.toInt();c.drawCircle(cx,cy,rad*.70f,p)
            val a=Math.toRadians(if(continuousEncoder) encoderAngle.toDouble() else (135+270*n).toDouble())
            p.color=Color.WHITE;p.strokeWidth=dp(3f)
            c.drawLine(cx,cy,cx+cos(a).toFloat()*rad*.52f,cy+sin(a).toFloat()*rad*.52f,p)
        }
        private fun quantize(value:Float):Float {
            if (step <= 0f) return value.coerceIn(minV,maxV)
            return (minV + ((value-minV)/step).roundToInt()*step).coerceIn(minV,maxV)
        }
        private fun updateFromPoint(x:Float,y:Float){
            val side=min(width.toFloat(),(height.toFloat()-(dp(18f))).coerceAtLeast(1f))*.94f
            val cx=width/2f;val cy=(height-dp(26f))/2f
            var degrees=Math.toDegrees(atan2((y-cy).toDouble(),(x-cx).toDouble())).toFloat()
            if(degrees<0f)degrees+=360f
            if(degrees<45f)degrees+=360f
            val fraction=((degrees.coerceIn(135f,405f)-135f)/270f).coerceIn(0f,1f)
            v=quantize(if(zeroCentered) {
                if(fraction<=0.5f) minV+(fraction*2f)*(0f-minV)
                else (fraction-0.5f)*2f*maxV
            } else minV+fraction*(maxV-minV))
            changed(v);invalidate();refreshValueLabel()
        }
        override fun onTouchEvent(e:MotionEvent):Boolean{
            when(e.action){
                MotionEvent.ACTION_DOWN->{
                    onStart();downY=e.y;downV=v;dragged=false
                    if(continuousEncoder)previousAngle=angleAt(e.x,e.y)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE->{
                    if(continuousEncoder){
                        val angle=angleAt(e.x,e.y)
                        var deltaAngle=angle-previousAngle
                        if(deltaAngle>180f)deltaAngle-=360f
                        if(deltaAngle< -180f)deltaAngle+=360f
                        previousAngle=angle
                        if(abs(deltaAngle)>.05f){dragged=true;encoderMove(deltaAngle)}
                        return true
                    }
                    val delta=downY-e.y
                    if(abs(delta)>dp(if(step>0f)1f else 4f)) dragged=true
                    if(dragged){
                        val sensitivity=(maxV-minV)*(if(step>0f)0.25f else 2.2f)/height.coerceAtLeast(1)
                        v=quantize(downV+delta*sensitivity);changed(v);invalidate();refreshValueLabel()
                    }
                    return true
                }
                MotionEvent.ACTION_UP->{if(!dragged&&!continuousEncoder)updateFromPoint(e.x,e.y);onEnd();performClick();return true}
                MotionEvent.ACTION_CANCEL->{onEnd();return true}
            }
            return true
        }
        override fun onGenericMotionEvent(e:MotionEvent):Boolean{
            if(e.action==MotionEvent.ACTION_SCROLL){
                onStart()
                val wheel=e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if(continuousEncoder){
                    encoderMove(wheel*12f*wheelMultiplier().coerceIn(.7f,1.3f));onEnd();return true
                }
                val wheelUnit=if(wheelStep>0f) wheelStep else (maxV-minV)/28f
                val delta=wheel*wheelUnit*wheelMultiplier().coerceIn(0.7f,1.3f)
                v=quantize(v+delta);changed(v);invalidate();refreshValueLabel();onEnd();return true
            }
            return super.onGenericMotionEvent(e)
        }
        override fun performClick():Boolean{super.performClick();return true}
    }
    init {
        clipChildren=false
        clipToPadding=false
        isFocusable=false
        isClickable=false
        // Give the whole rotary a semantic identity independent of its value,
        // child order or implementation class.
        contentDescription = "$title rotary control"
        addView(dial,android.widget.FrameLayout.LayoutParams(-1,-1))
        // One shared rotary typography/layout style for every control and orientation.
        addView(titleLabel,android.widget.FrameLayout.LayoutParams(-1,dp(18f).toInt(),Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin=dp(10f).toInt()
        })
        addView(valueLabel,android.widget.FrameLayout.LayoutParams(-1,dp(16f).toInt(),Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin=0
        })
    }

    override fun freeLayoutVisualBounds(): android.graphics.RectF {
        if (width <= 0 || height <= 0) return android.graphics.RectF(0f, 0f, width.toFloat(), height.toFloat())
        val reserve = dp(18f)
        val side = min(width.toFloat(), (height.toFloat() - reserve).coerceAtLeast(1f)) * .94f
        val cy = (height - dp(26f)) / 2f
        val result = android.graphics.RectF(width / 2f - side / 2f, cy - side / 2f,
            width / 2f + side / 2f, cy + side / 2f)
        // The dial is its own selectable/resizable object. Its title and value
        // labels are exposed separately by the editor, so they must not inflate
        // the rotary's selection frame downward.
        return result
    }

    private fun refreshValueLabel(){ valueLabel.text=valueText() }
    fun setValueExternally(value:Float) {
        v = if(step<=0f) value.coerceIn(minV,maxV) else (minV+((value-minV)/step).roundToInt()*step).coerceIn(minV,maxV)
        if(continuousEncoder)encoderAngle=(v-minV)/(maxV-minV)*1440f
        dial.invalidate()
        refreshValueLabel()
    }
}

// Experimental master compressor prototype.: Android DynamicsProcessing MBC.

