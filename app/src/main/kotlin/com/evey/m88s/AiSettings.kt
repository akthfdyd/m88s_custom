package com.evey.m88s

import android.content.Context

/** Gemini 키, 모델 이름, 통역 언어. 앱 전용 저장소에만 둔다. */
class AiSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences(GlassesService.PREFS, Context.MODE_PRIVATE)

    private fun get(name: String, fallback: String) =
        prefs.getString(name, null)?.takeIf { it.isNotBlank() } ?: fallback

    private fun set(name: String, value: String) = prefs.edit().putString(name, value.trim()).apply()

    var key: String
        get() = get("geminiKey", "").takeIf(::isKeyText).orEmpty()
        set(value) = set("geminiKey", value)
    val hasKey get() = key.isNotEmpty()

    var chatModel: String
        get() = get("chatModel", "gemini-flash-lite-latest")
        set(value) = set("chatModel", value)
    var liveModel: String
        get() = get("liveModel", "gemini-live-1")
        set(value) = set("liveModel", value)
    var translateModel: String
        get() = get("translateModel", "gemini-4-live-translate")
        set(value) = set("translateModel", value)

    /** 통역 목소리 선택값. [SPEAKER_VOICE] 면 말하는 사람을 따라 한다. */
    var voiceChoice: String
        get() = get("translateVoice", voices.first())
        set(value) = set("translateVoice", value)
    val translateVoice get() = voiceChoice.takeIf { it != SPEAKER_VOICE }

    /** 마지막으로 받은 모델 목록. 설정 화면의 선택창에 쓴다. */
    var models: ModelList
        get() = ModelList(stored("chatModels"), stored("liveModels"), stored("translateModels"))
        set(value) {
            prefs.edit()
                .putStringSet("chatModels", value.chat.toSet())
                .putStringSet("liveModels", value.live.toSet())
                .putStringSet("translateModels", value.translate.toSet())
                .apply()
            // 고른 모델이 목록에 없으면 목록의 것으로 바꾼다.
            if (value.chat.isNotEmpty() && chatModel !in value.chat) chatModel = value.chat.last()
            if (value.live.isNotEmpty() && liveModel !in value.live) liveModel = value.live.last()
            if (value.translate.isNotEmpty() && translateModel !in value.translate) {
                translateModel = value.translate.last()
            }
        }

    private fun stored(name: String) = prefs.getStringSet(name, emptySet())!!.sorted()

    /** 시야분석에 원본 화질 사진을 쓴다. 안경의 Wi-Fi 로 받아 온다. */
    var fullPhoto: Boolean
        get() = prefs.getBoolean("fullPhoto", false)
        set(value) = prefs.edit().putBoolean("fullPhoto", value).apply()

    /** LIVE 대화에서 말로 부탁하면 AI 가 스스로 사진을 찍는다. */
    var voicePhoto: Boolean
        get() = prefs.getBoolean("voicePhoto", true)
        set(value) = prefs.edit().putBoolean("voicePhoto", value).apply()

    /** LIVE 대화에서 AI 가 필요할 때 웹 검색(네이버)을 한다. */
    var webSearch: Boolean
        get() = prefs.getBoolean("webSearch", true)
        set(value) = prefs.edit().putBoolean("webSearch", value).apply()

    /** 통역할 때 안경 대신 폰 마이크를 쓴다. */
    var phoneMic: Boolean
        get() = prefs.getBoolean("phoneMic", false)
        set(value) = prefs.edit().putBoolean("phoneMic", value).apply()

    /** 내가 듣는 언어. */
    var myLanguage: String
        get() = get("myLanguage", if (Lang.code(context) == "zh") "zh-Hans" else Lang.code(context))
        set(value) = set("myLanguage", value)

    /** 상대방이 듣는 언어. */
    var theirLanguage: String
        get() = get("theirLanguage", "en")
        set(value) = set("theirLanguage", value)

    /** LIVE 대화의 사진 간격(초). -1 이면 버튼을 누를 때만, 0 이면 받는 즉시 다음 장. */
    var photoInterval: Int
        get() = prefs.getInt("livePhoto", -1)
        set(value) = prefs.edit().putInt("livePhoto", value).apply()

    companion object {
        /** HTTP 헤더와 URL 에 그대로 넣을 수 있는 글자만 키로 인정한다. */
        fun isKeyText(text: String) = text.isNotEmpty() && text.all { it.code in 33..126 }

        const val SPEAKER_VOICE = "speaker"

        /** Gemini 의 기본 제공 목소리. 앞의 넷은 여성, 뒤의 넷은 남성 음색이다. */
        val voices = listOf("Kore", "Aoede", "Leda", "Zephyr", "Puck", "Charon", "Fenrir", "Orus")

        val languages = listOf(
            "ko" to "한국어", "en" to "English", "zh-Hans" to "简体中文", "zh-Hant" to "繁體中文",
            "ja" to "日本語", "ru" to "Русский", "es" to "Español", "fr" to "Français",
            "de" to "Deutsch", "vi" to "Tiếng Việt", "th" to "ไทย")
    }
}
