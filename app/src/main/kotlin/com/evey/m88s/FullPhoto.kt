package com.evey.m88s

import android.os.Handler
import org.json.JSONObject

/** 안경에 원본 사진을 찍고 안경의 Wi-Fi 로 받아 온다. 모든 함수는 메인 스레드에서 부른다. */
class FullPhoto(
    private val main: Handler,
    private val send: (cmd: Int, payload: IntArray) -> Unit,
    private val wifi: GlassesWifi,
    private val shot: () -> Unit,
    private val done: (ByteArray?) -> Unit,
) {
    private var job: GlassesWifi.Job? = null
    private var ended = false
    private val timeout = Runnable {
        Glasses.add("Wi-Fi photo: no shot")
        end()
        done(null)
    }

    fun start() {
        send(34, intArrayOf(0x30))
        main.postDelayed(timeout, 8_000)
    }

    fun onFrame(frame: Frame) {
        if (ended || job != null || frame.cmd != 66) return // 저장이 끝나면 파일 수가 바뀐다
        main.removeCallbacks(timeout)
        shot()
        var photo: Pair<String, ByteArray>? = null
        job = wifi.run(work = { http ->
            val list = http.files()
            val name = latestPhoto(list) ?: error("no photo in ${list.toString().take(200)}")
            photo = name to http.bytes(name.removePrefix("/"))
        }) { failure ->
            ended = true
            failure?.let { Glasses.add("Wi-Fi photo: ${it.message}") }
            photo?.let { Glasses.add("${it.first} ${it.second.size / 1024}KB") }
            done(photo?.second)
        }
    }

    fun cancel() = end()

    private fun end() {
        if (ended) return
        ended = true
        main.removeCallbacks(timeout)
        job?.let(wifi::cancel)
    }

    companion object {
        /** 파일 목록에서 가장 최근 사진의 이름. */
        fun latestPhoto(list: JSONObject): String? = MediaImport.entries(list)
            .filter { it.name.endsWith(".jpg", ignoreCase = true) }
            .maxWithOrNull(compareBy<MediaImport.Entry>({ it.created }, { it.name }))
            ?.name
    }
}
