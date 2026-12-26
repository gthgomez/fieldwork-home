package app.lawnchair.layout.core

import android.content.Context
import app.lawnchair.util.categorizeAppsWithSystemAndGoogle
import com.android.launcher3.model.data.AppInfo
import java.io.File
import java.security.MessageDigest

private val expected = listOf(
    Triple("EDUCATION","Classroom","School"),
    Triple("BUSINESS","Office","Work"),
    Triple("PRODUCTIVITY","Planner","Work"),
    Triple("EDUCATION","Learning","School"),
    Triple("TOOLS","Code","Development"),
    Triple("BOOKS_AND_REFERENCE","Reader","School"),
    Triple("PRODUCTIVITY","Notes","School"),
    Triple("TOOLS","Terminal","Development"),
    Triple("COMMUNICATION","Slack","Work"),
    Triple("BUSINESS","Company","Work"),
)

fun main() {
    val pots = File("lawnchair/assets/flowerpot").listFiles()!!.sortedBy { it.name }.associate {
        it.name to it.readLines().filter { line -> line.firstOrNull()?.isLetter() == true && !line.startsWith("com.google.") }
    }
    val context = Context()
    for (size in listOf(12, 200, 500)) {
        val targets = linkedMapOf<String,String>()
        val input = List(size) { i ->
            val (category, title, expectedName) = expected[i % expected.size]
            val packages = pots.getValue(category)
            val pkg = when(i) {
                0 -> "com.microsoft.teams"
                1, 2 -> "local.duplicate"
                3 -> "com.google.android.classroom"
                4 -> "local.rare"
                else -> packages[(i / 10 * 2 + (i % 10) / 5) % packages.size]
            }
            val key = "$pkg/F$i#0"
            targets[key] = if (i == 0) "Pinned" else expectedName
            Entry(key, if (i == 0) "Teams" else "$title $i", pots.filterValues { pkg in it }.keys.map {
                it.lowercase().split('_').joinToString(" ") { part -> part.replaceFirstChar(Char::uppercase) }
            } + if (pkg.startsWith("com.google.")) listOf("Google") else emptyList())
        }
        val lock = input.first().key
        val excluded = setOf("local.duplicate/F1#10", "private/CANARY#11", "hidden/CANARY#0")
        val digest = MessageDigest.getInstance("SHA-256").digest("$input$targets$excluded".toByteArray()).joinToString("") { "%02x".format(it) }
        println("fixture $size sha256=$digest excluded=3 locked=1")
        val previous = mapOf(lock to "Pinned")
        val userRules = input.filterIndexed { i, _ -> i % 10 == 6 }.associate { it.key to Rule("School") }
        val base = Snapshot(Catalog(input), Drawer(listOf(Group(1,"Pinned",0,1)),listOf(Member(1,1,lock,0,1)),userRules),0,2,2)
        val draft = Organizer.refine(Draft(), "Separate academics, business and coding, keep the dock, leave Teams where it is", input)
        val plan = Organizer.plan(base, draft, 1)
        check(plan.ready)
        val typed = input.map { AppInfo(it.key.substringBefore('/'),it.key) }
        val caddy = categorizeAppsWithSystemAndGoogle(typed, context)
        val caddyPurposes = mapOf("Education" to "School", "Business" to "Work", "Productivity" to "Work")
        val caddyResult = caddy.flatMap { (name, items) ->
            items.map { it.component to (if (items.size == 1 || name == "Other") "" else caddyPurposes[name] ?: name) }
        }.toMap()
        fun score(arm: String, result: Map<String,String>) {
            val wrong = targets.count { (k,v) -> !result[k].isNullOrEmpty() && result[k] != v }
            val correct = targets.count { (k,v) -> result[k] == v }
            val skipped = size - wrong - correct
            val protected = if (result[lock] == previous[lock]) 0 else 1
            val edits = 100.0 * (wrong + skipped) / size
            check(excluded.none { it in result })
            println("$arm correct=$correct wrong=$wrong unassigned=$skipped protected=$protected recall=${"%.3f".format(correct.toDouble()/size)} corrections/100=${"%.1f".format(edits)}")
        }
        fun result(p: Plan) = p.after.members.associate { it.key!! to p.after.byId.getValue(it.parent).title }.also { check(it.size == p.after.members.size) }
        score("manual-start", previous)
        score("manual-target", targets)
        score("Caddy", caddyResult)
        score("rules", result(plan))
        val selected = plan.questions.keys.take(8).toSet()
        if (selected.isNotEmpty()) {
            val exchange = Exchange.open(plan, selected, 0)
            val refs = Regex(""""ref":"([a-f0-9]+)"""").findAll(exchange.export()).map { it.groupValues[1] }.toList()
            val answers = selected.sorted().zip(refs).mapNotNull { (key,ref) ->
                val label = base.catalog.byKey.getValue(key).label
                val answer = when (label.substringBefore(' ')) { "Reader" -> "School"; "Terminal" -> "Development"; else -> null }
                answer?.let { """["$ref","$it"]""" }
            }
            val json = """{"v":1,"scope":"drawer","session":"${exchange.session}","revision":"${exchange.revision}","complete":true,"add":[${answers.joinToString()}]}"""
            val replay = exchange.accept(json,true,plan,1,"scripted")
            score("rules+scripted", result(Organizer.plan(base,replay,1)))
        }
        println("live AI skipped: requires a compatible device; manual target is an oracle, no measured participant")
    }
}
