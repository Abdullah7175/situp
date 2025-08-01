package com.example.situp_plugin

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaPlayer
import android.util.Base64
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.sqrt
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.Pose

class SitupPlugin : FlutterPlugin, MethodChannel.MethodCallHandler, EventChannel.StreamHandler, ActivityAware {

    private lateinit var channel: MethodChannel
    private lateinit var eventChannel: EventChannel
    private var context: Context? = null
    private var eventSink: EventChannel.EventSink? = null
    private var counter = SitupCycleCounter()
    private val csvEmbeddings = mutableMapOf<String, List<FloatArray>>()
    private var activity: Activity? = null
    private var detectionRunning = false

    // CameraX and MediaPipe Pose integration stubs
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraSelector: CameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
    private var poseDetector: Any? = null // Will be MediaPipe Pose
    private var faceDetector: Any? = null // Will be ML Kit Face
    private var videoRecorder: Any? = null // Will be MediaRecorder
    private var poseTimeline: MutableList<Pair<Long, String>> = mutableListOf()

    private val poseEmbedder = PoseEmbedder()
    private var poseClassifier: PoseClassifier? = null
    private lateinit var mlkitPoseDetector: com.google.mlkit.vision.pose.PoseDetector

    // Sound control variables
    private var lastPlayedSound = ""
    private var lastPlayedTime = 0L
    private val SOUND_COOLDOWN = 2000L // 2 seconds cooldown between same sounds
    private var currentPlayer: MediaPlayer? = null
    private var lastCount = 0

    // Happy path state machine
    enum class DetectionState {
        INIT,
        WAIT_SIT_BEFORE_CAMERA,
        WAIT_FACE_TO_CAMERA,
        FACE_SAVED,
        WAIT_LIVENESS_ACTION,
        LIVENESS_PASSED,
        SITUP_START,
        SITUP_COUNTING,
        SITUP_DONE,
        USER_LEFT,
    }
    private var detectionState = DetectionState.INIT
    private var livenessFrames = 0
    private val livenessThreshold = 10
    private var situpCountdownStarted = false

