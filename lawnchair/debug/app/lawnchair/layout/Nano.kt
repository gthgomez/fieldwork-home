package app.lawnchair.layout

import android.content.Context
import app.lawnchair.layout.core.Draft
import app.lawnchair.layout.core.Exchange
import app.lawnchair.layout.core.Plan
import com.google.mlkit.common.MlKit
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Foreground only. No downloads, retries, streaming, tool calls or remote fallback. */
object Nano {
    private var initialized = false

    @Synchronized
    private fun prepare(context: Context) {
        if (!initialized) {
            MlKit.initialize(context.applicationContext)
            initialized = true
        }
    }

    suspend fun suggest(context: Context, ticket: Exchange, plan: Plan, beforeUse: suspend () -> Unit): Draft = withContext(Dispatchers.Default) {
        prepare(context)
        val model = Generation.getClient()
        try {
            withTimeout(45000) {
                check(model.checkStatus() == FeatureStatus.AVAILABLE) { "Model unavailable" }
                beforeUse()
                val request = generateContentRequest(TextPart(ticket.prompt())) { maxOutputTokens = 512 }
                check(model.countTokens(request).totalTokens + 512 <= model.getTokenLimit())
                beforeUse()
                val candidate = model.generateContent(request).candidates.single()
                ensureActive()
                check(candidate.functionCalls.isNullOrEmpty())
                ticket.accept(
                    candidate.text.orEmpty(),
                    candidate.finishReason == Candidate.FinishReason.STOP,
                    plan,
                    android.os.SystemClock.elapsedRealtime(),
                    "Gemini Nano",
                )
            }
        } finally {
            model.close()
        }
    }
}
