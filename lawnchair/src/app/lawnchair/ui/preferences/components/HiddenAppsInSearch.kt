package app.lawnchair.ui.preferences.components

import java.util.Locale

object HiddenAppsInSearch {
    const val NEVER = "off"
    const val IF_NAME_TYPED = "if_name_typed"
    const val ALWAYS = "on"

    // Decide visibility before fuzzy matching. A typo or an accent-folded title must
    // never reveal a hidden app when the user requires its exact name.
    fun showHidden(mode: String, title: String, lowerQuery: String): Boolean = when (mode) {
        ALWAYS -> true
        IF_NAME_TYPED -> title.lowercase(Locale.getDefault()) == lowerQuery
        else -> false
    }
}