    enum class Mode { MANUAL, AUTO }
    private var mode = Mode.MANUAL

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "situp_plugin")
        eventChannel = EventChannel(binding.binaryMessenger, "situp_plugin_stream")
        channel.setMethodCallHandler(this)
        eventChannel.setStreamHandler(this)
        loadCsvEmbeddings(context!!.assets)
        // Initialize ML Kit accurate pose detector with streaming mode
        val options = AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.STREAM_MODE)
            .build()
        mlkitPoseDetector = PoseDetection.getClient(options)
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "startDetection" -> {
                detectionRunning = true
                result.success("Detection started")
            }
            "stopDetection" -> {
                detectionRunning = false
                result.success("Detection stopped")
            }
            "processFrame" -> {
                if (!detectionRunning) {
                    result.success(null)
                    return
                }
                val imageData = call.argument<String>("data") ?: return
                val width = call.argument<Int>("width") ?: return
                val height = call.argument<Int>("height") ?: return

                val yBytes = Base64.decode(imageData, Base64.DEFAULT)
                val bitmap = yuvToGrayBitmap(yBytes, width, height)
                if (bitmap != null) {
                    processPose(bitmap)
                }
                result.success(null)
            }
            "switchCamera" -> {
                switchCamera()
                result.success("Camera switched")
            }
            "startVideoRecording" -> {
                startVideoRecording()
                result.success("Video recording started")
            }
            "stopVideoRecording" -> {
                stopVideoRecording()
                result.success("Video recording stopped")
            }
            "playStartSound" -> {
                playSound(R.raw.start)
                result.success("Start sound played")
            }
            "playTimeOverSound" -> {
                playSound(R.raw.time_over)
                result.success("Time over sound played")
            }
            "playSitBeforeCameraSound" -> {
                playSound(R.raw.sit_before_camera)
                result.success("Sit before camera sound played")
            }
            "playLeaveCameraSound" -> {
                playSound(R.raw.leave_camera)
                result.success("Leave camera sound played")
            }
            "setMode" -> {
                val modeStr = call.argument<String>("mode") ?: "manual"
                mode = if (modeStr == "auto") Mode.AUTO else Mode.MANUAL
                result.success("Mode set to $modeStr")
            }
            else -> result.notImplemented()
        }
    }

    override fun onListen(args: Any?, events: EventChannel.EventSink) {
        eventSink = events
    }

    override fun onCancel(args: Any?) {
        eventSink = null
    }

    private fun yuvToGrayBitmap(yBytes: ByteArray, width: Int, height: Int): Bitmap? {
        val buffer = ByteBuffer.wrap(yBytes)
        val pixels = IntArray(width * height)
        for (i in pixels.indices) {
            val y = buffer.get(i).toInt() and 0xFF
            pixels[i] = Color.rgb(y, y, y)
        }
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    private fun processPose(bitmap: Bitmap) {
        val image = InputImage.fromBitmap(bitmap, 0)
        mlkitPoseDetector.process(image)
            .addOnSuccessListener { pose ->
                val landmarks = pose.allPoseLandmarks
                if (landmarks.size == 33) {
                    val landmarkList = landmarks.map {
                        Triple(it.position3D.x, it.position3D.y, it.position3D.z)
                    }
                    val embedding = poseEmbedder.embed(landmarkList)
                    val label = poseClassifier?.predict(embedding)?.maxByOrNull { it.value }?.key ?: "unknown"
                    val (count, error) = counter.update(label)
                    if (mode == Mode.AUTO) {
                        // --- State machine logic (auto flow) ---
                        when (detectionState) {
                            DetectionState.INIT -> {
                                playSound(R.raw.sit_before_camera)
                                detectionState = DetectionState.WAIT_SIT_BEFORE_CAMERA
                            }
                            DetectionState.WAIT_SIT_BEFORE_CAMERA -> {
                                if (label == "standard_0") {
                                    playSound(R.raw.face_detected)
                                    detectionState = DetectionState.WAIT_FACE_TO_CAMERA
                                }
                            }
                            DetectionState.WAIT_FACE_TO_CAMERA -> {
                                detectionState = DetectionState.FACE_SAVED
                                playSound(R.raw.start)
                            }
                            DetectionState.FACE_SAVED -> {
                                detectionState = DetectionState.WAIT_LIVENESS_ACTION
                            }
                            DetectionState.WAIT_LIVENESS_ACTION -> {
                                if (label != "standard_0") {
                                    livenessFrames++
                                    if (livenessFrames > livenessThreshold) {
                                        detectionState = DetectionState.LIVENESS_PASSED
                                        playSound(R.raw.start)
                                    }
                                } else {
                                    livenessFrames = 0
                                }
                            }
                            DetectionState.LIVENESS_PASSED -> {
                                detectionState = DetectionState.SITUP_START
                            }
                            DetectionState.SITUP_START -> {
                                situpCountdownStarted = true
                                detectionState = DetectionState.SITUP_COUNTING
                            }
                            DetectionState.SITUP_COUNTING -> {
                                // Play sound on every situp
                                if (count > lastCount) {
                                    playSound(R.raw.situp_ok)
                                    lastCount = count
                                }
                            }
                            DetectionState.SITUP_DONE -> {
                                // Play time over sound (handled in Flutter)
                            }
                            DetectionState.USER_LEFT -> {
                                playSound(R.raw.leave_camera)
                                detectionState = DetectionState.WAIT_SIT_BEFORE_CAMERA
                            }
                        }
                    } else {
                        // --- Manual mode: just count situps and play sound ---
                        if (count > lastCount) {
                            playSound(R.raw.situp_ok)
                            lastCount = count
                        }
                    }
                    sendPoseUpdate(label, count, error)
                } else {
                    sendPoseUpdate("no_person", 0, "No pose detected")
                    if (mode == Mode.AUTO) {
                        detectionState = DetectionState.USER_LEFT
                    }
                }
            }
            .addOnFailureListener {
                sendPoseUpdate("error", 0, "Pose detection failed")
            }
    }

    private fun sendPoseUpdate(pose: String, count: Int, error: String?) {
        val update = mapOf(
            "pose" to pose,
            "count" to count,
            "error" to error
        )
        eventSink?.success(update)
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i].pow(2)
            normB += b[i].pow(2)
        }
        return if (normA == 0f || normB == 0f) 0f else dot / (sqrt(normA) * sqrt(normB))
    }

    private fun matchPoseToCsv(live: FloatArray): String {
        var bestLabel = "unknown"
        var bestScore = -1f
        for ((label, embeddings) in csvEmbeddings) {
            for (embed in embeddings) {
                val score = cosineSimilarity(live, embed)
                if (score > bestScore) {
                    bestScore = score
                    bestLabel = label
                }
            }
        }
        return bestLabel
    }

    private fun playSoundIfNeeded(label: String, error: String?, count: Int) {
        val currentTime = System.currentTimeMillis()
        
        // Always release previous player before creating a new one
        currentPlayer?.release()
        currentPlayer = null;
        
        when {
            // Count increase - only play when count actually increases
            count > lastCount -> {
                val soundKey = "count_increase_$count"
                if (shouldPlaySound(soundKey, currentTime)) {
                    playSound(R.raw.count_increase)
                    lastPlayedSound = soundKey
                    lastPlayedTime = currentTime
                    lastCount = count
                }
            }
            // Successful sit-up completion - only when returning to start position
            label == "standard_0" && error == null && count > 0 -> {
                val soundKey = "situp_ok_$count"
                if (shouldPlaySound(soundKey, currentTime)) {
                    playSound(R.raw.situp_ok)
                    lastPlayedSound = soundKey
                    lastPlayedTime = currentTime
                }
            }
            // Error detected
            error != null && error.isNotEmpty() -> {
                val soundKey = "error_$error"
                if (shouldPlaySound(soundKey, currentTime)) {
                    playSound(R.raw.try_again)
                    lastPlayedSound = soundKey
                    lastPlayedTime = currentTime
                }
            }
            // No person detected (user left camera)
            label == "no_person" -> {
                val soundKey = "no_person"
                if (shouldPlaySound(soundKey, currentTime)) {
                    playSound(R.raw.leave_camera)
                    lastPlayedSound = soundKey
                    lastPlayedTime = currentTime
                }
            }
            // Face detected (for initial setup) - only play once
            label == "standard_0" && error == null && count == 0 -> {
                val soundKey = "face_detected"
                if (shouldPlaySound(soundKey, currentTime)) {
                    playSound(R.raw.face_detected)
                    lastPlayedSound = soundKey
                    lastPlayedTime = currentTime
                }
            }
        }
    }

    private fun shouldPlaySound(soundKey: String, currentTime: Long): Boolean {
        return soundKey != lastPlayedSound || (currentTime - lastPlayedTime) > SOUND_COOLDOWN
    }

    private fun playSound(resId: Int) {
        context?.let {
            currentPlayer = MediaPlayer.create(it, resId)
            currentPlayer?.setOnCompletionListener { mp -> 
                mp.release()
                currentPlayer = null
            }
            currentPlayer?.start()
        }
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivityForConfigChanges() {
        activity = null
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        activity = binding.activity
    }

    override fun onDetachedFromActivity() {
        activity = null
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel.setMethodCallHandler(null)
        eventChannel.setStreamHandler(null)
        currentPlayer?.release()
    }

    private fun loadCsvEmbeddings(assetManager: android.content.res.AssetManager) {
        val files = listOf(
            "standard_0.csv", "standard_45.csv", "standard_90.csv",
            "error_elbow.csv", "error_head.csv", "error_hip.csv", "error_shoulder.csv"
        )
        val allSamples = mutableListOf<Pair<String, FloatArray>>()
        for (file in files) {
            val label = file.removeSuffix(".csv")
            val list = mutableListOf<FloatArray>()
            try {
                assetManager.open(file).use { inputStream ->
                    BufferedReader(InputStreamReader(inputStream)).useLines { lines ->
                        lines.forEach { line ->
                            val floats = line.split(",").mapNotNull { it.toFloatOrNull() }.toFloatArray()
                            if (floats.isNotEmpty()) list.add(floats)
                        }
                    }
                }
                csvEmbeddings[label] = list
                list.forEach { allSamples.add(label to it) }
            } catch (e: Exception) {
                Log.e("SitupPlugin", "Failed to load $file: ${e.message}")
            }
        }
        poseClassifier = PoseClassifier(allSamples, k = 5)
    }

    private fun switchCamera() {
        cameraSelector = if (cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA) {
            CameraSelector.DEFAULT_BACK_CAMERA
        } else {
            CameraSelector.DEFAULT_FRONT_CAMERA
        }
        // TODO: Re-initialize CameraX pipeline if needed
    }

    // ML Kit Face Detection stub
    private fun initFaceDetector(context: Context) {
        // TODO: Initialize ML Kit Face Detector here
        // faceDetector = ...
    }

    private fun detectFace(bitmap: Bitmap): Boolean {
        // TODO: Run face detection on the bitmap and return true if a face is present
        return true // stub: always returns true
    }

    // Video recording stubs
    private fun startVideoRecording() {
        // TODO: Initialize and start MediaRecorder
        // videoRecorder = ...
        poseTimeline.clear()
    }

    private fun stopVideoRecording() {
        // TODO: Stop MediaRecorder and save video file
        // videoRecorder = null
        // Save poseTimeline if needed
    }
}

