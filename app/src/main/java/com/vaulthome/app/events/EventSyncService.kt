package com.vaulthome.app.events

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vaulthome.app.MainActivity
import com.vaulthome.app.R
import com.vaulthome.app.VaultHomeApp
import com.vaulthome.events.AgentState
import com.vaulthome.events.Disk
import com.vaulthome.events.SharedEndpoints
import com.vaulthome.events.EngineOptions
import com.vaulthome.events.EngineStatus
import com.vaulthome.events.LinkMode
import com.vaulthome.events.SyncCore
import com.vaulthome.events.SyncEngine
import com.vaulthome.events.ZenohLink
import com.vaulthome.events.sha256Hex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** Result of deleting one or more vault notes via [EventSyncService.deleteNotes]. */
data class NoteDeleteOutcome(
    val deleted: List<String> = emptyList(),
    val failed: Map<String, String> = emptyMap(),
    /** True when deletes went through the live [SyncEngine] (tombstones recorded & published via vault-events). */
    val syncedViaEvents: Boolean = false,
    val publishedEvents: Int = 0,
)

/** Service state for Settings: engine status plus why it is not running. */
data class EventSyncState(
    val running: Boolean = false,
    val status: EngineStatus = EngineStatus(),
    val error: String? = null,
    val endpoint: String? = null,
    /** How many of [EngineStatus.connect] came from the vault endpoints.json, not Settings. */
    val fromVault: Int = 0,
)

/**
 * Foreground service that keeps one Zenoh session (client, peer or router) and a [SyncEngine]
 * applying note events (vault/notes/ wildcard) to VaultHome's SAF vault tree and publishing local changes found
 * by polling it. Type specialUse on Android 14+ (no 6-hour dataSync limit), dataSync before that.
 */
