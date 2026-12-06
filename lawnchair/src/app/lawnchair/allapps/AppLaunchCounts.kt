package app.lawnchair.allapps

import android.content.ComponentName
import android.content.Context
import android.os.UserHandle
import app.lawnchair.predictions.LawnchairPredictionManager
import app.lawnchair.predictions.PredictionAppKey
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.ItemInfoWithIcon
import com.android.launcher3.model.data.PrivateSpaceInstallAppButtonInfo
import com.android.launcher3.pm.UserCache
import com.android.launcher3.util.ComponentKey
import com.android.launcher3.util.Executors
import com.patrykmichalik.opto.core.setBlocking

/**
 * Keeps track of how often each app has been launched from the launcher, so the app drawer can
 * order apps by usage.
 *
 * Counts are keyed by [ComponentKey.toString] and persisted in
 * [PreferenceManager2.appLaunchCounts]. The in-memory map is updated synchronously so the drawer
 * can be reordered right away, while writing to disk happens on a background thread.
 */
object AppLaunchCounts {

    private val lock = Any()
    private var counts: MutableMap<String, Int>? = null

    /** Records a launch of [item], if it is an app icon. */
    @JvmStatic
    fun record(context: Context, item: ItemInfo) {
        if (item !is ItemInfoWithIcon || item is PrivateSpaceInstallAppButtonInfo) return
        val componentName = item.targetComponent ?: return
        val key = ComponentKey(componentName, item.user).toString()
        val prefs = PreferenceManager2.getInstance(context)

        synchronized(lock) {
            val counters = getOrLoad(context, prefs)
            counters[key] = (counters[key] ?: 0) + 1
            val snapshot = counters.toMap()
            // Persist off the main thread; the in-memory map is already up to date.
            Executors.DATA_HELPER_EXECUTOR.execute {
                prefs.appLaunchCounts.setBlocking(snapshot)
            }
        }
    }

    /**
     * Drops the launch counts recorded for [packageName] on [user], so uninstalled apps don't keep
     * their usage history in the persisted counters forever.
     */
    @JvmStatic
    fun remove(context: Context, packageName: String, user: UserHandle) {
        val prefs = PreferenceManager2.getInstance(context)
        synchronized(lock) {
            val counters = getOrLoad(context, prefs)
            val removed = counters.keys.removeAll { key ->
                val componentKey = ComponentKey.fromString(key)
                componentKey != null &&
                    componentKey.user == user &&
                    componentKey.componentName.packageName == packageName
            }
            if (!removed) return
            val snapshot = counters.toMap()
            // Persist off the main thread; the in-memory map is already up to date.
            Executors.DATA_HELPER_EXECUTOR.execute {
                prefs.appLaunchCounts.setBlocking(snapshot)
            }
        }
    }

    /** Returns a snapshot of the launch counts, keyed by [ComponentKey.toString]. */
    @JvmStatic
    fun getCounts(context: Context): Map<String, Int> {
        val prefs = PreferenceManager2.getInstance(context)
        synchronized(lock) {
            return getOrLoad(context, prefs).toMap()
        }
    }

    private fun getOrLoad(context: Context, prefs: PreferenceManager2): MutableMap<String, Int> {
        counts?.let { return it }
        val stored = prefs.appLaunchCounts.firstCached()
        val loaded = if (stored.isEmpty()) getPredictionSeedCounts(context) else stored
        return loaded.toMutableMap().also { counts = it }
    }

    /**
     * Seeds the counters from the launch history kept for the predictions, so apps that were
     * frequently used before this counter existed are ranked correctly from the start.
     */
    private fun getPredictionSeedCounts(context: Context): Map<String, Int> {
        val manager = LawnchairPredictionManager.getInstance(context)
        val userCache = UserCache.INSTANCE.get(context)
        val seed = HashMap<String, Int>()
        (manager.hotseatStore.getEntries() + manager.allAppsStore.getEntries()).forEach { key ->
            val target = PredictionAppKey.parse(key) ?: return@forEach
            val user = target.userToken.toLongOrNull()
                ?.let(userCache::getUserForSerialNumber)
                ?: return@forEach
            val componentKey = ComponentKey(
                ComponentName(target.packageName, target.className),
                user,
            ).toString()
            seed[componentKey] = (seed[componentKey] ?: 0) + 1
        }
        return seed
    }
}
