package com.evey.m88s

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 화면이 읽는 안경 상태와 이벤트 기록. 메인 스레드에서만 바꾼다. */
object Glasses {
    var connected by mutableStateOf(false)
    var searching by mutableStateOf(false)
    var battery by mutableStateOf<Int?>(null)
    var charging by mutableStateOf(false)
    var firmware by mutableStateOf<String?>(null)
    var mediaCount by mutableStateOf<Int?>(null)
    var takingPhoto by mutableStateOf(false)
    var recordingAudio by mutableStateOf(false)
    var recordingVideo by mutableStateOf(false)
    var aiMode by mutableStateOf<AiMode?>(null)
    var memo by mutableStateOf("")
    var sendingPhoto by mutableStateOf(false)
    /** 파일을 가져오는 중이면 "몇 번째/전체", 아니면 null. */
    var importProgress by mutableStateOf<String?>(null)
    /** 시야분석 대화가 지금 어느 단계인지. */
    var vision by mutableStateOf(VisionStage.SHOOTING)
    private var lastPrefix: String? = null
    var log by mutableStateOf(listOf<String>())
        private set

    private val main = Handler(Looper.getMainLooper())

    fun add(message: String) {
        Log.i("M88", message)
        main.post {
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            log = (listOf("$time  $message") + log).take(200)
            lastPrefix = null
        }
    }

    /** 이어지는 자막 조각은 같은 줄에 붙인다. */
    fun transcript(prefix: String, piece: String) {
        main.post {
            val first = log.firstOrNull()
            if (lastPrefix == prefix && first != null && first.length < 300) {
                log = listOf(first + piece) + log.drop(1)
            } else {
                log = (listOf(prefix + piece.trimStart()) + log).take(200)
                lastPrefix = prefix
            }
        }
    }

    fun reset() {
        connected = false
        searching = false
        battery = null
        charging = false
        firmware = null
        mediaCount = null
        takingPhoto = false
        recordingAudio = false
        recordingVideo = false
    }

    /** 안경이 보낸 프레임으로 상태를 갱신한다. PROTOCOL.md 5절. */
    fun apply(frame: Frame) {
        val p = frame.payload.map { it.toInt() and 0xFF }
        when (frame.cmd) {
            23 -> if (p.size >= 3) {
                battery = (p[0] and 0x0F) * 10 + (p[1] and 0x0F)
                charging = p[2] != 0
            }
            83 -> if (p.size >= 2) {
                charging = p[0] != 0
                battery = p[1]
            }
            85 -> if (p.size >= 3) firmware = "${p[0]}.${p[1]}.${p[2]}"
            66 -> if (p.size >= 2) mediaCount = (p[0] shl 8) or p[1]
            69 -> if (p.size >= 3) {
                takingPhoto = p[0] != 0
                recordingAudio = p[1] != 0
                recordingVideo = p[2] != 0
            }
        }
    }
}