class EventSyncService : Service() {
    private var engine: SyncEngine? = null
    private var running: EventSyncSettings? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotified: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            graph().eventSync.update(graph().eventSync.state.value.copy(enabled = false))
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        val settings = graph().eventSync.state.value
        startInForeground("Starting…")
        if (intent?.action == ACTION_SYNC_NOW && engine != null && running == settings) {
            engine?.catchUpNow()
            return START_STICKY
        }
        if (engine != null && running == settings) return START_STICKY
        stopEngine()
        val problem = when {
            !settings.enabled -> "Event sync is off"
            else -> settings.problem() ?: vaultProblem()
        }
        if (problem != null) {
            mutable.value = EventSyncState(running = false, error = problem)
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startEngine(settings)
        } catch (e: Throwable) {
            Log.w(TAG, "cannot start event sync", e)
            mutable.value = EventSyncState(running = false, error = "Cannot start: ${e.message ?: e.javaClass.simpleName}")
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun graph() = (application as VaultHomeApp).graph

    private fun vaultProblem(): String? {
        val tree = graph().store.treeUri() ?: return "Grant the vault folder first"
        val perm = contentResolver.persistedUriPermissions.firstOrNull { it.uri == tree }
            ?: return "Vault grant is missing; pick the vault again"
        if (!perm.isWritePermission) return "Event sync writes notes: grant write access to the vault (Settings → Event sync)"
        return null
    }

    private fun startEngine(settings: EventSyncSettings) {
        val g = graph()
        val tree = g.store.treeUri()!!
        val fs = SafVaultTree(this, tree)
        // One state file per (device, vault): renaming the device or switching vault starts fresh.
        val stateFile = File(filesDir, "vault-events/state-${sha256Hex("${settings.device}\n$tree".toByteArray()).take(16)}.json")
        val state = AgentState.loadOrNew(stateFile, settings.device, tree.toString())
        val core = SyncCore(fs, settings.device, state, stateFile)
        runCatching { io.zenoh.Zenoh.initLogFromEnvOr("warn") }
        val link = settings.linkConfig()
        var sharedCfg: com.vaulthome.events.SharedConfig? = null
        val notifier = SyncedNotesNotifier(this).also { it.ensureChannel() }
        fun endpoint(connect: List<String>) = when (settings.mode) {
            LinkMode.CLIENT -> connect.joinToString()
            else -> "listen ${settings.listen.joinToString()}" + if (connect.isNotEmpty()) ", connect ${connect.joinToString()}" else ""
        }
        fun fromVault(): Int =
            if (!settings.useSharedEndpoints) 0
            else SharedEndpoints.dialTargets(settings.connect, sharedCfg, settings.selfEntry()).count { it.source == SharedEndpoints.DialSource.VAULT }
        val e = SyncEngine(
            core = core,
            config = link,
            // Identity: `from=<device>` on every query, `vault/presence/<device>` with this build.
            openLink = { ZenohLink.open(it.copy(device = settings.device, build = BUILD)) },
            // Large files: partial chunk downloads live in the app cache, never in the SAF vault tree.
            options = EngineOptions(partialDir = File(cacheDir, "vault-events-partial")),
            onStatus = { st ->
                mutable.value = EventSyncState(running = true, status = st, endpoint = endpoint(st.connect.ifEmpty { link.connect }), fromVault = fromVault())
                notifyStatus(settings, st)
            },
            onVaultChanged = { changed ->
                g.reader.invalidate()
                // The sync just applied these notes: embed them now (debounced); another device's history.json is merged in.
                g.eventReindexer.onVaultChanged(changed)
                if (changed.any { it.lowercase().endsWith(".ttl") }) {
                    if (com.vaulthome.app.BuildConfig.DEBUG && g.store.hasReadAccess()) g.vaultGraph.reload()
                    g.zorg.reload()
                }
                if (com.vaulthome.app.search.QueryHistory.VAULT_PATH in changed) g.queryHistory.sync()
                if (com.vaulthome.app.devices.DeviceRegistryJson.VAULT_PATH in changed) g.deviceRegistry.reload()
            },
            log = { Log.i(TAG, it) },
            // Shared endpoint list in the vault: read before each connect, self entry merged after the first catch-up
            // (so the hub's newer copy is applied first and other devices' entries are kept).
            resolveConfig = { cfg ->
                if (!settings.useSharedEndpoints) cfg else {
                    sharedCfg = SharedEndpoints.parse((fs.read(SharedEndpoints.PATH) as? Disk.Present)?.bytes)
                    settings.linkConfig(sharedCfg).also { resolved ->
                        resolved.leaseWarning?.let { Log.w(TAG, it) }
                    }
                }
            },
            onConnected = {
                // Caught up with the hub: one incremental pass picks up anything the live events did not list.
                g.eventReindexer.requestFull()
                g.zorg.reload()
                g.queryHistory.sync()
                g.deviceRegistry.reload()
                if (settings.useSharedEndpoints) {
                    val disk = fs.read(SharedEndpoints.PATH)
                    if (disk !is Disk.Skipped) {
                        val next = SharedEndpoints.mergeSelf((disk as? Disk.Present)?.bytes, settings.selfEntry(), System.currentTimeMillis())
                        if (next != null) {
                            // Written like a local edit: the initial scan right after this publishes it,
                            // labelled <device>/vaulthome (the app's own write), not <device>/external.
                            it.noteOwnWrite(SharedEndpoints.PATH, next)
                            fs.writeAtomic(SharedEndpoints.PATH, next)
                            Log.i(TAG, "shared endpoints: wrote ${settings.device} entry")
                        }
                    }
                }
            },
            onNotices = { n -> if (settings.notifySynced) notifier.post(n) },
            // TowerX agent token for Ask (vault note `Grok Bot - TowerX power`).
            // Plus every device's presence token: the Ask providers panel follows joins/leaves and reads `vault/caps/<device>`.
            // Doorbell workers (`vault/workers/*`): the Providers page joins LlamaSwitch workers to caps by hostedOn.
            // Zorg: every board token under devices/* (device bridge layout) and each member's zorg:livelinessKey.
            watchTokens = com.vaulthome.app.zorg.ZorgLiveliness.watchKeys(
                com.vaulthome.app.towerx.TowerXKeys.WATCH + com.vaulthome.events.Presence.WILDCARD +
                    com.vaulthome.app.ask.WorkerSnapshot.WILDCARD,
                graph().zorg.state.value,
            ),
            onToken = { key, alive ->
                com.vaulthome.app.zorg.ZorgLiveliness.onToken(key, alive)
                com.vaulthome.app.towerx.TowerXMonitor.onToken(key, alive)
                com.vaulthome.app.ask.ProviderMonitor.onToken(key, alive)
                com.vaulthome.app.ask.LlamaSwitchMonitor.onToken(key, alive)
            },
            // Worker snapshot puts (Idle/Busy) and terminal doorbell callbacks for this app's requests.
            // Agent progress (vault/progress/**) for the Ask coding-agent chat; callbacks are routed by request id.
            watchKeys = listOf(
                com.vaulthome.app.ask.WorkerSnapshot.WILDCARD,
                com.vaulthome.app.ask.Doorbell.CALLBACK_KEY,
                com.vaulthome.app.ask.AgentRequest.PROGRESS_WILDCARD,
            ),
            onKeySample = { key, payload -> com.vaulthome.app.ask.DoorbellSamples.onSample(key, payload) },
            // vault/caps/<device>: AgentSyncStatus plus a SoftwareInventory naming this build (vault-ontology #20).
            capsBuild = BUILD,
        )
        engine = e
        activeEngine = e
        com.vaulthome.app.devices.PowerControl.caller = { sel, payload, ms -> e.call(sel, payload, ms) }
        com.vaulthome.app.ask.ProviderMonitor.selfDevice = settings.device
        com.vaulthome.app.ask.ProviderMonitor.caller = { sel, payload, ms -> e.call(sel, payload, ms) }
        com.vaulthome.app.ask.ProviderMonitor.querier = { sel, payload, ms -> e.callAll(sel, payload, ms) }
        com.vaulthome.app.ask.ProviderMonitor.onSessionStarted()
        com.vaulthome.app.ask.ProviderMonitor.selfCaps = { e.capsDocument() }
        com.vaulthome.app.ask.LlamaSwitchMonitor.putter = { key, payload -> e.put(key, payload) }
        com.vaulthome.app.ask.LlamaSwitchMonitor.querier = { sel, payload, ms -> e.callAll(sel, payload, ms) }
        com.vaulthome.app.ask.LlamaSwitchMonitor.onSessionStarted()
        com.vaulthome.app.ask.AgentChatMonitor.putter = { key, payload -> e.put(key, payload) }
        com.vaulthome.app.ask.AgentChatMonitor.querier = { sel, payload, ms -> e.callAll(sel, payload, ms) }
        running = settings
        if (settings.mode == LinkMode.ROUTER) acquireWakeLock() else releaseWakeLock()
        mutable.value = EventSyncState(running = true, status = e.status, endpoint = endpoint(link.connect), fromVault = fromVault())
        e.start()
    }

    private fun summary(s: EventSyncSettings, st: EngineStatus): String =
        RouterListStatus.notificationSummary(s.mode, st, mutable.value.fromVault)

    private fun notifyStatus(s: EventSyncSettings, st: EngineStatus) {
        val text = summary(s, st)
        if (text == lastNotified) return
        lastNotified = text
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, EventSyncService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("VaultHome event sync")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun startInForeground(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Vault event sync", NotificationManager.IMPORTANCE_LOW))
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), type)
    }

