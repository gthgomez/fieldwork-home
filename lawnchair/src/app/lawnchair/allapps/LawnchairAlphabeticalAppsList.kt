package app.lawnchair.allapps

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.lawnchair.data.folder.FolderEntry
import app.lawnchair.data.folder.model.FolderViewModel
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.util.categorizeAppsWithSystemAndGoogle
import app.lawnchair.util.observeOnce
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.AlphabeticalAppsList
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.allapps.PrivateProfileManager
import com.android.launcher3.allapps.WorkProfileManager
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.views.ActivityContext
import com.patrykmichalik.opto.core.onEach
import java.util.function.Predicate

@Suppress("SYNTHETIC_PROPERTY_WITHOUT_JAVA_ORIGIN")
class LawnchairAlphabeticalAppsList<T>(
    private val context: T,
    private val appsStore: AllAppsStore<T>,
    workProfileManager: WorkProfileManager?,
    privateProfileManager: PrivateProfileManager?,
) : AlphabeticalAppsList<T>(context, appsStore, workProfileManager, privateProfileManager),
    OnIDPChangeListener,
    DefaultLifecycleObserver
    where T : Context, T : ActivityContext {

    private val prefs2 = PreferenceManager2.getInstance(context)
    private var hiddenApps = prefs2.hiddenApps.firstCached(prefs2)
    private val prefs = PreferenceManager.getInstance(context)

    private val viewModel by lazy { FolderViewModel(context.applicationContext as Application) }
    private val folderList = mutableListOf<FolderEntry>()
    private val pendingKeyUpdates = mutableSetOf<String>()

    init {
        context.deviceProfile.inv.addOnChangeListener(this)
        context.lifecycle.addObserver(this)
        try {
            prefs2.hiddenApps.onEach(launchIn = context.lifecycleScope) {
                if (hiddenApps != it) {
                    hiddenApps = it
                    onAppsUpdated()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize hidden apps", t)
        }
        if (workProfileManager == null) observeFolders()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        context.deviceProfile.inv.removeOnChangeListener(this)
    }

    private fun observeFolders() {
        viewModel.folders.observeOnce(context) { folders ->
            if (folders != null) {
                folderList.clear()
                folderList.addAll(folders)
                pendingKeyUpdates.clear()
                updateAdapterItems()
            }
        }
    }

    override fun onAppsUpdated() {
        // An unbound work tab has no matcher yet. Its first setup rebuilds with current data.
        if (mItemFilter != null) super.onAppsUpdated()
    }

    override fun updateItemFilter(itemFilter: Predicate<ItemInfo>?) {
        mItemFilter = Predicate { info ->
            require(info is AppInfo) { "`info` must be an instance of `AppInfo`." }
            itemFilter?.test(info) != false && (hiddenApps.isEmpty() || info.toComponentKey().toString() !in hiddenApps)
        }
        onAppsUpdated()
    }

    override fun addAppsWithSections(appList: List<AppInfo?>?, startPosition: Int): Int {
        if (appList.isNullOrEmpty()) return startPosition
        val drawerListDefault = prefs.drawerList.get()
        if (drawerListDefault && folderList.isEmpty()) return super.addAppsWithSections(appList, startPosition)
        var position = startPosition

        // Show app drawer folders only on main profile, to prevent state complexity
        if (isWorkOrPrivateSpace(appList)) return super.addAppsWithSections(appList, position)

        if (!drawerListDefault) {
            val validApps = appList.mapNotNull { it }
            val finalCategorizedApps = categorizeAppsWithSystemAndGoogle(validApps, context)

            finalCategorizedApps.forEach { (category, apps) ->
                if (apps.size == 1) {
                    mAdapterItems.add(AdapterItem.asApp(apps.first()))
                } else {
                    val folderInfo = FolderInfo().apply {
                        title = category
                        apps.forEach { add(it) }
                    }
                    mAdapterItems.add(AdapterItem.asFolder(folderInfo))
                }
                position++
            }
        } else {
            val personal = android.os.Process.myUserHandle()
            val visible = appList.asSequence().filterNotNull().filter { it.user == personal }
                .associateBy { it.toComponentKey() }
            val minFolderSize = if (prefs.hideSingleAppFolders.get()) 2 else 1
            val grouped = if (prefs.folderApps.get()) mutableSetOf<ComponentKey>() else null
            folderList.forEach { folderEntry ->
                val resolvedApps = folderEntry.itemComponentKeys.mapNotNull { keyString ->
                    val componentKey = ComponentKey.fromString(keyString) ?: return@mapNotNull null
                    if (componentKey.user != personal || keyString in hiddenApps) return@mapNotNull null
                    visible[componentKey] ?: findReplacement(componentKey)?.takeIf {
                        appsStore.getApp(componentKey) == null && it.toComponentKey() in visible
                    }?.also { app ->
                        if (pendingKeyUpdates.add("${folderEntry.id}/$keyString")) {
                            viewModel.replaceStaleKey(folderEntry.id, keyString, app.toComponentKey().toString())
                        }
                    }
                }.distinct()

                if (resolvedApps.size >= minFolderSize) {
                    val folderInfo = FolderInfo().apply {
                        id = folderEntry.id
                        title = folderEntry.title
                        resolvedApps.forEach { add(it) }
                    }
                    mAdapterItems.add(AdapterItem.asFolder(folderInfo))
                    position++

                    if (grouped != null) resolvedApps.forEach { grouped.add(it.toComponentKey()) }
                }
            }
            val remainingApps = if (grouped.isNullOrEmpty()) {
                appList
            } else {
                appList.filterNot { it != null && it.toComponentKey() in grouped }
            }
            position = super.addAppsWithSections(remainingApps, position)
        }

        return position
    }

    private fun findReplacement(key: ComponentKey): AppInfo? = appsStore.apps.singleOrNull {
        it.user == key.user && it.componentName?.packageName == key.componentName.packageName
    }

    override fun onIdpChanged(modelPropertiesChanged: Boolean) {
        onAppsUpdated()
    }
}
