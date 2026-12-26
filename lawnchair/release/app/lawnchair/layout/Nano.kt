package app.lawnchair.layout

import android.content.Context
import app.lawnchair.layout.core.Draft
import app.lawnchair.layout.core.Exchange
import app.lawnchair.layout.core.Plan

/** Private evaluation only. The release graph does not ship ML Kit. */
object Nano {
    @Suppress("UNUSED_PARAMETER")
    suspend fun suggest(context: Context, ticket: Exchange, plan: Plan, beforeUse: suspend () -> Unit): Draft = error("No model configured")
}