// === Embedding logic (ported from Python)
class PoseEmbedder {
    fun embed(landmarks: List<Triple<Float, Float, Float>>): FloatArray {
        // landmarks: List of (x, y, z) for 33 keypoints
        if (landmarks.size != 33) return FloatArray(33 * 3) { 0f }
        val coords = Array(33) { FloatArray(3) }
        for (i in 0 until 33) {
            coords[i][0] = landmarks[i].first
            coords[i][1] = landmarks[i].second
            coords[i][2] = landmarks[i].third
        }
        // Center: average of left and right hip
        val center = FloatArray(3) {
            (coords[23][it] + coords[24][it]) / 2f // 23: LEFT_HIP, 24: RIGHT_HIP
        }
        for (i in 0 until 33) {
            for (j in 0..2) coords[i][j] -= center[j]
        }
        // Scale: distance between left and right shoulder
        val d = Math.sqrt(
            (coords[11][0] - coords[12][0]).toDouble().pow(2.0) +
            (coords[11][1] - coords[12][1]).toDouble().pow(2.0) +
            (coords[11][2] - coords[12][2]).toDouble().pow(2.0)
        ).toFloat()
        for (i in 0 until 33) {
            for (j in 0..2) coords[i][j] /= d
        }
        return coords.flatMap { it.asList() }.toFloatArray()
    }
}

