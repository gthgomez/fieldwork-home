package android.content

import java.io.File

class Context {
    val assets = Assets()
    val resources = Resources()
    val packageName = "test.control"
    val packageManager = PM()
    fun getString(id: Int): String = error("no translations")
}
class Resources {
    fun getIdentifier(name: String, type: String, packageName: String) = 0
}
class Assets {
    fun list(path: String) = File("lawnchair/assets/$path").list()?.sortedArray()
    fun open(path: String) = File("lawnchair/assets/$path").inputStream()
}
class PM {
    fun queryIntentActivities(intent: Intent, flags: Int) = emptyList<ResolveInfo>()
}
class ResolveInfo(val activityInfo: Activity?)
class Activity(val packageName: String)
class Intent(action: String) {
    fun addCategory(category: String) = this
    companion object { const val ACTION_MAIN = "android.intent.action.MAIN" }
}
