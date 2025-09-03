package com.example.pcbridge

import android.app.*
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import okhttp3.*
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.pow

/**
 * WebSocket을 포그라운드 서비스로 유지하면서
 * 상태 이벤트를 알림(Heads-up)과 TTS로 전달.
 */
class WsService : Service() {

    companion object {
        const val ACTION_START = "WS_START"
        const val ACTION_STOP  = "WS_STOP"
        const val EXTRA_WSURL  = "WS_URL"

        private const val CH_STATUS_ID   = "ws_status"   // 포그라운드 상태 채널(무음)
        private const val CH_STATUS_NAME = "WS 상태"

        private const val CH_ALERT_ID    = "ws_alert"    // 이벤트 알림(헤드업/소리/진동)
        private const val CH_ALERT_NAME  = "WS 알림"

        private const val FG_ID   = 1001
        private const val LOCAL_BROADCAST = "WS_EVENT"
    }

    // ------- state -------
    private var wsUrl: String? = null
    private var client: OkHttpClient? = null
    private var socket: WebSocket? = null
    private var retry = 0
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    // TTS
    private lateinit var tts: TextToSpeech
    private var ttsReady = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()

        // 채널 생성 + 즉시 포그라운드 진입(상태 채널)
        createChannels()
        startForeground(FG_ID, buildStatus("연결 대기 중…"))

        // OkHttp (WS keepalive)
        client = OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)        // 서버 idle-timeout 예방
            .retryOnConnectionFailure(true)
            .build()

        // TTS 초기화
        tts = TextToSpeech(this) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                val ok = tts.setLanguage(Locale.KOREAN)
                if (ok < TextToSpeech.LANG_AVAILABLE) tts.setLanguage(Locale.getDefault())
                tts.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                tts.setSpeechRate(1.0f)
                tts.setPitch(1.0f)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                wsUrl = intent.getStringExtra(EXTRA_WSURL)
                updateStatus("연결 시도…")
                connect()
            }
            ACTION_STOP -> {
                mainHandler.removeCallbacksAndMessages(null)
                runCatching { socket?.close(1000, "user stop") }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { socket?.close(1000, "destroy") }
        runCatching { client?.dispatcher?.executorService?.shutdown() }
        runCatching { tts.stop(); tts.shutdown() }
        super.onDestroy()
    }

    // ---------------- WebSocket ----------------

    private fun connect() {
        val url = wsUrl ?: return
        val req = Request.Builder().url(url).build()
        socket = client?.newWebSocket(req, listener)
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            retry = 0
            updateStatus("연결됨")
            sendLocal("connected")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            try {
                val obj = JSONObject(text)
                when (obj.optString("type")) {
                    "state" -> {
                        val value = obj.optString("value", "none").lowercase(Locale.ROOT)
                        sendLocal("state=$value")
                        showHeadsUp(value)  // 헤드업 알림
                        speakFor(value)     // TTS
                    }
                    "message", "echo" -> sendLocal(text)
                }
            } catch (e: Exception) {
                sendLocal("parse error: ${e.localizedMessage}")
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            updateStatus("연결 종료($code)")
            sendLocal("closed: $code/$reason")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            updateStatus("연결 실패: ${t.localizedMessage}")
            sendLocal("failure: ${t.localizedMessage}")

            // 지수 백오프 재연결 (2,4,8,16,30초)
            val n = min(5, ++retry)
            val delaySec = min(30.0, 2.0.pow(n.toDouble())).toLong()
            mainHandler.postDelayed({ connect() }, delaySec * 1000)
        }
    }

    // ---------------- Notification / TTS ----------------

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

            // 1) 포그라운드 상태 채널(무음/낮은 중요도)
            nm.createNotificationChannel(
                NotificationChannel(
                    CH_STATUS_ID, CH_STATUS_NAME, NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                }
            )

            // 2) 이벤트 알림 채널(헤드업용)
            val soundUri = android.media.RingtoneManager.getDefaultUri(
                android.media.RingtoneManager.TYPE_NOTIFICATION
            )
            nm.createNotificationChannel(
                NotificationChannel(
                    CH_ALERT_ID, CH_ALERT_NAME, NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    setSound(
                        soundUri,
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    enableVibration(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
            )
        }
    }

    private fun buildStatus(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        )
        return NotificationCompat.Builder(this, CH_STATUS_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("PCBridge")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun updateStatus(msg: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(FG_ID, buildStatus(msg))
    }

    private fun showHeadsUp(value: String) {
        val (title, body) = when (value) {
            "green"  -> "출발 신호" to "출발하세요!"
            "red"    -> "정지 신호" to "정지하세요!"
            "yellow" -> "주의 신호" to "주의하세요!"
            else     -> "신호 없음" to ""
        }

        val builder = NotificationCompat.Builder(this, CH_ALERT_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)         // 헤드업 조건
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)

        if (Build.VERSION.SDK_INT < 26) {
            builder.setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
        }

        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .notify((10000..19999).random(), builder.build())
    }

    private fun speakFor(value: String) {
        if (!ttsReady) return
        val sentence = when (value) {
            "green"  -> "출발하세요."
            "red"    -> "정지하세요."
            "yellow" -> "주의하세요."
            else     -> ""
        }
        if (sentence.isNotEmpty()) {
            tts.speak(sentence, TextToSpeech.QUEUE_FLUSH, null, "state-$value")
        }
    }

    private fun sendLocal(msg: String) {
        sendBroadcast(Intent(LOCAL_BROADCAST).putExtra("msg", msg))
    }
}
