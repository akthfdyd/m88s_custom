package com.evey.m88s

import androidx.annotation.StringRes

/** 버튼에 지정할 수 있는 동작. 모두 화면이 꺼진 상태에서도 실행되는 것만 둔다. ai 는 Gemini 키가 있어야 보인다. */
enum class Action(
    @StringRes val label: Int,
    /** 켜져 있으면 끄고, 꺼져 있으면 켜는 AI 모드. */
    val mode: AiMode? = null,
    val ai: Boolean = false,
) {
    NONE(R.string.action_none),
    ANNOUNCE(R.string.action_announce),
    PHOTO(R.string.action_photo),
    RECORD(R.string.action_record),
    VIDEO(R.string.action_video),
    RING(R.string.action_ring),
    VISION(R.string.vision_toggle, AiMode.VISION, ai = true),
    LIVE(R.string.live_toggle, AiMode.LIVE, ai = true),
    LIVE_PHOTO(R.string.live_photo, ai = true),
    TRANSLATE(R.string.translate_toggle, AiMode.TRANSLATE, ai = true),
    INTERPRET(R.string.interpret_toggle, AiMode.INTERPRET, ai = true),
    DUPLEX(R.string.duplex_toggle, AiMode.DUPLEX, ai = true),
    MEMO(R.string.memo_toggle, AiMode.MEMO, ai = true),
    AI_STOP(R.string.ai_stop_all, ai = true),
}

enum class Button(@StringRes val title: Int, @StringRes val note: Int, val default: Action) {
    REAR(R.string.rear_title, R.string.rear_note, Action.ANNOUNCE),
    EYE(R.string.eye_title, R.string.eye_note, Action.NONE),
    TOUCH(R.string.touch_title, R.string.touch_note, Action.NONE);

    /** 눈쪽 버튼은 안경이 이미 사진을 찍으므로 촬영을 고를 수 없다. */
    fun actions(hasKey: Boolean): List<Action> =
        Action.entries.filter { (hasKey || !it.ai) && !(this == EYE && (it == Action.PHOTO || it == Action.LIVE_PHOTO)) }

    /**
     * 수동 사진 방식의 LIVE 대화 중에는, 대화를 끄는 버튼이 아니면 누를 때 사진을 보낸다.
     * 눈쪽 버튼은 안경이 따로 사진을 저장하므로 원래 동작을 둔다.
     */
    fun sendsLivePhoto(assigned: Action) = this != EYE && assigned != Action.LIVE && assigned != Action.AI_STOP

    /** 저장된 이름에 해당하는 동작. 예전의 시작/종료 분리 이름(…_START, …_STOP)은 전환 동작으로 읽는다. */
    fun assigned(saved: String?, hasKey: Boolean): Action {
        val actions = actions(hasKey)
        return actions.firstOrNull { it.name == saved }
            ?: actions.firstOrNull { it.name == saved?.removeSuffix("_START")?.removeSuffix("_STOP") }
            ?: default
    }
}
