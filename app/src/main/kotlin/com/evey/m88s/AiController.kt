package com.evey.m88s

import android.content.Context
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import okhttp3.Call
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** AI 기능이 안경을 쓰는 통로. */
interface GlassesLink {
    val connected: Boolean
    fun capturePhoto(done: (ByteArray?) -> Unit)
    /** 원본 화질 사진. 찍히면 shot, 파일을 받으면 done 을 부른다. */
    fun captureFullPhoto(shot: () -> Unit, done: (ByteArray?) -> Unit)
    fun cancelPhoto()
    /** 켜진 AI 기능이 바뀌었다. */
    fun modeChanged()
    fun startMic(onPacket: (ByteArray) -> Unit)
    fun stopMic()
    /** 폰 마이크를 지금 쓸 수 있는지(권한과 포그라운드 서비스 유형). */
    val phoneMicReady: Boolean
    fun speak(text: String, done: () -> Unit)
    fun stopSpeaking()
    fun text(id: Int, vararg args: Any): String
}

enum class VisionStage { SHOOTING, LISTENING, WAITING, ANSWERING }

enum class AiMode(val title: Int) {
    VISION(R.string.ai_vision), LIVE(R.string.ai_live), TRANSLATE(R.string.ai_translate),
    INTERPRET(R.string.ai_interpret), DUPLEX(R.string.ai_duplex), MEMO(R.string.ai_memo),
}

