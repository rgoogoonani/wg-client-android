package io.github.rgoogoonani.wgclient.work

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.rgoogoonani.wgclient.BuildConfig
import io.github.rgoogoonani.wgclient.graph
import io.github.rgoogoonani.wgclient.util.AppLanguage
import io.github.rgoogoonani.wgclient.vpn.Notifications
import io.github.rgoogoonani.wgclient.vpn.VpnStatus
import java.util.concurrent.TimeUnit

object Jobs {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.enqueueUniquePeriodicWork(
            "shared-data", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SharedDataWorker>(1, TimeUnit.DAYS).setConstraints(online).build()
        )
        wm.enqueueUniquePeriodicWork(
            "subscriptions", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SubscriptionWorker>(6, TimeUnit.HOURS).setConstraints(online).build()
        )
        if (BuildConfig.UPDATES) wm.enqueueUniquePeriodicWork(
            "updates", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS).setConstraints(online)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES).build()
        )
    }

    fun refreshSubscriptionsNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "subscriptions-now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<SubscriptionWorker>().setConstraints(online).build()
        )
    }
}

/** Updates game-servers.json and iran-ips.txt from the wg-client repository. */
class SharedDataWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (!g.settings.current().autoUpdateData) return Result.success()
        if (gaming(g)) return Result.retry()
        return if (g.sharedData.refresh()) Result.success() else Result.retry()
    }
}

/** Re-downloads every subscription and replaces its configs. */
class SubscriptionWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (gaming(g)) return Result.retry()
        var failed = false
        for (s in g.configs.listSubscriptions()) {
            runCatching { g.importer.fetchSubscription(s.url) }
                .onSuccess { report ->
                    if (report.imported.isNotEmpty()) {
                        g.configs.replaceSubscriptionConfigs(s.id, report.imported)
                        g.configs.markSubscription(s.id, null)
                        g.log.add("subscription", "${s.name}: ${report.imported.size} configs")
                    } else {
                        g.configs.markSubscription(s.id, "empty")
                    }
                }
                .onFailure {
                    failed = true
                    g.configs.markSubscription(s.id, it.message ?: "error")
                }
        }
        return if (failed) Result.retry() else Result.success()
    }
}

/** Looks for a newer version of the app and tells about it once. */
class UpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        if (!g.settings.current().autoUpdateCheck) return Result.success()
        if (g.updater.due()) {
            if (gaming(g)) return Result.retry()
            if (!g.updater.check()) return Result.retry()
        }
        // Whoever has the app open sees it on the home page.
        val open = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val new = g.updater.status.value.available
        if (new != null && !open && g.updater.shouldNotify()) {
            Notifications.update(AppLanguage.wrap(applicationContext), new.version.toString())
        }
        return Result.success()
    }
}

/** Gaming mode pauses background downloads so nothing competes with the match. */
fun gaming(g: io.github.rgoogoonani.wgclient.AppGraph): Boolean =
    (g.vpn.status.value as? VpnStatus.Connected)?.mode == io.github.rgoogoonani.wgclient.data.UsageMode.GAMING
