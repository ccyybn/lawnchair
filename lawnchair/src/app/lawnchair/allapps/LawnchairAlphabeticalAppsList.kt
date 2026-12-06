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
import app.lawnchair.util.categorizeAppsWithSystemAndGoogle
import app.lawnchair.util.observeOnce
import com.android.launcher3.InvariantDeviceProfile.OnIDPChangeListener
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import com.android.launcher3.allapps.AllAppsStore
import com.android.launcher3.allapps.AlphabeticalAppsList
import com.android.launcher3.allapps.AppInfoComparator
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem
import com.android.launcher3.allapps.PrivateProfileManager
import com.android.launcher3.allapps.WorkProfileManager
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.FolderInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.PrivateSpaceInstallAppButtonInfo
import com.android.launcher3.statemanager.StateManager
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.views.ActivityContext
import com.patrykmichalik.opto.core.onEach
import java.util.IdentityHashMap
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

    private var hiddenApps: Set<String> = setOf()
    private val prefs2 = PreferenceManager2.getInstance(context)
    private val prefs = PreferenceManager.getInstance(context)
    private val appNameComparator = AppInfoComparator(context)

    private val viewModel = FolderViewModel(context.applicationContext as Application)
    private val folderList = mutableListOf<FolderEntry>()
    private val filteredList = mutableListOf<AppInfo>()

    private val launcher = runCatching { Launcher.getLauncher(context) }.getOrNull()
    private var launchCountsDirty = false
    private var launchCountsSnapshot: Map<String, Int>? = null

    private val launchCountsStateListener = object : StateManager.StateListener<LauncherState> {
        override fun onStateTransitionComplete(finalState: LauncherState) {
            // Re-sort once the drawer is fully closed, so the new order is never seen changing.
            if (!isAppDrawerVisible()) {
                applyPendingLaunchCounts()
            }
        }
    }

    init {
        context.deviceProfile.inv.addOnChangeListener(this)
        context.lifecycle.addObserver(this)
        launcher?.stateManager?.addStateListener(launchCountsStateListener)
        try {
            prefs2.hiddenApps.onEach(launchIn = context.lifecycleScope) {
                hiddenApps = it
                onAppsUpdated()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize hidden apps", t)
        }
        try {
            prefs2.appLaunchCounts.onEach(launchIn = context.lifecycleScope) {
                if (isAppDrawerVisible()) {
                    launchCountsDirty = true
                } else {
                    onAppsUpdated()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize app launch counts", t)
        }
        observeFolders()
    }

    override fun onStop(owner: LifecycleOwner) {
        // The launcher is no longer visible, so applying a deferred re-sort is safe.
        applyPendingLaunchCounts()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        context.deviceProfile.inv.removeOnChangeListener(this)
        launcher?.stateManager?.removeStateListener(launchCountsStateListener)
    }

    /**
     * Applies a re-sort that was deferred while the app drawer was visible, so apps never reorder
     * in front of the user while they are looking at the list.
     */
    private fun applyPendingLaunchCounts() {
        if (!launchCountsDirty) return
        launchCountsDirty = false
        // Called from safe points (onStop / drawer fully closed): refresh the snapshot even if the
        // all-apps state has not flipped yet, so the new order is ready for the next drawer open.
        launchCountsSnapshot = AppLaunchCounts.getCounts(context)
        onAppsUpdated()
    }

    /**
     * Whether the app drawer is visible or animating. While it is, the drawer order must not change
     * in front of the user, so all list rebuilds use a frozen count snapshot.
     */
    private fun isAppDrawerVisible(): Boolean {
        val launcher = launcher ?: return false
        return launcher.isInState(LauncherState.ALL_APPS) ||
            launcher.allAppsController.progress < 1f
    }

    /**
     * Returns the counts used to order the drawer. While the drawer is visible the snapshot is
     * frozen so unrelated list updates (predictions, package events) cannot reorder icons in front
     * of the user; it is refreshed whenever the drawer is not visible.
     */
    private fun getLaunchCountsForSort(): Map<String, Int> {
        if (!isAppDrawerVisible()) {
            launchCountsSnapshot = AppLaunchCounts.getCounts(context)
        }
        return launchCountsSnapshot
            ?: AppLaunchCounts.getCounts(context).also { launchCountsSnapshot = it }
    }

    private fun observeFolders() {
        viewModel.folders.observeOnce(context) { folders ->
            if (folders != null) {
                folderList.clear()
                folderList.addAll(folders)
                updateAdapterItems()
            }
        }
    }

    override fun updateItemFilter(itemFilter: Predicate<ItemInfo>?) {
        mItemFilter = Predicate { info ->
            require(info is AppInfo) { "`info` must be an instance of `AppInfo`." }
            val componentKey = info.toComponentKey().toString()
            (itemFilter?.test(info) != false) && !hiddenApps.contains(componentKey)
        }
        onAppsUpdated()
    }

    override fun addAppsWithSections(appList: List<AppInfo?>?, startPosition: Int): Int {
        if (appList.isNullOrEmpty()) return startPosition
        val sortedApps = sortAppsByLaunchCount(appList.filterNotNull())
        val drawerListDefault = prefs.drawerList.get()
        filteredList.clear()
        var position = startPosition

        // Show app drawer folders only on main profile, to prevent state complexity
        if (isWorkOrPrivateSpace(sortedApps)) {
            return super.addAppsWithSections(sortedApps, position)
        }

        if (!drawerListDefault) {
            val finalCategorizedApps = categorizeAppsWithSystemAndGoogle(sortedApps, context)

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
            folderList.forEach { folderEntry ->
                val resolvedApps = folderEntry.itemComponentKeys.mapNotNull { keyString ->
                    val componentKey = ComponentKey.fromString(keyString) ?: return@mapNotNull null
                    appsStore.getApp(componentKey) as? AppInfo
                }

                val minFolderSize = if (prefs.hideSingleAppFolders.get()) 2 else 1
                if (resolvedApps.size >= minFolderSize) {
                    val folderInfo = FolderInfo().apply {
                        id = folderEntry.id
                        title = folderEntry.title
                        resolvedApps.forEach { add(it) }
                    }
                    mAdapterItems.add(AdapterItem.asFolder(folderInfo))
                    position++

                    if (prefs.folderApps.get()) {
                        filteredList.addAll(resolvedApps)
                    }
                }
            }
            val remainingApps =
                sortedApps.filterNot { app -> filteredList.contains(app) && prefs.folderApps.get() }
            position = super.addAppsWithSections(remainingApps, position)
        }

        return position
    }

    /**
     * Orders apps by how often they have been launched from the launcher. Apps with the same
     * number of launches keep the alphabetical order, and fixed items such as the private space
     * "Add" button stay at the front.
     */
    private fun sortAppsByLaunchCount(appList: List<AppInfo>): List<AppInfo> {
        val launchCounts = getLaunchCountsForSort()
        if (launchCounts.isEmpty()) return appList

        val countsByApp = IdentityHashMap<AppInfo, Int>(appList.size)
        appList.forEach { app ->
            val componentName = app.componentName
            countsByApp[app] = if (componentName == null) {
                0
            } else {
                launchCounts[ComponentKey(componentName, app.user).toString()] ?: 0
            }
        }

        return appList.sortedWith(
            Comparator<AppInfo> { first, second ->
                val firstIsFixed = first.isFixedDrawerItem()
                val secondIsFixed = second.isFixedDrawerItem()
                when {
                    firstIsFixed != secondIsFixed -> if (firstIsFixed) -1 else 1

                    firstIsFixed -> 0

                    else -> {
                        val countDiff = countsByApp.getValue(second) - countsByApp.getValue(first)
                        if (countDiff != 0) countDiff else appNameComparator.compare(first, second)
                    }
                }
            },
        )
    }

    /**
     * Whether this item has a fixed position in the drawer and must not take part in the usage
     * based sorting. This covers the private space "Add" entry.
     */
    private fun AppInfo.isFixedDrawerItem(): Boolean = this is PrivateSpaceInstallAppButtonInfo || targetPackage == PRIVATE_SPACE_PACKAGE

    override fun onIdpChanged(modelPropertiesChanged: Boolean) {
        onAppsUpdated()
    }
}
