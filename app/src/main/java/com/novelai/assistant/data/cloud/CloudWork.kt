package com.novelai.assistant.data.cloud

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.repository.AiConfigRepository
import com.novelai.assistant.di.ApplicationScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface CloudWorkerDependencies {
    fun sync(): CloudSync
    fun vault(): CloudVault
}

class CloudWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val services = EntryPointAccessors.fromApplication(applicationContext, CloudWorkerDependencies::class.java)
        return try {
            services.sync().run()
            if (services.sync().status.value.enabled) {
                services.vault().synchronize()
            }
            services.sync().refreshInventory()
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: CloudResponseException) {
            services.sync().reportFailure(error.message ?: "同步暂未完成")
            if (error.status in 400..499 && error.status != 429) Result.failure() else Result.retry()
        } catch (_: java.io.IOException) {
            services.sync().reportFailure("暂时无法连接云服务")
            Result.retry()
        } catch (error: Exception) {
            services.sync().reportFailure(error.message ?: "同步暂未完成")
            Result.failure()
        }
    }
}

@Singleton
internal class CloudWork @Inject constructor(
    @ApplicationContext private val context: Context,
    private val account: CloudAccount,
    private val database: NovelDatabase,
    private val preferences: DataStore<Preferences>,
    private val config: AiConfigRepository,
    @ApplicationScope private val scope: CoroutineScope
) {
    private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    private var changes: Job? = null

    @OptIn(FlowPreview::class)
    @Synchronized fun schedule() {
        if (account.profile.value == null) return
        if (changes?.isActive != true) {
            changes = scope.launch {
                val roomChanges = database.invalidationTracker.createFlow(
                    "books", "chapters", "bookmarks", "categories", "ai_chat_records", "book_outlines",
                    "outline_discussions", "creation_projects", "creation_messages", "creation_references",
                    emitInitialState = false
                ).map { Unit }
                merge(
                    roomChanges,
                    preferences.data.drop(1).map { Unit },
                    config.providers.drop(1).map { Unit },
                    config.outlineRoute.drop(1).map { Unit },
                    config.continuationRoute.drop(1).map { Unit },
                    config.companionRoute.drop(1).map { Unit },
                    config.embeddingRoute.drop(1).map { Unit },
                    config.ttsRoute.drop(1).map { Unit }
                ).debounce(2_000).collect {
                    if (database.cloudDao().value("enabled") != 0L && account.token != null) enqueue()
                }
            }
        }
        enqueue()
    }

    private fun enqueue() {
        val work = WorkManager.getInstance(context)
        work.enqueueUniqueWork("boluomi-cloud-foreground", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CloudWorker>().setConstraints(connected).build())
        work.enqueueUniquePeriodicWork("boluomi-cloud-periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CloudWorker>(15, TimeUnit.MINUTES).setConstraints(connected).build())
    }

    @Synchronized fun cancel() {
        changes?.cancel()
        changes = null
        val work = WorkManager.getInstance(context)
        work.cancelUniqueWork("boluomi-cloud-foreground")
        work.cancelUniqueWork("boluomi-cloud-periodic")
    }
}
