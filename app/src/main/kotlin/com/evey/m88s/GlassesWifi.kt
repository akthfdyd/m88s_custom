package com.evey.m88s

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** 안경의 파일 서버. 백그라운드 스레드에서만 부른다. */
class GlassesHttp(private val client: OkHttpClient) {
    fun open(path: String): Response {
        val response = client.newCall(Request.Builder().url("http://192.168.169.1/$path").build()).execute()
        if (!response.isSuccessful) {
            response.close()
            error("HTTP ${response.code} $path")
        }
        return response
    }

    fun bytes(path: String): ByteArray = open(path).use { it.body!!.bytes() }

    fun files(): JSONObject {
        // 접속 직후에는 안경의 웹 서버가 아직 안 열려 있을 수 있다.
        val list = runCatching { bytes("app/getfilelist") }.getOrElse {
            Thread.sleep(1500)
            bytes("app/getfilelist")
        }
        return JSONObject(String(list))
    }
}

/**
 * 안경의 Wi-Fi 연결 하나(PROTOCOL.md 6절). 원본 사진과 파일 가져오기가 함께 쓰고, 마지막 작업이 끝나면 안경의 AP 를 끈다.
 * 안경은 AP 가 켜진 동안 사진 명령에 응답하지 않으므로 작업 없이 켜 두지 않는다.
 * bindProcessToNetwork 를 쓰지 않으므로 그동안에도 다른 통신은 모바일 데이터로 나간다.
 * 모든 함수는 메인 스레드에서 부른다. 안경의 파일은 지우지 않는다.
 */
class GlassesWifi(
    context: Context,
    private val main: Handler,
    private val send: (cmd: Int, payload: IntArray) -> Unit,
) {
    class Job(val work: (GlassesHttp) -> Unit, val done: (Throwable?) -> Unit) {
        var finished = false
        var running = false
    }

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val jobs = mutableListOf<Job>()
    private var opening = false
    private var network: ConnectivityManager.NetworkCallback? = null
    private var client: OkHttpClient? = null
    private var attempt = 1
    private var pendingConnect: Runnable? = null
    private val timeout = Runnable { fail(IllegalStateException("Wi-Fi timeout")) }
    private val reopen = Runnable { if (jobs.isNotEmpty()) open() }

    /** 안경의 AP 를 켜 둔 상태인지. */
    val active get() = opening || client != null

    fun run(work: (GlassesHttp) -> Unit, done: (Throwable?) -> Unit): Job {
        val job = Job(work, done)
        jobs.add(job)
        if (client != null) launch(job) else open()
        return job
    }

    /** 작업을 버린다. done 은 부르지 않는다. */
    fun cancel(job: Job) {
        if (job.finished) return
        job.finished = true
        jobs.remove(job)
        if (job.running) client?.dispatcher?.cancelAll()
        releaseIfIdle()
    }

    fun onFrame(frame: Frame) {
        if (!opening || network != null || pendingConnect != null || frame.cmd != 37) return
        val ssid = String(frame.payload, Charsets.US_ASCII).trim { it <= ' ' }
        // AP 를 켠 직후에 붙으면 안경이 접속을 거절하는 경우가 있어 잠깐 기다린다.
        val next = Runnable {
            pendingConnect = null
            connect(ssid)
        }
        pendingConnect = next
        main.postDelayed(next, 2500)
    }

    /** 안경과의 BLE 가 끊겼다. 기다리던 작업은 실패로 끝낸다. */
    fun close() {
        fail(IllegalStateException("disconnected"))
    }

    private fun open() {
        if (active) return
        main.removeCallbacks(reopen)
        opening = true
        send(57, intArrayOf(0x30))
        // 처음에는 시스템의 연결 승인 창을 눌러야 해서 넉넉히 기다린다.
        main.postDelayed(timeout, 45_000)
    }

    private fun connect(ssid: String) {
        Glasses.add("Wi-Fi $ssid")
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(PASSWORD).build())
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(available: Network) {
                if (network !== this || client != null) return
                main.removeCallbacks(timeout)
                opening = false
                attempt = 1
                client = OkHttpClient.Builder().socketFactory(available.socketFactory).proxy(Proxy.NO_PROXY)
                    .connectTimeout(5, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
                jobs.toList().forEach(::launch)
            }

            override fun onUnavailable() {
                if (network === this) retryOrFail(IllegalStateException("Wi-Fi rejected"))
            }

            override fun onLost(lost: Network) {
                if (network !== this) return
                fail(IllegalStateException("Wi-Fi lost"))
            }
        }
        network = callback
        runCatching { connectivity.requestNetwork(request, callback, main) }.onFailure { fail(it) }
    }

    private fun launch(job: Job) {
        val http = GlassesHttp(client ?: return)
        job.running = true
        Thread {
            val failure = runCatching { job.work(http) }.exceptionOrNull()
            main.post {
                if (job.finished) return@post
                job.finished = true
                jobs.remove(job)
                releaseIfIdle()
                job.done(failure)
            }
        }.start()
    }

    /** 접속이 거절되면 AP 를 껐다 켜서 두 번 더 시도한다. */
    private fun retryOrFail(failure: Throwable) {
        if (attempt >= ATTEMPTS) return fail(failure)
        attempt++
        Glasses.add("${failure.message}, retry $attempt/$ATTEMPTS")
        release()
        main.postDelayed(reopen, 3000)
    }

    private fun fail(failure: Throwable) {
        if (jobs.isNotEmpty()) Glasses.add("Wi-Fi: ${failure.message}")
        attempt = 1
        main.removeCallbacks(reopen)
        val waiting = jobs.toList()
        jobs.clear()
        client?.dispatcher?.cancelAll()
        release()
        waiting.forEach {
            it.finished = true
            it.done(failure)
        }
    }

    private fun releaseIfIdle() {
        if (jobs.isNotEmpty()) return
        main.removeCallbacks(reopen)
        release()
    }

    private fun release() {
        if (!active) return
        opening = false
        client = null
        main.removeCallbacks(timeout)
        pendingConnect?.let(main::removeCallbacks)
        pendingConnect = null
        network?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        network = null
        send(68, intArrayOf(0x30, 0x01))
    }

    private companion object {
        const val ATTEMPTS = 3
        const val PASSWORD = "12345678" // 안경의 기본값
    }
}