    /** Router mode serves other devices: keep the CPU awake so links are not dropped while the screen is off. */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VaultHome:eventsRouter")
            .apply { setReferenceCounted(false); acquire() }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun stopEngine() {
        com.vaulthome.app.devices.PowerControl.caller = null
        com.vaulthome.app.towerx.TowerXMonitor.onSessionClosed()
        com.vaulthome.app.zorg.ZorgLiveliness.onSessionClosed()
        com.vaulthome.app.ask.ProviderMonitor.caller = null
        com.vaulthome.app.ask.ProviderMonitor.querier = null
        com.vaulthome.app.ask.ProviderMonitor.selfCaps = null
        com.vaulthome.app.ask.ProviderMonitor.onSessionClosed()
        com.vaulthome.app.ask.LlamaSwitchMonitor.putter = null
        com.vaulthome.app.ask.LlamaSwitchMonitor.querier = null
        com.vaulthome.app.ask.LlamaSwitchMonitor.onSessionClosed()
        com.vaulthome.app.ask.AgentChatMonitor.putter = null
        com.vaulthome.app.ask.AgentChatMonitor.querier = null
        com.vaulthome.app.ask.AgentChatMonitor.onSessionClosed()
        if (activeEngine === engine) activeEngine = null
        engine?.stop()
        engine = null
        running = null
    }