// === KNN classifier logic (ported from Python)
class PoseClassifier(private val samples: List<Pair<String, FloatArray>>, private val k: Int = 5) {
    fun predict(emb: FloatArray): Map<String, Int> {
        val dists = samples.map { (cls, row) ->
            cls to l2(row, emb)
        }.sortedBy { it.second }
        val topk = dists.take(k)
        val votes = mutableMapOf<String, Int>()
        for ((cls, _) in topk) {
            votes[cls] = (votes[cls] ?: 0) + 1
        }
        return votes
    }
    private fun l2(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) {
            val d = a[i] - b[i]
            sum += d * d
        }
        return Math.sqrt(sum.toDouble()).toFloat()
    }
}

// === Sit-up cycle logic (very tolerant version)
class SitupCycleCounter {
    private enum class Phase { DOWN, UP }
    private var phase = Phase.DOWN
    var count = 0
    var error: String? = null
    private var upSeen = false
    private var lastLabel = ""
    private var framesSinceUp = 0
    private val upLabels = setOf("standard_90", "standard_45")
    private val maxFramesBetween = 10

    fun update(label: String): Pair<Int, String?> {
        if (label.startsWith("error_")) {
            error = label.replace("error_", "")
            return Pair(count, error)
        }
        error = null
        if (phase == Phase.DOWN) {
            if (label in upLabels) {
                upSeen = true
                phase = Phase.UP
                framesSinceUp = 0
            }
        } else if (phase == Phase.UP) {
            framesSinceUp++
            if (label == "standard_0" && upSeen && framesSinceUp <= maxFramesBetween) {
                count++
                phase = Phase.DOWN
                upSeen = false
                framesSinceUp = 0
            } else if (framesSinceUp > maxFramesBetween) {
                // Too long without returning to down, reset
                phase = Phase.DOWN
                upSeen = false
                framesSinceUp = 0
            }
        }
        lastLabel = label
        return Pair(count, error)
    }
}

// TODO: Integrate CameraX for camera input
// TODO: Integrate MediaPipe Pose for keypoint extraction
// TODO: Port embedding and KNN logic from Python
// TODO: Integrate ML Kit Face Detection for face/liveness
// TODO: Add detection state management (start/stop detection)
// TODO: Add camera switch method
// TODO: Add video recording and pose timeline stubs
// TODO: Play audio only on state change
