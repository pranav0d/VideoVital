package com.example.coolvitals

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ScrollView
import android.widget.TextView
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.presagetech.smartspectra.CameraPosition
import com.presagetech.smartspectra.ProcessingStatus
import com.presagetech.smartspectra.SmartSpectraConfig
import com.presagetech.smartspectra.SmartSpectraSdk
import com.presagetech.smartspectra.proto.MetricTypesProto.MetricType
import com.presagetech.smartspectra.proto.MetricsProto.ExpressionType
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private companion object {
        const val API_KEY = "Enter API"

        val TEXT_PRIMARY = Color.WHITE
        val TEXT_MUTED = 0x80FFFFFF.toInt()
        val CARD_OVERLAY = 0xE61A2233.toInt()
        val CORAL = 0xFFFF6B6B.toInt()   // Pulse
        val TEAL = 0xFF4FCCC4.toInt()    // Breathing
        val VIOLET = 0xFFA58CF9.toInt()
        val MINT = 0xFF6EE7B7.toInt()
        val AMBER = 0xFFFBBF24.toInt()   // Expression

        const val DEFAULT_VIDEO_URL =
            "https://test-videos.co.uk/vids/bigbuckbunny/mp4/h264/360/Big_Buck_Bunny_360_10s_1MB.mp4"
    }

    // ---- Data model -------------------------------------------------------

    /**
     * One snapshot of all three SmartSpectra metrics, tagged with the video
     * playback time (seconds). Any field may be null if that metric had no
     * fresh reading at sample time.
     */
    private data class MetricSample(
        val videoTimeSec: Float,
        val pulseBpm: Int?,
        val breathingBpm: Int?,
        val expression: String?,
        val expressionConfidence: Int?,
    )

    private val metricSamples = mutableListOf<MetricSample>()

    // Most-recent value seen for each metric, so a sample can combine them
    // even though the SDK delivers them in separate callbacks.
    private var latestPulse: Int? = null
    private var latestBreathing: Int? = null
    private var latestExpression: String? = null
    private var latestExpressionConf: Int? = null

    @Volatile private var currentVideoTimeSec: Float = 0f
    @Volatile private var measuring = false
    private var videoLoaded = false
    private var pendingPlay = false

    private val sdk by lazy { SmartSpectraSdk.shared }

    private lateinit var statusLabel: TextView
    private lateinit var validationLabel: TextView
    private lateinit var toggleButton: Button
    private lateinit var resultsButton: Button
    private lateinit var videoUrlInput: EditText
    private lateinit var loadVideoButton: Button
    private lateinit var videoView: VideoView

    private lateinit var pulseLabel: TextView
    private lateinit var breathingLabel: TextView
    private lateinit var expressionLabel: TextView
    private lateinit var sampleCountLabel: TextView

    private lateinit var resultsContainer: LinearLayout

    // Polls VideoView position and records a combined metric snapshot once
    // per second while measuring is active (whether or not the video plays).
    private val sampleHandler = Handler(Looper.getMainLooper())
    private val sampler = object : Runnable {
        override fun run() {
            if (measuring) {
                if (videoView.isPlaying) {
                    currentVideoTimeSec = videoView.currentPosition / 1000f
                }
                recordSample()
            }
            sampleHandler.postDelayed(this, 1000)
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startProcessing()
        else statusLabel.text = "Status: Camera required"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sdk.config.apiKey = API_KEY
        sdk.config.imageOutputEnabled = false
        sdk.config.cameraPosition = CameraPosition.FRONT
        // Request all three: breathing + cardio + expressions.
        sdk.config.requestedMetrics =
            SmartSpectraConfig.breathingMetrics +
                    SmartSpectraConfig.cardioMetrics +
                    listOf(MetricType.EXPRESSIONS)

        buildUi()
        bindSdk()
        statusLabel.text = "Status: Idle"
        sampleHandler.post(sampler)
    }

    override fun onPause() {
        super.onPause()
        videoView.pause()
        lifecycleScope.launch {
            when (sdk.processingStatus.value) {
                ProcessingStatus.RUNNING,
                ProcessingStatus.STARTING,
                ProcessingStatus.STOPPING,
                    -> runCatching { sdk.stop() }
                else -> Unit
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        sampleHandler.removeCallbacks(sampler)
    }

    // ---- SDK binding ------------------------------------------------------

    private fun bindSdk() {
        sdk.processingStatus.observe(this) { updateProcessingStatus(it) }
        sdk.validationStatus.observe(this) { status ->
            validationLabel.text = "Validation: ${status?.code?.name?.replace('_', ' ') ?: "--"}"
        }
        sdk.error.observe(this) { error ->
            if (error != null) statusLabel.text = "Error: ${error.message ?: "Unknown"}"
        }
        sdk.metrics.observe(this) { metrics ->
            if (metrics == null) return@observe

            // --- Pulse ---
            if (metrics.hasCardio()) {
                metrics.cardio.pulseRateList
                    .lastOrNull { it.timestamp > 0 }
                    ?.value
                    ?.roundToInt()
                    ?.let {
                        latestPulse = it
                        pulseLabel.text = "$it bpm"
                    }
            }

            // --- Breathing ---
            if (metrics.hasBreathing() && metrics.breathing.rateCount > 0) {
                val rate = metrics.breathing.rateList.last().value.roundToInt()
                latestBreathing = rate
                breathingLabel.text = "$rate bpm"
            }

            // --- Expression ---
            if (metrics.hasFace()) {
                val expression = metrics.face.expressionList.lastOrNull()
                val topScore = expression?.scoresList
                    ?.filter { it.confidence > 0f }
                    ?.maxByOrNull { it.confidence }
                val name = topScore?.type?.expressionName()
                if (name != null) {
                    val conf = topScore.confidence.roundToInt()
                    latestExpression = name
                    latestExpressionConf = conf
                    expressionLabel.text = "$name $conf%"
                }
            }
        }
    }

    /** Snapshot the latest metric values against the current video time. */
    private fun recordSample() {
        metricSamples.add(
            MetricSample(
                videoTimeSec = currentVideoTimeSec,
                pulseBpm = latestPulse,
                breathingBpm = latestBreathing,
                expression = latestExpression,
                expressionConfidence = latestExpressionConf,
            ),
        )
        sampleCountLabel.text = "Samples: ${metricSamples.size}"
    }

    // ---- UI ---------------------------------------------------------------

    private fun buildUi() {
        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF0B1020.toInt(), 0xFF05070C.toInt()),
            )
        }

        // Camera preview attached so capture works, kept invisible (alpha 0)
        // but still laid out at a real size so the SDK receives usable frames.
        // The viewer's face is never actually shown.
        val hiddenPreview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            alpha = 0f
        }
        sdk.config.previewSurfaceProvider = hiddenPreview.surfaceProvider
        root.addView(
            hiddenPreview,
            FrameLayout.LayoutParams(dp(120), dp(160), Gravity.TOP or Gravity.START),
        )

        val scroll = ScrollView(this)
        root.addView(
            scroll,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(36), dp(14), dp(24))
        }
        scroll.addView(panel)

        // --- Status row ---
        val topRow = horizontalRow()
        statusLabel = statusPill("Status", "Idle", CORAL)
        validationLabel = statusPill("Validation", "--", AMBER)
        topRow.addView(statusLabel, weightedParams(endMargin = dp(8)))
        topRow.addView(validationLabel, weightedParams())
        panel.addView(topRow, matchWrapBottomMargin(dp(10)))

        // --- Video input row ---
        videoUrlInput = EditText(this).apply {
            setText(DEFAULT_VIDEO_URL)
            hint = "Direct video URL (.mp4 / .webm)"
            setHintTextColor(TEXT_MUTED)
            setTextColor(TEXT_PRIMARY)
            setSingleLine()
            textSize = 12f
        }
        loadVideoButton = Button(this).apply {
            text = "Load"
            setAllCaps(false)
            setTextColor(Color.BLACK)
            backgroundTintList = ColorStateList.valueOf(TEAL)
            setOnClickListener { loadVideo() }
        }
        val videoRow = horizontalRow()
        videoRow.addView(videoUrlInput, weightedParams(endMargin = dp(8)))
        videoRow.addView(loadVideoButton, LinearLayout.LayoutParams(dp(80), dp(46)))
        panel.addView(videoRow, matchWrapBottomMargin(dp(10)))

        // --- Video player (wrapped so it always gets a real size) ---
        val videoFrame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        videoView = VideoView(this).apply {
            val mc = MediaController(this@MainActivity)
            mc.setAnchorView(this)
            setMediaController(mc)
            setOnPreparedListener { mp ->
                mp.isLooping = false
                statusLabel.text = "Status: Video ready"
                if (pendingPlay) {
                    start()
                    pendingPlay = false
                }
            }
            setOnErrorListener { _, what, extra ->
                statusLabel.text = "Video error: what=$what extra=$extra"
                true
            }
        }
        videoFrame.addView(
            videoView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
        panel.addView(
            videoFrame,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(210),
            ).apply { bottomMargin = dp(10) },
        )

        // --- Live metric cards ---
        pulseLabel = textView(sizeSp = 22f, color = CORAL, bold = true)
        breathingLabel = textView(sizeSp = 22f, color = TEAL, bold = true)
        val row1 = horizontalRow()
        row1.addView(metricCard("Pulse", pulseLabel, CORAL), weightedParams(endMargin = dp(8)))
        row1.addView(metricCard("Breathing", breathingLabel, TEAL), weightedParams())
        panel.addView(row1, matchWrapBottomMargin(dp(10)))

        expressionLabel = textView(sizeSp = 20f, color = AMBER, bold = true)
        sampleCountLabel = textView("Samples: 0", sizeSp = 16f, color = TEXT_MUTED, bold = true)
        val row2 = horizontalRow()
        row2.addView(metricCard("Expression", expressionLabel, AMBER), weightedParams(endMargin = dp(8)))
        row2.addView(metricCard("Recorded", sampleCountLabel, MINT), weightedParams())
        panel.addView(row2, matchWrapBottomMargin(dp(10)))

        // --- Control buttons ---
        toggleButton = Button(this).apply {
            text = "Start Measuring"
            setAllCaps(false)
            setTextColor(Color.BLACK)
            backgroundTintList = ColorStateList.valueOf(Color.WHITE)
            setOnClickListener { toggleProcessing() }
        }
        resultsButton = Button(this).apply {
            text = "Show Timeline"
            setAllCaps(false)
            setTextColor(Color.BLACK)
            backgroundTintList = ColorStateList.valueOf(AMBER)
            setOnClickListener { showResults() }
        }
        val btnRow = horizontalRow()
        btnRow.addView(toggleButton, weightedParams(endMargin = dp(8)))
        btnRow.addView(resultsButton, weightedParams())
        panel.addView(btnRow, matchWrapBottomMargin(dp(10)))

        // --- Results area ---
        resultsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(
            resultsContainer,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        setContentView(root)
    }

    // ---- Video ------------------------------------------------------------

    private fun loadVideo() {
        val url = videoUrlInput.text.toString().trim()
        videoView.setVideoURI(Uri.parse(url))
        videoView.requestFocus()
        videoLoaded = true
        statusLabel.text = "Status: Loading video..."
    }

    // ---- Processing -------------------------------------------------------

    private fun toggleProcessing() {
        when (sdk.processingStatus.value) {
            ProcessingStatus.RUNNING -> lifecycleScope.launch { runCatching { sdk.stop() } }
            ProcessingStatus.STARTING, ProcessingStatus.STOPPING -> Unit
            else -> startProcessing()
        }
    }

    private fun startProcessing() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        // Fresh capture session: clear previous data and start recording.
        metricSamples.clear()
        sampleCountLabel.text = "Samples: 0"
        resultsContainer.removeAllViews()
        currentVideoTimeSec = 0f
        latestPulse = null
        latestBreathing = null
        latestExpression = null
        latestExpressionConf = null

        measuring = true
        lifecycleScope.launch {
            runCatching { sdk.start() }
                .onFailure {
                    measuring = false
                    statusLabel.text = "Error: ${it.message ?: "Unknown"}"
                }
        }
        // Video is optional: measuring runs either way. Start it if loaded.
        if (videoLoaded) {
            pendingPlay = true
            videoView.start()
        }
    }

    private fun updateProcessingStatus(status: ProcessingStatus?) {
        when (status) {
            ProcessingStatus.IDLE -> {
                measuring = false
                statusLabel.text = "Status: Idle"
                toggleButton.text = "Start Measuring"
                toggleButton.isEnabled = true
            }
            ProcessingStatus.STARTING -> {
                statusLabel.text = "Status: Starting"
                toggleButton.text = "Starting..."
                toggleButton.isEnabled = false
            }
            ProcessingStatus.RUNNING -> {
                statusLabel.text = "Status: Running"
                toggleButton.text = "Stop"
                toggleButton.isEnabled = true
            }
            ProcessingStatus.STOPPING -> {
                measuring = false
                statusLabel.text = "Status: Stopping"
                toggleButton.text = "Stopping..."
                toggleButton.isEnabled = false
            }
            ProcessingStatus.ERROR -> {
                measuring = false
                toggleButton.text = "Start Measuring"
                toggleButton.isEnabled = true
            }
            null -> Unit
        }
    }

    // ---- Results ----------------------------------------------------------

    private fun showResults() {
        resultsContainer.removeAllViews()
        if (metricSamples.isEmpty()) {
            resultsContainer.addView(
                textView(
                    "No data recorded yet. Press Start Measuring.",
                    sizeSp = 14f, color = TEXT_MUTED,
                ),
            )
            return
        }

        // Header row.
        resultsContainer.addView(
            textView("Timeline", sizeSp = 18f, color = TEXT_PRIMARY, bold = true),
            matchWrapBottomMargin(dp(8)),
        )
        val header = horizontalRow().apply { setPadding(dp(12), 0, dp(12), dp(4)) }
        header.addView(
            textView("Time", sizeSp = 11f, color = TEXT_MUTED, bold = true),
            LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        header.addView(textView("Pulse", sizeSp = 11f, color = CORAL, bold = true), weightedParams())
        header.addView(textView("Breath", sizeSp = 11f, color = TEAL, bold = true), weightedParams())
        header.addView(
            textView("Expression", sizeSp = 11f, color = AMBER, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f),
        )
        resultsContainer.addView(header, matchWrapBottomMargin(dp(4)))

        // One row per recorded second: time + all three metrics. Tap to seek.
        metricSamples.forEach { s ->
            val card = card {
                val r = horizontalRow()
                r.addView(
                    textView(formatTime(s.videoTimeSec), sizeSp = 14f, color = TEXT_PRIMARY, bold = true),
                    LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT),
                )
                r.addView(
                    textView(s.pulseBpm?.let { "$it" } ?: "--", sizeSp = 14f, color = CORAL, bold = true),
                    weightedParams(),
                )
                r.addView(
                    textView(s.breathingBpm?.let { "$it" } ?: "--", sizeSp = 14f, color = TEAL, bold = true),
                    weightedParams(),
                )
                r.addView(
                    textView(
                        s.expression?.let { "$it ${s.expressionConfidence ?: 0}%" } ?: "--",
                        sizeSp = 13f, color = AMBER, bold = true,
                    ),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f),
                )
                addView(r)
            }
            card.setOnClickListener { videoView.seekTo((s.videoTimeSec * 1000).roundToInt()) }
            resultsContainer.addView(card, matchWrapBottomMargin(dp(6)))
        }
    }

    private fun formatTime(seconds: Float): String {
        val total = seconds.roundToInt()
        return "%d:%02d".format(total / 60, total % 60)
    }

    private fun ExpressionType.expressionName(): String? =
        when (this) {
            ExpressionType.ANGRY -> "Angry"
            ExpressionType.CONTEMPT -> "Contempt"
            ExpressionType.DISGUST -> "Disgust"
            ExpressionType.FEAR -> "Fear"
            ExpressionType.HAPPY -> "Happy"
            ExpressionType.NEUTRAL -> "Neutral"
            ExpressionType.SAD -> "Sad"
            ExpressionType.SURPRISE -> "Surprise"
            else -> null
        }

    // ---- View helpers -----------------------------------------------------

    private fun card(buildChildren: LinearLayout.() -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(CARD_OVERLAY)
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            buildChildren()
        }

    private fun metricCard(title: String, value: TextView, accent: Int): LinearLayout =
        card {
            addView(textView(title, sizeSp = 12f, color = TEXT_MUTED, bold = true))
            addView(value, matchWrapTopMargin(dp(4)))
        }.apply {
            background = GradientDrawable().apply {
                setColor(CARD_OVERLAY)
                setStroke(dp(1), colorWithAlpha(accent, 70))
                cornerRadius = dp(20).toFloat()
            }
        }

    private fun statusPill(title: String, value: String, accent: Int): TextView =
        textView("$title: $value", sizeSp = 12f, color = TEXT_PRIMARY, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                setColor(0x26FFFFFF)
                setStroke(dp(1), colorWithAlpha(accent, 90))
                cornerRadius = dp(18).toFloat()
            }
        }

    private fun horizontalRow(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun textView(
        text: String = "",
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(color)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    private fun matchWrapBottomMargin(bottomMargin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { this.bottomMargin = bottomMargin }

    private fun matchWrapTopMargin(topMargin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { this.topMargin = topMargin }

    private fun weightedParams(endMargin: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = endMargin
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun colorWithAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
}