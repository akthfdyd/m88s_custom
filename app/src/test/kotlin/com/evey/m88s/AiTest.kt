package com.evey.m88s

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.sin

class AiTest {
    private val loud = ShortArray(320) { (4000 * sin(it / 3.0)).toInt().toShort() }

    /** 실측 형태: 52 58 | LEN | CMD | PAYLOAD | SUM | 58 52. 조각 앞 4바이트는 사진이 아니다. */
    @Test
    fun assemblesPhotoChunks() {
        fun frame(cmd: Int, vararg payload: Int) =
            (listOf(0x52, 0x58, 0, payload.size + 2, cmd) + payload.toList() + listOf(0, 0x58, 0x52))
                .map { it.toByte() }.toByteArray()
        val photo = PhotoAssembler()
        assertNull(photo.accept(frame(151, 0, 0, 0x3E, 0x5C)))
        assertNull(photo.accept(frame(152, 0, 0, 0, 0, 0xFF, 0xD8)))
        assertNull(photo.accept(frame(152, 0, 0, 0, 2, 0xFF, 0xD9)))
        assertArrayEquals(byteArrayOf(-1, -40, -1, -39), photo.accept(frame(153)))
    }

    @Test
    fun buildsRequestsAndReadsAnswer() {
        val body = GeminiJson.generate("s", listOf(true to "q", false to "a"), "p", byteArrayOf(1), byteArrayOf(2))
        assertEquals(3, body.getJSONArray("contents").length())
        val response = JSONObject("""{"candidates":[{"content":{"parts":[{"thought":true,"text":"x"},{"text":" 답 "}]}}]}""")
        assertEquals("답", GeminiJson.answer(response))
        val setup = GeminiJson.translateSetup("m", "ko", null).getJSONObject("setup")
        assertEquals("ko", setup.getJSONObject("generationConfig").getJSONObject("translationConfig")
            .getString("targetLanguageCode"))
    }

    @Test
    fun rejectsKeysThatWouldBreakRequests() {
        assertEquals(true, AiSettings.isKeyText("AIza-Sy_123"))
        listOf("", "여ㅡ", "ab cd").forEach { assertEquals(false, AiSettings.isKeyText(it)) }
    }

    @Test
    fun splitsModelsByUse() {
        fun model(name: String, method: String) =
            """{"name":"models/$name","supportedGenerationMethods":["$method"]}"""
        val models = GeminiJson.models(JSONObject("""{"models":[
            ${model("gemini-x-flash", "generateContent")},
            ${model("gemini-x-flash-tts", "generateContent")},
            ${model("gemini-live-x", "bidiGenerateContent")},
            ${model("gemini-x-live-translate", "bidiGenerateContent")}]}"""))
        assertEquals(ModelList(listOf("gemini-x-flash"), listOf("gemini-live-x"), listOf("gemini-x-live-translate")), models)
    }

    @Test
    fun silenceDoesNotCountAsPlayback() {
        assertEquals(false, AudioOut.isAudible(ByteArray(4800)))
        assertEquals(true, AudioOut.isAudible(Pcm.bytes(loud)))
    }

    @Test
    fun playsOneOutputAtATimeAndDropsLongSilence() {
        val queue = OutputQueue()
        val speech = ByteArray(4800) { 1 }
        repeat(20) { queue.add(Dest.PHONE, ByteArray(4800), false) }
        assertNull(queue.next(null, true))
        queue.add(Dest.GLASSES, speech, true)
        queue.add(Dest.PHONE, speech, true)
        assertEquals(Dest.GLASSES, queue.next(null, true)!!.first)
        assertNull(queue.next(Dest.GLASSES, false))
        assertEquals(Dest.PHONE, queue.next(Dest.GLASSES, true)!!.first)
    }

    @Test
    fun readsOldStartStopAssignmentsAsToggle() {
        assertEquals(Action.DUPLEX, Button.REAR.assigned("DUPLEX_START", true))
        assertEquals(Action.LIVE, Button.REAR.assigned("LIVE_STOP", true))
        assertEquals(Action.AI_STOP, Button.REAR.assigned("AI_STOP", true))
        assertEquals(Action.ANNOUNCE, Button.REAR.assigned("DUPLEX", false))
    }

