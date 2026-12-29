package com.evey.m88s

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.annotation.StringRes
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.time.LocalTime
import java.util.Locale
import java.util.UUID

/** 안경과의 BLE 연결을 유지하고 버튼에 지정한 동작을 실행한다. */
class GlassesService : Service(), GlassesLink {
    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var writer: BluetoothGattCharacteristic? = null
    private val queue = ArrayDeque<ByteArray>()
    private var writing = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ringtone: Ringtone? = null
    private val photos = PhotoAssembler()
    private var fullPhoto: FullPhoto? = null
    private var mediaImport: MediaImport? = null
    private val wifi by lazy { GlassesWifi(this, main) { cmd, payload -> send(cmd, *payload) } }
    private val importLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "m88s:import")
    }
    private var ai: AiController? = null
    /** 블루투스가 끊겨 꺼진 AI 기능. 곧 다시 붙으면 켠다. */
    private var resumeMode: AiMode? = null
    private var droppedAt = 0L
    private var onMic: ((ByteArray) -> Unit)? = null
    private var onPhoto: ((ByteArray?) -> Unit)? = null
    private var onSpoken: (() -> Unit)? = null
    private val photoTimeout = Runnable { finishPhoto(null) }

    override val connected get() = writer != null
    override var phoneMicReady = false
        private set
    private val writeTimeout = Runnable { writing = false; writeNext() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Chat.load(this)
        showNotification()
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = spoken(id)

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = spoken(id)
        })
        ai = AiController(this, main, this)
        connect()
    }

    private fun spoken(id: String?) {
        if (id != ANSWER) return
        main.post { onSpoken?.also { onSpoken = null }?.invoke() }
    }

    override fun capturePhoto(done: (ByteArray?) -> Unit) {
        onPhoto = done
        main.removeCallbacks(photoTimeout)
        main.postDelayed(photoTimeout, 10_000)
        send(34, 0x31)
    }

    private fun finishPhoto(bytes: ByteArray?) {
        main.removeCallbacks(photoTimeout)
        onPhoto?.also { onPhoto = null }?.invoke(bytes)
    }

    override fun captureFullPhoto(shot: () -> Unit, done: (ByteArray?) -> Unit) {
        mediaImport?.cancel() // 안경의 Wi-Fi 는 한 번에 하나만 쓴다.
        fullPhoto?.cancel()
        fullPhoto = FullPhoto(main, { cmd, payload -> send(cmd, *payload) }, wifi, shot, done).also { it.start() }
    }

    override fun cancelPhoto() {
        onPhoto = null
        main.removeCallbacks(photoTimeout)
        fullPhoto?.cancel()
        fullPhoto = null
    }

    override fun startMic(onPacket: (ByteArray) -> Unit) {
        onMic = onPacket
        send(87, 0)
    }

    override fun stopMic() {
        if (onMic == null) return
        onMic = null
        if (connected) send(86, 0)
    }

    override fun speak(text: String, done: () -> Unit) {
        val engine = tts
        if (!ttsReady || engine == null) {
            Glasses.add(text(R.string.log_tts_unavailable))
            done()
            return
        }
        onSpoken = done
        engine.language = Locale(Lang.code(this))
        engine.speak(text.take(TextToSpeech.getMaxSpeechInputLength()), TextToSpeech.QUEUE_FLUSH, null, ANSWER)
    }

    override fun stopSpeaking() {
        onSpoken = null
        tts?.stop()
    }

    override fun text(@StringRes id: Int, vararg args: Any) = Lang.wrap(this).getString(id, *args)

    /** 언어를 바꾼 뒤에도 맞도록 시작 명령마다 다시 그린다. */
    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("glasses", text(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        val notification = buildNotification()
        val device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val wantsMic = AiSettings(this).phoneMic &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // 마이크 유형은 앱이 화면에 있을 때만 얻을 수 있다. 거절되면 안경 연결만 유지한다.
        phoneMicReady = wantsMic && runCatching {
            startForeground(1, notification, device or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        }.isSuccess
        if (!phoneMicReady) startForeground(1, notification, device)
    }

    private fun toggleImport() {
        mediaImport?.let { it.cancel(); return }
        // AI 기능은 인터넷과 안경을 쓰고 있어 함께 하지 않는다.
        if (!connected || ai?.mode != null) return
        val started = MediaImport(this, main, wifi) {
            mediaImport = null
            Glasses.importProgress = null
            if (importLock.isHeld) importLock.release()
            refreshNotification()
        }
        mediaImport = started
        Glasses.importProgress = "…"
        importLock.acquire(30 * 60 * 1000L)
        refreshNotification()
        started.start()
    }

    /** 기능을 쓰는 중이면 제목에 그 기능을 적는다. */
    private fun buildNotification(): Notification {
        val active = ai?.let { controller -> controller.mode?.let { controller.title(it) } } ?: when {
            mediaImport != null -> R.string.notif_import
            Glasses.recordingVideo -> R.string.notif_video
            Glasses.recordingAudio -> R.string.notif_record
            else -> null
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "glasses")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(if (active == null) text(R.string.notif_title) else text(R.string.notif_active, text(active)))
            .setContentIntent(open)
            .build()
    }

    /** startForeground 를 다시 부르면 마이크 자격을 잃을 수 있어 알림 내용만 바꾼다. */
    private fun refreshNotification() =
        getSystemService(NotificationManager::class.java).notify(1, buildNotification())

    override fun modeChanged() = refreshNotification()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showNotification()
        when (intent?.action) {
            PHOTO -> run(Action.PHOTO)
            RECORD -> run(Action.RECORD)
            VIDEO -> run(Action.VIDEO)
            RECONNECT -> connect()
            AI_START -> intent.getStringExtra(EXTRA_MODE)?.let { ai?.start(AiMode.valueOf(it)) }
            AI_END -> ai?.end()
            LIVE_PHOTO -> ai?.sendPhoto()
            IMPORT -> toggleImport()
        }
        return START_STICKY
    }

    private fun connect() {
        close()
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        val device = adapter.bondedDevices?.firstOrNull { it.name?.startsWith("M88") == true }
        if (device == null) {
            Glasses.add(text(R.string.log_no_device))
            return
        }
        Glasses.add(text(R.string.log_connecting, device.name))
        Glasses.searching = true
        // autoConnect=true: 안경이 꺼졌다 켜져도 시스템이 다시 붙여 준다.
        gatt = device.connectGatt(this, true, callback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun close() {
        val apOn = wifi.active
        ai?.stop()
        mediaImport?.cancel()
        val target = writer
        val link = gatt
        writer = null // 아래 정리가 끝나기 전에 새 명령이 줄에 서지 않게 한다.
        wifi.close()
        // 안경의 AP 가 켜진 채 남지 않게, 끊기 직전에 끄는 명령을 바로 쓴다.
        if (apOn && target != null) {
            link?.writeCharacteristic(target, Frame.encode(68, 0x30, 0x01), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        }
        onMic = null
        onPhoto = null
        main.removeCallbacks(photoTimeout)
        main.removeCallbacks(writeTimeout)
        queue.clear()
        writing = false
        if (apOn && target != null) Handler(Looper.getMainLooper()).postDelayed({ link?.close() }, 300)
        else link?.close()
        gatt = null
        Glasses.reset()
        refreshNotification()
    }

    private fun send(cmd: Int, vararg payload: Int) {
        if (writer == null) {
            if (cmd == 68) return // 끊는 중의 AP 끄기는 close 가 직접 보낸다.
            Glasses.add(text(R.string.log_not_connected))
            return
        }
        queue.add(Frame.encode(cmd, *payload))
        writeNext()
    }

    /** 쓰기는 한 번에 하나씩 보낸다. */
    private fun writeNext() {
        val target = writer ?: return
        if (writing) return
        val data = queue.removeFirstOrNull() ?: return
        writing = true
        gatt?.writeCharacteristic(target, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        main.postDelayed(writeTimeout, 2000)
    }

    private fun run(action: Action) {
        action.mode?.let { ai?.toggle(it); return }
        when (action) {
            Action.AI_STOP -> ai?.stop()
            Action.LIVE_PHOTO -> ai?.sendPhoto()
            Action.NONE -> Unit
            Action.PHOTO -> send(34, 0x30)
            Action.RECORD -> send(52, if (Glasses.recordingAudio) 0 else 1)
            Action.VIDEO -> send(if (Glasses.recordingVideo) 36 else 35, 0)
            Action.ANNOUNCE -> announce()
            Action.RING -> ring()
            else -> Unit
        }
    }

    private fun announce() {
        if (!ttsReady) {
            Glasses.add(text(R.string.log_tts_unavailable))
            return
        }
        val now = LocalTime.now()
        val battery = Glasses.battery?.let { text(R.string.say_battery, it) } ?: ""
        tts?.language = Locale(Lang.code(this))
        tts?.speak(text(R.string.say_time, now.hour, now.minute) + battery, TextToSpeech.QUEUE_FLUSH, null, "status")
    }

    private fun ring() {
        ringtone?.takeIf { it.isPlaying }?.let { it.stop(); return }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: return
        ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            play()
        }
        main.postDelayed({ ringtone?.stop() }, 15000)
    }

    private fun handle(frame: Frame) {
        if (frame.cmd == 70) { // AI 기능이 켜져 있을 때만 읽는다
            onMic?.invoke(frame.payload)
            return
        }
        Glasses.apply(frame)
        if (frame.cmd == 69) refreshNotification()
        val hex = frame.payload.joinToString(" ") { "%02X".format(it) }
        Glasses.add(text(R.string.log_received, "${frame.cmd} $hex"))
        wifi.onFrame(frame)
        fullPhoto?.onFrame(frame)
        val value = frame.payload.firstOrNull()?.toInt()
        when {
            frame.cmd == 248 && value == 1 -> press(Button.REAR)
            frame.cmd == 248 && value == 0 -> press(Button.EYE)
            frame.cmd == 252 && value == 0 -> press(Button.TOUCH)
            // 귀쪽 버튼을 누르면 안경이 AI용 마이크를 켜므로 바로 끈다.
            frame.cmd == 151 -> main.postDelayed({ if (connected && onMic == null) send(86, 0) }, 500)
            // AI 기능이 듣는 중에 안경이 마이크를 끄면 다시 켠다.
            frame.cmd == 153 || frame.cmd == 81 || frame.cmd == 73 ->
                main.postDelayed({ if (connected && onMic != null) send(87, 0) }, 500)
        }
    }

    private fun press(button: Button) {
        val action = assigned(button)
        if (ai?.canSendPhoto == true && button.sendsLivePhoto(action)) ai?.sendPhoto() else run(action)
    }

    private fun assigned(button: Button): Action {
        val name = getSharedPreferences(PREFS, MODE_PRIVATE).getString(button.name, null)
        return button.assigned(name, AiSettings(this).hasKey)
    }

    /** GATT 콜백은 다른 스레드에서 오므로 모두 메인 스레드로 넘긴다. */
    private val callback = object : BluetoothGattCallback() {
        private fun onMain(source: BluetoothGatt, block: () -> Unit) {
            main.post { if (source === gatt) block() }
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) = onMain(g) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                Glasses.add(text(R.string.log_dropped, status))
                ai?.mode?.takeIf { it != AiMode.VISION && it != AiMode.MEMO }?.let {
                    resumeMode = it
                    droppedAt = SystemClock.elapsedRealtime()
                }
                main.postDelayed({ if (g === gatt) connect() }, 3000)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = onMain(g) {
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = onMain(g) {
            val notify = g.getService(SERVICE)?.getCharacteristic(NOTIFY)
            val descriptor = notify?.getDescriptor(CCCD)
            if (notify == null || descriptor == null) {
                Glasses.add(text(R.string.log_no_service))
            } else {
                g.setCharacteristicNotification(notify, true)
                g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = onMain(g) {
            val file = g.getService(SERVICE)?.getCharacteristic(FILE)
            if (d.characteristic.uuid == NOTIFY && file != null) {
                g.setCharacteristicNotification(file, true)
                g.writeDescriptor(file.getDescriptor(CCCD), BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                return@onMain
            }
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
            g.setPreferredPhy(BluetoothDevice.PHY_LE_2M_MASK, BluetoothDevice.PHY_LE_2M_MASK,
                BluetoothDevice.PHY_OPTION_NO_PREFERRED)
            writer = g.getService(SERVICE)?.getCharacteristic(WRITE)
            Glasses.connected = writer != null
            Glasses.searching = false
            Glasses.add(text(R.string.status_connected))
            send(85, 0)  // 펌웨어 버전
            send(23, 0)  // 배터리
            send(64, 0)  // 미디어 개수
            send(69, 0)  // 상태
            resumeMode?.also { resumeMode = null }
                ?.takeIf { SystemClock.elapsedRealtime() - droppedAt < RESUME_WAIT_MS }
                ?.let { ai?.start(it) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            onMain(g) {
                main.removeCallbacks(writeTimeout)
                main.postDelayed({ writing = false; writeNext() }, 50)
            }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == FILE) {
                onMain(g) {
                    photos.accept(value)?.let { finishPhoto(it) }
                }
                return
            }
            val frame = Frame.decode(value) ?: return
            onMain(g) { handle(frame) }
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        close()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(1)
        ringtone?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val PREFS = "buttons"
        const val WANTED = "keepConnected"
        const val THEME = "theme"
        const val LANG = "lang"
        const val PHOTO = "com.evey.m88s.PHOTO"
        const val RECORD = "com.evey.m88s.RECORD"
        const val VIDEO = "com.evey.m88s.VIDEO"
        const val RECONNECT = "com.evey.m88s.RECONNECT"
        const val AI_START = "com.evey.m88s.AI_START"
        const val AI_END = "com.evey.m88s.AI_END"
        const val LIVE_PHOTO = "com.evey.m88s.LIVE_PHOTO"
        const val IMPORT = "com.evey.m88s.IMPORT"
        const val EXTRA_MODE = "mode"
        private const val ANSWER = "answer"
        private const val RESUME_WAIT_MS = 60_000L

        private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
        private val SERVICE = uuid("aa12")
        private val WRITE = uuid("aa13")
        private val NOTIFY = uuid("aa14")
        private val CCCD = uuid("2902")
        private val FILE = uuid("aa15")
    }
}