    private fun shutdown() {
        stopEngine()
        releaseWakeLock()
        if (mutable.value.running) mutable.value = mutable.value.copy(running = false, status = mutable.value.status.copy(phase = EngineStatus.Phase.STOPPED))
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    companion object {
        /** `vaulthome <versionName>+<git sha>` for the presence reply. */
        val BUILD = "vaulthome ${com.vaulthome.app.BuildConfig.VERSION_NAME}+${com.vaulthome.app.BuildConfig.GIT_SHA}"
        private const val TAG = "EventSync"
        const val CHANNEL_ID = "vault_events"
        private const val NOTIFICATION_ID = 4005
        private const val ACTION_STOP = "com.vaulthome.app.events.STOP"
        private const val ACTION_SYNC_NOW = "com.vaulthome.app.events.SYNC_NOW"

        private val mutable = MutableStateFlow(EventSyncState())
        val state: StateFlow<EventSyncState> = mutable

        /** Start or restart with the current settings (no-op restart if unchanged). */
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, EventSyncService::class.java))
            }.onFailure { mutable.value = EventSyncState(running = false, error = it.message ?: "could not start") }
        }

        fun syncNow(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, EventSyncService::class.java).setAction(ACTION_SYNC_NOW))
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, EventSyncService::class.java))
            mutable.value = mutable.value.copy(running = false, status = mutable.value.status.copy(phase = EngineStatus.Phase.STOPPED))
        }

        @Volatile private var activeEngine: SyncEngine? = null

        /**
         * Delete vault notes. When event sync is running, routes through [SyncEngine.deleteNotes] so tombstones are
         * recorded as `<device>/vaulthome` (`delete`) and published via vault-events. Otherwise deletes directly
         * through [SafVaultTree] (if write access is granted) and invalidates caches.
         */
        fun deleteNotes(context: Context, paths: Collection<String>): NoteDeleteOutcome {
            val unique = paths.map { it.trimStart('/') }.filter { it.isNotEmpty() }.distinct()
            if (unique.isEmpty()) return NoteDeleteOutcome()
            activeEngine?.let { eng ->
                val res = eng.deleteNotes(unique)
                return NoteDeleteOutcome(
                    deleted = res.deleted,
                    failed = res.failed,
                    syncedViaEvents = true,
                    publishedEvents = res.published,
                )
            }
            val app = context.applicationContext as VaultHomeApp
            val tree = app.graph.store.treeUri()
                ?: return NoteDeleteOutcome(failed = unique.associateWith { "Vault folder is not configured" })
            val perm = context.contentResolver.persistedUriPermissions.firstOrNull { it.uri == tree }
            if (perm == null || !perm.isWritePermission) {
                return NoteDeleteOutcome(failed = unique.associateWith { "Grant write access to the vault in Settings → Event sync" })
            }
            val fs = SafVaultTree(context.applicationContext, tree)
            val deleted = ArrayList<String>()
            val failed = LinkedHashMap<String, String>()
            for (rel in unique) {
                try {
                    fs.remove(rel)
                    deleted += rel
                } catch (e: Throwable) {
                    failed[rel] = e.message ?: e.javaClass.simpleName
                }
            }
            if (deleted.isNotEmpty()) {
                app.graph.reader.invalidate()
                app.graph.eventReindexer.onVaultChanged(deleted)
            }
            return NoteDeleteOutcome(
                deleted = deleted,
                failed = failed,
                syncedViaEvents = false,
                publishedEvents = 0,
            )
        }
    }
}

/** Bring event sync back after a reboot when it was enabled (specialUse may start from BOOT_COMPLETED). */
class EventSyncBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val graph = (context.applicationContext as VaultHomeApp).graph
        if (graph.eventSync.state.value.enabled) EventSyncService.start(context)
    }
}
