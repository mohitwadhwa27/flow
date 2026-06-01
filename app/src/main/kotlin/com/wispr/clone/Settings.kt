package com.wispr.clone

import android.content.Context
import android.content.SharedPreferences

object Settings {
    private const val PREFS = "wispr_prefs"
    private const val KEY_LANG = "lang"

    /** Whisper language codes. "auto" is mapped to nullptr in JNI for auto-detect. */
    enum class Lang(val code: String, val label: String) {
        EN("en", "EN"),
        HI("hi", "हि"),
        AUTO("auto", "AUTO");

        fun next(): Lang = values()[(ordinal + 1) % values().size]
    }

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getLang(ctx: Context): Lang {
        val code = prefs(ctx).getString(KEY_LANG, Lang.EN.code) ?: Lang.EN.code
        return Lang.values().firstOrNull { it.code == code } ?: Lang.EN
    }

    fun setLang(ctx: Context, lang: Lang) {
        prefs(ctx).edit().putString(KEY_LANG, lang.code).apply()
    }
}
