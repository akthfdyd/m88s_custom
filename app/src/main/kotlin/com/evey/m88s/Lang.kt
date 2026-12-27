package com.evey.m88s

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** 앱 표시 언어. 시스템 언어와 무관하게 앱 설정을 따른다(액티비티와 서비스 공통). */
object Lang {
    val supported = listOf("ko" to "한국어", "en" to "English", "zh" to "中文", "ja" to "日本語", "ru" to "Русский")

    /** 저장된 언어. 없으면 시스템 언어, 지원하지 않으면 영어. */
    fun code(context: Context): String {
        val saved = context.getSharedPreferences(GlassesService.PREFS, Context.MODE_PRIVATE)
            .getString(GlassesService.LANG, null)
        val system = Locale.getDefault().language
        return saved ?: if (supported.any { it.first == system }) system else "en"
    }

    /** 이 언어로 리소스를 읽는 컨텍스트. */
    fun wrap(base: Context, code: String = code(base)): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale(code))
        return base.createConfigurationContext(config)
    }
}
