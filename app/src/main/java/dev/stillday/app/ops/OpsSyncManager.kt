package dev.stillday.app.ops

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.stillday.app.data.PlannerRepository
import kotlinx.coroutines.*
import java.io.File

/**
 * Ops on the phone: the connected account and the [OpsSync] engine for the app's lifetime. The sheet is checked every
 * 30 s while Stillday is on screen and whenever it comes back; in the background checks pause (Android limits
 * background networking), while an edit made in the app is still written to the sheet.
 */
class OpsSyncManager(context: Context, private val repository: PlannerRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
    private val store = OpsAccountStore(context)
    private val tokens = AndroidOpsTokens(context, store)
    @Volatile private var visible = false
    private var started = false
    val sync = OpsSync(repository, tokens, SheetsApi(tokens), OpsBaseStore(File(context.noBackupFilesDir, "ops-sync-base")), scope,
        interval = { if (visible) VISIBLE_INTERVAL else null })
    val account: String? get() = store.account

    /** Call once from the main thread (Application.onCreate). */
    fun start() {
        if (started) return
        started = true
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { visible = true; sync.refresh() }
            override fun onStop(owner: LifecycleOwner) { visible = false }
        })
        scope.launch {
            runCatching { repository.initialize() }
            sync.start()
        }
    }

    /** After consent for [account] was granted on the Ops settings screen. */
    fun connect(account: String) {
        store.save(account)
        sync.accountChanged()
    }

    /** Stops syncing. The spreadsheets and the rows already in Stillday stay as they are. */
    suspend fun disconnect() {
        val previous = store.account
        store.save(null)
        withTimeoutOrNull(5_000) { runCatching { tokens.forgetCachedToken(previous) } }
        sync.accountChanged()
    }

    private companion object { const val VISIBLE_INTERVAL = 30_000L }
}