    @Test
    fun fixesTranslationVoiceOnlyWhenChosen() {
        fun generation(voice: String?) =
            GeminiJson.translateSetup("m", "ko", voice).getJSONObject("setup").getJSONObject("generationConfig")
        assertEquals(false, generation(null).has("speechConfig"))
        assertEquals("Kore", generation("Kore").getJSONObject("speechConfig").getJSONObject("voiceConfig")
            .getJSONObject("prebuiltVoiceConfig").getString("voiceName"))
    }

    @Test
    fun picksNewestPhotoFromFileList() {
        val list = org.json.JSONObject("""{"result":0,"info":[{"files":[
            {"name":"a.jpg","createtimestr":"100"},{"name":"b.JPG","createtimestr":"200"},
            {"name":"c.mp4","createtimestr":"300"}]}]}""")
        assertEquals("b.JPG", FullPhoto.latestPhoto(list))
        assertNull(FullPhoto.latestPhoto(org.json.JSONObject("""{"result":0,"info":[]}""")))
    }

    @Test
    fun otherButtonSendsPhotoDuringLiveChat() {
        assertEquals(true, Button.REAR.sendsLivePhoto(Action.ANNOUNCE))
        assertEquals(false, Button.TOUCH.sendsLivePhoto(Action.LIVE))
        assertEquals(false, Button.REAR.sendsLivePhoto(Action.AI_STOP))
        assertEquals(false, Button.EYE.sendsLivePhoto(Action.NONE))
    }

    @Test
    fun writesWavHeader() {
        val wav = Pcm.wav(ByteArray(320))
        assertEquals(364, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
    }

    @Test
    fun liveSetupRegistersBlockingPhotoTool() {
        fun setup(model: String, tool: Boolean) =
            GeminiJson.liveSetup(model, "sys", null, tool).getJSONObject("setup")
        assertEquals(false, setup("gemini-live-1", false).has("tools"))
        val declaration = setup("gemini-live-1", true).getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations").getJSONObject(0)
        assertEquals("take_photo", declaration.getString("name"))
        assertEquals("BLOCKING", declaration.getString("behavior"))
        val old = setup("gemini-3.1-flash-live-preview", true).getJSONArray("tools").getJSONObject(0)
            .getJSONArray("functionDeclarations").getJSONObject(0)
        assertEquals(false, old.has("behavior"))
        val response = GeminiJson.toolResponse("7", "take_photo", true).getJSONObject("toolResponse")
            .getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("7", response.getString("id"))
        val both = GeminiJson.liveSetup("gemini-live-1", "sys", null, photoTool = true, search = true)
            .getJSONObject("setup").getJSONArray("tools")
        val names = both.getJSONObject(0).getJSONArray("functionDeclarations")
        assertEquals("web_search", names.getJSONObject(1).getString("name"))
        assertEquals("a\nb", WebSearcher.clean(" a \n\na\nb"))
        assertEquals(true, WebSearcher.stillWriting("AI 개요 생성 중"))
    }

    @Test
    fun chatJoinsStreamedPiecesIntoBubbles() {
        Chat.clear()
        Chat.stream(AiMode.LIVE, "live", true, "안녕", now = 1_000)
        Chat.stream(AiMode.LIVE, "live", false, "네 ", now = 1_100)
        Chat.stream(AiMode.LIVE, "live", true, "하세요", now = 1_200)
        Chat.stream(AiMode.LIVE, "live", false, "반가워요", now = 1_300)
        assertEquals(listOf("안녕하세요", "네 반가워요"), Chat.messages.map { it.text })
        Chat.endTurn("live")
        Chat.stream(AiMode.LIVE, "live", true, "다음", now = 1_400)
        Chat.stream(AiMode.LIVE, "live", true, "한참 뒤", now = 20_000)
        assertEquals(4, Chat.messages.size)
        assertEquals(Chat.messages, Chat.decode(Chat.encode(Chat.messages)))
        Chat.newRoom(now = 30_000)
        Chat.add(AiMode.VISION, false, "답", now = 30_000)
        assertEquals(listOf(1, 4), Chat.rooms(Chat.messages).map { it.size })
    }
}
