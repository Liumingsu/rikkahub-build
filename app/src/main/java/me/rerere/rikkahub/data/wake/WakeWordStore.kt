package me.rerere.rikkahub.data.wake

import android.content.Context

/** 语音唤醒的开关和唤醒词。 */
object WakeWordStore {
    private const val PREFS = "wake_word_prefs"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean("enabled", false)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("enabled", value).apply()
    }

    fun phrase(context: Context): String =
        prefs(context).getString("phrase", "Elowen").orEmpty().ifBlank { "Elowen" }

    fun setPhrase(context: Context, value: String) {
        prefs(context).edit().putString("phrase", value.trim()).apply()
    }
}