/** AI 모드의 시작과 종료. 모든 함수는 메인 스레드에서 부른다. */
class AiController(private val context: Context, private val main: Handler, private val glasses: GlassesLink) {
    private val settings = AiSettings(context)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "m88s:ai")

    /** 모드가 바뀔 때마다 증가한다. 늦게 온 콜백을 버리는 데 쓴다. */
    private var run = 0
    private val searcher = WebSearcher(context, main)
    private var opus: OpusStream? = null
    private var phoneMic: PhoneMic? = null
    private var session: LiveSession? = null
    private var out: AudioOut? = null
    private var phoneSession: LiveSession? = null
    private var call: Call? = null
    private var finishQuestion: (() -> Unit)? = null
    /** 수동 사진 방식의 LIVE 대화가 연결된 동안에만 있다. */
    private var sendLivePhoto: (() -> Unit)? = null
    /** 사진을 기다리는 take_photo 호출. id → 이름 */
    private val photoCalls = mutableMapOf<String, String>()
    private val memo = ByteArrayOutputStream()

    var mode: AiMode? = null
        private set(value) {
            field = value
            Glasses.aiMode = value
            glasses.modeChanged()
        }

    fun start(target: AiMode) {
        if (!settings.hasKey) return fail(glasses.text(R.string.ai_no_key))
        if (!glasses.connected) return fail(glasses.text(R.string.log_not_connected))
        if (mode == target) return
        val translating = target == AiMode.TRANSLATE || target == AiMode.DUPLEX
        if (translating && settings.phoneMic && !glasses.phoneMicReady) {
            return fail(glasses.text(R.string.phone_mic_not_ready))
        }
        stop()
        mode = target
        Chat.newRoom()
        wakeLock.acquire(60 * 60 * 1000L)
        Glasses.add(glasses.text(R.string.ai_started, glasses.text(title(target))))
        when (target) {
            AiMode.VISION -> startVision(run)
            AiMode.LIVE -> startLive(run)
            AiMode.TRANSLATE -> startTranslate(run, settings.myLanguage, phoneSpeaker = false)
            AiMode.INTERPRET -> startTranslate(run, settings.theirLanguage, phoneSpeaker = true)
            AiMode.DUPLEX -> startDuplex(run)
            AiMode.MEMO -> startMemo(run)
        }
    }

    fun toggle(target: AiMode) = if (mode == target) end() else start(target)

    /** 시야분석에서 질문을 녹음하는 중이면 질문을 끝내고 답을 받는다. 그 밖에는 끈다. */
    fun end() = finishQuestion?.invoke() ?: stop()

    /** 지정한 모드가 켜져 있을 때만 끈다. null 이면 무엇이든 끈다. */
    fun stop(only: AiMode? = null, announce: Boolean = true) {
        val current = mode ?: return
        if (only != null && only != current) return
        val recorded = if (current == AiMode.MEMO) synchronized(memo) { memo.toByteArray() } else null
        run++
        mode = null
        glasses.stopMic()
        glasses.stopSpeaking()
        glasses.cancelPhoto()
        opus?.release(); opus = null
        phoneMic?.release(); phoneMic = null
        session?.close(); session = null
        out?.release(); out = null
        phoneSession?.close(); phoneSession = null
        call?.cancel(); call = null
        finishQuestion = null
        sendLivePhoto = null
        photoCalls.clear()
        searcher.cancelAll()
        Glasses.sendingPhoto = false
        synchronized(memo) { memo.reset() }
        if (wakeLock.isHeld) wakeLock.release()
        Glasses.add(glasses.text(R.string.ai_stopped, glasses.text(title(current))))
        recorded?.let { Glasses.add(glasses.text(R.string.ai_recorded, it.size / (Pcm.RATE * 2))) }
        if (recorded != null && recorded.size > Pcm.RATE) summarize(recorded)
        else if (announce) glasses.speak(glasses.text(R.string.ai_stopped, glasses.text(title(current)))) {}
    }

    fun title(mode: AiMode) = mode.title

    private fun fail(message: String) {
        Glasses.add(message)
        glasses.speak(message) {}
    }

    private fun abort(message: String) {
        Glasses.add(message)
        stop()
        beep(ToneGenerator.TONE_SUP_ERROR, 700)
        main.postDelayed({ glasses.speak(glasses.text(R.string.ai_error)) {} }, 800)
    }

    private fun beep(type: Int = ToneGenerator.TONE_PROP_BEEP, ms: Int = 150) {
        val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
        tone.startTone(type, ms)
        main.postDelayed({ tone.release() }, ms + 250L)
    }

    /** 화면을 보지 않아도 알 수 있게 소리로 알린다. */
    private fun linkChanged(lost: Boolean) =
        if (lost) beep(ToneGenerator.TONE_SUP_ERROR, 500) else beep(ToneGenerator.TONE_PROP_ACK, 300)

    private fun prompt() = glasses.text(R.string.ai_system)

    // ── 시야분석 대화: 버튼 → 촬영 → 삐 → 질문 → 버튼 → 답변. 한 번 묻고 답하면 끝난다.

    private fun startVision(id: Int) {
        Glasses.vision = VisionStage.SHOOTING
        var photo: ByteArray? = null
        var photoDone = false
        var shotDone = false
        var waitingForPhoto: (() -> Unit)? = null
        val audio = ByteArrayOutputStream()

        fun submit() {
            if (id != run) return
            finishQuestion = null
            glasses.stopMic()
            opus?.release(); opus = null
            if (audio.size() < Pcm.RATE) return stop(AiMode.VISION) // 0.5초도 안 되면 취소로 본다.
            beep()
            Glasses.vision = VisionStage.WAITING
            Glasses.add(glasses.text(R.string.ai_asking))
            fun ask() {
                val wav = Pcm.wav(audio.toByteArray())
                recordQuestion(wav, photo)
                val started = SystemClock.elapsedRealtime()
                val body = GeminiJson.generate(
                    prompt(), emptyList(), glasses.text(R.string.ai_vision_prompt), photo, wav)
                val request = GeminiHttp.generate(settings.key, settings.chatModel, body, main) { result ->
                    if (id != run) return@generate
                    val ms = SystemClock.elapsedRealtime() - started
                    result.onSuccess { answer ->
                        call = null
                        Glasses.vision = VisionStage.ANSWERING
                        Glasses.add("(${ms}ms) $answer")
                        Chat.add(AiMode.VISION, false, answer)
                        glasses.speak(answer) { if (id == run) stop(AiMode.VISION, announce = false) }
                    }.onFailure {
                        Chat.add(AiMode.VISION, false, "⚠️ ${it.message.orEmpty()}")
                        abort("${settings.chatModel} (${ms}ms) ${it.message.orEmpty()}")
                    }
                }
                call = request
                // 응답이 없는 모델이 있다. 마냥 기다리지 않는다.
                main.postDelayed({
                    if (id == run && call === request) abort("${settings.chatModel}: no response in ${ANSWER_TIMEOUT_MS}ms")
                }, ANSWER_TIMEOUT_MS)
            }
            if (photoDone) ask() else waitingForPhoto = ::ask
        }

        fun listen() {
            if (id != run) return
            opus = OpusStream { pcm ->
                main.post {
                    if (id != run || finishQuestion == null) return@post
                    audio.write(Pcm.bytes(pcm))
                    if (audio.size() >= QUESTION_LIMIT) submit()
                }
            }
            val decoder = opus!!
            finishQuestion = ::submit
            Glasses.vision = VisionStage.LISTENING
            glasses.startMic { decoder.feed(it) }
        }

        fun shot() {
            if (id != run || shotDone) return
            shotDone = true
            // 삐 소리가 끝난 뒤에 녹음해야 질문에 섞이지 않는다.
            beep()
            main.postDelayed(::listen, 400)
        }

        fun arrived(bytes: ByteArray?) {
            if (id != run) return
            if (bytes == null) Glasses.add(glasses.text(R.string.ai_no_photo))
            photo = bytes
            photoDone = true
            bytes?.let(::keepLastPhoto)
            shot()
            waitingForPhoto?.invoke()
        }

        if (settings.fullPhoto) {
            glasses.captureFullPhoto(::shot) { bytes ->
                if (id != run) return@captureFullPhoto
                if (bytes != null) arrived(bytes)
                else {
                    Glasses.add(glasses.text(R.string.full_photo_failed))
                    glasses.capturePhoto(::arrived)
                }
            }
        } else {
            glasses.capturePhoto(::arrived)
        }
    }

    /** 대화 내역에 질문을 남긴다. 받아쓰기는 따로 요청해 답변을 늦추지 않는다. */
    private fun recordQuestion(wav: ByteArray, photo: ByteArray?) {
        val id = Chat.add(AiMode.VISION, true, glasses.text(R.string.chat_voice), photo)
        val body = GeminiJson.generate(TRANSCRIBE, emptyList(), TRANSCRIBE, null, wav)
        GeminiHttp.generate(settings.key, settings.chatModel, body, main) { result ->
            result.onSuccess { Chat.update(id, it) }
        }
    }

    /** 화질을 확인할 수 있게 마지막 사진 한 장을 앱 전용 저장소에 남기고 크기를 기록한다. */
    private fun keepLastPhoto(bytes: ByteArray) {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        Glasses.add("photo ${size.outWidth}x${size.outHeight} ${bytes.size / 1024}KB")
        File(context.filesDir, "last_vision.jpg").writeBytes(bytes)
    }

    // ── 라이브 대화: 마이크는 계속, 사진은 받는 즉시 다음 장을 찍어 보낸다.

    private fun startLive(id: Int) {
        val output = AudioOut(context)
        out = output
        var photos = false
        // 사진을 계속 보내는 방식에서는 AI 가 따로 찍을 필요가 없다.
        val photoTool = settings.voicePhoto && settings.photoInterval < 0
        lateinit var live: LiveSession
        live = LiveSession(
            key = settings.key,
            setup = { GeminiJson.liveSetup(settings.liveModel, prompt(), it, photoTool, settings.webSearch) },
            main = main,
            onReady = {
                if (id != run || photos) return@LiveSession
                photos = true
                beep()
                stream(id, live) { output.playing(Dest.GLASSES) }
                if (settings.photoInterval >= 0) nextPhoto(id, live)
                else sendLivePhoto = { onePhoto(id, live) }
            },
            onAudio = { output.play(Dest.GLASSES, it) },
            onInterrupted = { output.flush(Dest.GLASSES); Chat.interrupted("live") },
            onTranscript = { fromUser, text -> transcript(AiMode.LIVE, "live", fromUser, text) },
            onTurnComplete = { Chat.endTurn("live") },
            onFailed = { if (id == run) abort(it) },
            onLink = { if (id == run) linkChanged(it) },
            onReset = { photoCalls.clear() },
            log = Glasses::add,
            watchResponse = true,
            onToolCall = { call, name, args ->
                if (id != run) return@LiveSession
                Glasses.add("tool $name")
                when (name) {
                    GeminiJson.TAKE_PHOTO -> {
                        photoCalls[call] = name
                        onePhoto(id, live) // 이미 찍는 중이면 그 사진으로 함께 답한다.
                    }
                    GeminiJson.WEB_SEARCH -> search(id, live, call, args.optString("query"))
                    else -> live.send(GeminiJson.toolResponse(call, name, ok = false))
                }
            },
            onToolCancel = { photoCalls.remove(it); searcher.cancel(it) },
        )
        session = live
        live.connect()
    }

    val canSendPhoto get() = sendLivePhoto != null

    /** 수동 방식의 LIVE 대화에 지금 보이는 장면 한 장을 보낸다. */
    fun sendPhoto() {
        sendLivePhoto?.invoke()
    }

    private fun onePhoto(id: Int, live: LiveSession) {
        if (id != run || Glasses.sendingPhoto) return
        Glasses.sendingPhoto = true
        glasses.capturePhoto { bytes ->
            if (id != run) return@capturePhoto
            Glasses.sendingPhoto = false
            if (bytes == null) Glasses.add(glasses.text(R.string.live_photo_failed))
            else {
                live.send(GeminiJson.realtime("video", "image/jpeg", bytes))
                Glasses.add(glasses.text(R.string.live_photo_sent))
                Chat.add(AiMode.LIVE, true, "", bytes)
            }
            respondPhotoCalls(id, live, bytes != null)
        }
    }

    private fun search(id: Int, live: LiveSession, call: String, query: String) {
        if (query.isBlank()) return live.send(GeminiJson.searchResponse(call, null))
        val line = "🔎 $query"
        Glasses.add(line)
        Chat.add(AiMode.LIVE, false, line)
        searcher.search(call, query) { text ->
            if (id == run) live.send(GeminiJson.searchResponse(call, text))
        }
    }

    private fun respondPhotoCalls(id: Int, live: LiveSession, ok: Boolean) {
        if (photoCalls.isEmpty()) return
        // 영상과 도구 응답은 처리 순서가 보장되지 않아, 사진이 먼저 반영되도록 잠깐 뒤에 답한다.
        main.postDelayed({
            if (id != run) return@postDelayed
            photoCalls.forEach { (call, name) -> live.send(GeminiJson.toolResponse(call, name, ok)) }
            photoCalls.clear()
        }, if (ok) 500L else 0L)
    }

    private fun nextPhoto(id: Int, live: LiveSession) {
        if (id != run) return
        val started = SystemClock.elapsedRealtime()
        glasses.capturePhoto { bytes ->
            if (id != run) return@capturePhoto
            bytes?.let {
                live.send(GeminiJson.realtime("video", "image/jpeg", it))
                Chat.add(AiMode.LIVE, true, "", it)
            }
            // 전송 자체가 약 3초 걸려 1fps 제한에 걸리지 않는다. 실패하면 잠시 쉰다.
            val rest = settings.photoInterval * 1000L - (SystemClock.elapsedRealtime() - started)
            main.postDelayed({ nextPhoto(id, live) }, maxOf(rest, if (bytes == null) 3000L else 100L))
        }
    }

    private fun stream(id: Int, live: LiveSession, usePhone: Boolean = false, mute: () -> Boolean) =
        listen(id, usePhone, sender(live, mute))

    /** 마이크 음성을 100ms 씩 보낸다. mute 인 동안은 무음을 보내 되울림을 막는다. */
    private fun sender(live: LiveSession, mute: () -> Boolean): (ShortArray) -> Unit {
        val chunk = ByteArrayOutputStream()
        return { pcm ->
            chunk.write(if (mute()) ByteArray(pcm.size * 2) else Pcm.bytes(pcm))
            if (chunk.size() >= Pcm.RATE / 5) {
                live.send(GeminiJson.realtime("audio", "audio/pcm;rate=16000", chunk.toByteArray()))
                chunk.reset()
            }
        }
    }

    private fun listen(id: Int, usePhone: Boolean, onPcm: (ShortArray) -> Unit) {
        if (usePhone) {
            phoneMic = PhoneMic(context, onPcm)
            return
        }
        val decoder = OpusStream(onPcm)
        opus = decoder
        glasses.startMic { if (id == run) decoder.feed(it) }
    }

    private fun transcript(kind: AiMode, channel: String, fromUser: Boolean, text: String) {
        Chat.stream(kind, channel, fromUser, text)
        Glasses.transcript(if (fromUser) "🎤 " else "🔊 ", text)
    }

    // ── 통역: 통역 모델은 목표 언어로 들리는 소리는 다시 말하지 않으므로 마이크를 끄지 않는다.

    private fun startTranslate(id: Int, target: String, phoneSpeaker: Boolean) {
        val output = AudioOut(context)
        out = output
        val dest = if (phoneSpeaker) Dest.PHONE else Dest.GLASSES
        val kind = if (phoneSpeaker) AiMode.INTERPRET else AiMode.TRANSLATE
        var streaming = false
        lateinit var live: LiveSession
        live = LiveSession(
            key = settings.key,
            setup = { GeminiJson.translateSetup(settings.translateModel, target, settings.translateVoice) },
            main = main,
            onReady = {
                if (id != run || streaming) return@LiveSession
                streaming = true
                beep()
                stream(id, live, usePhone = !phoneSpeaker && settings.phoneMic) { false }
            },
            onAudio = { output.play(dest, it) },
            onInterrupted = { output.flush(dest); Chat.interrupted(dest.name) },
            onTranscript = { fromUser, text -> transcript(kind, dest.name, fromUser, text) },
            onTurnComplete = { Chat.endTurn(dest.name) },
            onFailed = { if (id == run) abort(it) },
            onLink = { if (id == run) linkChanged(it) },
            log = Glasses::add,
        )
        session = live
        live.connect()
    }

    // ── 양방향 통역: 같은 마이크를 두 연결에 보낸다. 내 언어는 안경으로, 상대 언어는 폰 스피커로 낸다.

    private fun startDuplex(id: Int) {
        val output = AudioOut(context)
        out = output
        var ready = 0

        lateinit var toMe: LiveSession
        lateinit var toThem: LiveSession
        fun connect(target: String, dest: Dest, showInput: Boolean): LiveSession {
            var counted = false
            return LiveSession(
                key = settings.key,
                setup = { GeminiJson.translateSetup(settings.translateModel, target, settings.translateVoice) },
                main = main,
                onReady = {
                    if (id != run || counted) return@LiveSession
                    counted = true
                    if (++ready < 2) return@LiveSession
                    beep()
                    // 한쪽에서 나오는 번역음을 다른 연결이 다시 번역하지 않게, 그동안 그쪽에는 무음을 보낸다.
                    // 내 말 쪽은 폰 스피커의 번역음도 마이크에 들어오므로, 어느 쪽이든 소리가 나면 막는다.
                    duplexStream(id, toMe, { output.playing(Dest.PHONE) }, toThem,
            { output.playing(Dest.PHONE) || output.playing(Dest.GLASSES) })
                },
                onAudio = { output.play(dest, it) },
                onInterrupted = { output.flush(dest); Chat.interrupted(dest.name) },
                onTranscript = { fromUser, text ->
                    if (showInput || !fromUser) transcript(AiMode.DUPLEX, dest.name, fromUser, text)
                },
                onTurnComplete = { Chat.endTurn(dest.name) },
                onFailed = { if (id == run) abort(it) },
                onLink = { if (id == run) linkChanged(it) },
                log = Glasses::add,
            )
        }
        toMe = connect(settings.myLanguage, Dest.GLASSES, showInput = true)
        toThem = connect(settings.theirLanguage, Dest.PHONE, showInput = false)
        session = toMe
        phoneSession = toThem
        toMe.connect()
        toThem.connect()
    }

    /** 내 말(b)은 항상 안경 마이크로, 상대방 말(a)은 설정에 따라 폰 또는 안경 마이크로 듣는다. */
    private fun duplexStream(id: Int, a: LiveSession, muteA: () -> Boolean, b: LiveSession, muteB: () -> Boolean) {
        val toTheirs = sender(b, muteB)
        val toMine = sender(a, muteA)
        if (settings.phoneMic) {
            listen(id, usePhone = true, toMine)
            listen(id, usePhone = false, toTheirs)
        } else {
            listen(id, usePhone = false) { pcm ->
                toMine(pcm)
                toTheirs(pcm)
            }
        }
    }

    // ── 음성 메모: 끝낼 때까지 녹음한 뒤 받아쓰기와 요약을 만든다.

    private fun startMemo(id: Int) {
        beep()
        opus = OpusStream { pcm ->
            synchronized(memo) { if (id == run) memo.write(Pcm.bytes(pcm)) }
            if (memo.size() >= MEMO_LIMIT) main.post { if (id == run) stop(AiMode.MEMO) }
        }
        val decoder = opus!!
        glasses.startMic { if (id == run) decoder.feed(it) }
    }

    private fun summarize(pcm: ByteArray) {
        Glasses.add(glasses.text(R.string.ai_asking))
        val room = Chat.room
        val body = GeminiJson.generate(prompt(), emptyList(), glasses.text(R.string.ai_memo_prompt), null, Pcm.wav(pcm))
        GeminiHttp.generate(settings.key, settings.chatModel, body, main) { result ->
            result.onSuccess { text ->
                val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                File(context.filesDir, "memos").apply { mkdirs() }.resolve("$name.txt").writeText(text)
                Glasses.memo = text
                Chat.add(AiMode.MEMO, false, text, room = room)
                Glasses.add(glasses.text(R.string.ai_memo_saved))
                glasses.speak(glasses.text(R.string.ai_memo_saved)) {}
            }.onFailure { fail(it.message.orEmpty()) }
        }
    }

    private companion object {
        private const val TRANSCRIBE =
            "Transcribe the speech exactly, in the language spoken. Reply with the transcript only."
        const val MEMO_LIMIT = Pcm.RATE * 2 * 8 * 60 // 8분: 인라인 전송 크기 안쪽
        private const val QUESTION_LIMIT = Pcm.RATE * 2 * 60
        private const val ANSWER_TIMEOUT_MS = 30_000L
    }
}
