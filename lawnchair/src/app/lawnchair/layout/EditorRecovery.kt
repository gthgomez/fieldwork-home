package app.lawnchair.layout

import android.content.SharedPreferences

/**
 * Active only for the editor's UI thread. A healthy preview never writes a startup
 * marker. Preserve Android's normal uncaught-exception handling and Home's startup.
 */
internal class EditorRecovery(
    private val preferences: SharedPreferences,
    private val enabledKey: String,
) : Thread.UncaughtExceptionHandler {
    private val thread = Thread.currentThread()
    private val previous = checkNotNull(thread.uncaughtExceptionHandler)

    fun install() {
        thread.uncaughtExceptionHandler = this
    }

    fun detach() {
        if (thread.uncaughtExceptionHandler === this) thread.uncaughtExceptionHandler = previous
    }

    override fun uncaughtException(t: Thread, error: Throwable) {
        try {
            if (generateSequence(error) { it.cause }.take(8).any { cause ->
                    cause.stackTrace.any { it.className.startsWith("app.lawnchair.layout.") }
                }
            ) {
                val key = "layout_editor_last_failure"
                val now = System.currentTimeMillis()
                val last = preferences.getLong(key, 0L)
                val editor = preferences.edit().putLong(key, now)
                if (now - last in 0..600000L) editor.putBoolean(enabledKey, false)
                editor.commit()
            }
        } finally {
            previous.uncaughtException(t, error)
        }
    }
}
