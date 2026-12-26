package app.lawnchair.layout

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.lawnchair.LawnchairLauncher
import app.lawnchair.layout.core.Recipe
import app.lawnchair.preferences2.PreferenceManager2
import com.android.launcher3.InvariantDeviceProfile
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Look(val accent: String?, val background: String?, val size: Float?) {
    fun styled(recipe: Recipe) = Look(
        "custom|#ff${recipe.accent}",
        if (recipe.black) "custom|#ff000000" else background,
        recipe.labelPercent / 100f,
    )

    fun describe() = listOf(
        "Accent ${accent ?: "default"}",
        "Drawer ${background ?: "default"}",
        "Home label scale ${size?.let { "${(it * 100).toInt()}%" } ?: "default"}",
    ).joinToString("\n")
}

@Serializable
private data class StyleHistory(val from: Look, val to: Look, val undone: Boolean = false)

/** A single DataStore edit owns the tokens and inverse. Never combined with workspace or Room writes. */
class Appearance(context: Context) {
    private val app = context.applicationContext
    private val manager by lazy { PreferenceManager2.getInstance(app) }
    private val prefs get() = manager.preferencesDataStore
    private val accent = stringPreferencesKey("accent_color")
    private val background = stringPreferencesKey("app_drawer_bg_color")
    private val labels = floatPreferencesKey("home_icon_label_size_factor")
    private val history = stringPreferencesKey("layout_style_inverse_v1")

    private fun read(data: Preferences) = Look(data[accent], data[background], data[labels])
    suspend fun current() = read(prefs.data.first())

    suspend fun change(base: Look, recipe: Recipe? = null, undo: Boolean = false) {
        val result = prefs.edit { data ->
            check(read(data) == base) { "Style changed. Refresh your review." }
            val record = if (recipe != null) {
                StyleHistory(base, base.styled(recipe))
            } else {
                val prior = Json.decodeFromString<StyleHistory>(data[history] ?: error("No style history"))
                check(prior.undone != undo && base == if (undo) prior.to else prior.from) { "No matching style history." }
                prior.copy(undone = undo)
            }
            val next = if (record.undone) record.from else record.to
            fun <T> set(key: Preferences.Key<T>, value: T?) {
                if (value == null) data.remove(key) else data[key] = value
            }
            set(accent, next.accent)
            set(background, next.background)
            set(labels, next.size)
            data[history] = Json.encodeToString(record)
        }
        check(current() == read(result))
        manager.withFreshCache {
            InvariantDeviceProfile.INSTANCE.get(app).onPreferencesChanged(app)
            LawnchairLauncher.instance?.recreateIfNotScheduled()
        }
    }
}
