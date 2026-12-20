package com.vaulthome.app
import kotlinx.coroutines.launch


import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.vaulthome.app.index.IndexStatusStore
import com.vaulthome.app.index.IndexWorker
import com.vaulthome.app.index.Indexer
import com.vaulthome.app.index.VaultIndexDatabase
import com.vaulthome.app.model.Embedder
import com.vaulthome.app.model.ModelStore
import com.vaulthome.app.search.Searcher
import com.vaulthome.app.vault.VaultReader
import com.vaulthome.app.vault.VaultStore

class VaultHomeApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                IndexWorker.CHANNEL_ID,
                "Vault index",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        graph = AppGraph(this)
    }
}

class AppGraph(app: Application) {
    val store = VaultStore(app)
    val reader = VaultReader(app, store)
    val models = ModelStore(app)
    /** TTL files parsed into the in-memory Oxigraph store (debug builds); see the TTL graph page. */
    val ttlGraph = com.vaulthome.app.graph.TtlGraphModel(
        scan = {
            reader.invalidateTurtle() // only the .ttl list: the markdown and image scans stay cached
            reader.scanTurtle().map { f -> com.vaulthome.app.graph.TtlSource(f.relativePath) { reader.readText(f.uri) } }
        },
        provider = com.vaulthome.app.graph.GraphBackendFactory.provider(app),
    )
    /**
     * Vault graph (Step 3 + Step 1a, debug builds): `.ttl` and Markdown notes in the in-memory Oxigraph store,
     * with link resolution. The N-Quads snapshot lives in the app cache, outside the vault.
     */
    val vaultGraph = com.vaulthome.app.graph.VaultGraphModel(
        sync = com.vaulthome.app.graph.VaultGraphSync(
            scan = {
                reader.scanGraphFiles().mapNotNull { f ->
                    com.vaulthome.app.graph.VaultGraphSync.kindOf(f.relativePath)?.let { kind ->
                        com.vaulthome.app.graph.GraphSource(f.relativePath, kind, f.mtime) { reader.readText(f.uri) }
                    }
                }
            },
            provider = com.vaulthome.app.graph.GraphBackendFactory.vaultProvider(app),
            snapshotFile = java.io.File(java.io.File(app.cacheDir, com.vaulthome.app.graph.VaultGraphSync.DIR), com.vaulthome.app.graph.VaultGraphSync.FILE),
        ),
        label = { com.vaulthome.app.graph.OxigraphBackend.labelOrNull() },
    )
    val embedder = Embedder(models)
    val database = VaultIndexDatabase.create(app)
    val tags = com.vaulthome.app.index.TagIndex(java.io.File(app.filesDir, "tags.tsv"))
    val status = IndexStatusStore(app)
    val indexer = Indexer(
        store = store,
        reader = reader,
        dao = database.chunks(),
        models = models,
        embedder = embedder,
        status = status,
        tags = tags,
        // Graph before embedding: every index pass first brings the vault graph up to date (never fails the index).
        beforeIndex = { if (store.hasReadAccess() && com.vaulthome.app.BuildConfig.DEBUG) vaultGraph.syncInBackground() },
    )
    /**
     * Primary index trigger: the vault-events sync applied notes (note events under vault/notes, live or catch-up) ->
     * re-embed just those paths, debounced. A full incremental pass runs once per Zenoh session after catch-up.
     */
    val eventReindexer = com.vaulthome.app.index.EventReindexer(
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default),
    ) { plan ->
        when (plan) {
            is com.vaulthome.app.index.ReindexPlan.Paths -> indexer.indexPaths(plan.paths)
            com.vaulthome.app.index.ReindexPlan.Full ->
                when {
                    !store.hasReadAccess() -> false
                    !models.isReady() -> {
                        if (com.vaulthome.app.BuildConfig.DEBUG) vaultGraph.syncInBackground()
                        indexer.pruneRemoved()
                        false
                    }
                    else -> { indexer.indexAll(); true }
                }
        }
    }
    val searcher = Searcher(database.chunks(), embedder)
    val askSettings = com.vaulthome.app.ask.AskSettingsStore(app)
    val queryHistory = com.vaulthome.app.search.QueryHistoryStore(app, com.vaulthome.app.events.SafHistoryFile(app, store))
    val askSessions = com.vaulthome.app.ask.askSessionStore(app)
    val deviceRegistry = com.vaulthome.app.devices.DeviceRegistryStore(app, store)
    /** Zorg members from the bundled vault-ontology (Devices page, liveliness keys the event sync watches). */
    val zorg = com.vaulthome.app.zorg.ZorgGraphStore(app, store)
    val nitro = com.vaulthome.app.ask.NitroClient()
    val x4Settings = com.vaulthome.app.x4.X4SettingsStore(app)
    val eventSync = com.vaulthome.app.events.EventSyncSettingsStore(app)
    val x4: com.vaulthome.app.x4.X4Gateway = com.vaulthome.app.x4.X4BleClient(app)
    val askOrchestrator = com.vaulthome.app.ask.AskOrchestrator(
        nitro = nitro,
        settings = { askSettings.state.value },
        search = { query ->
            check(models.isReady()) { "Download the embedding model in Settings to see sources" }
            searcher.search(query, com.vaulthome.app.index.SearchConfig.ASK_TOP_K * 2)
        },
        // PR-B: replace with the Gemma 4 E2B LiteRT-LM engine.
        local = com.vaulthome.app.ask.LocalAnswerEngineStub,
        manifests = { com.vaulthome.app.ask.ProviderMonitor.state.value.manifests },
        outdated = { com.vaulthome.app.ask.ProviderMonitor.state.value.outdated.keys },
        deviceAlive = { com.vaulthome.app.ask.ProviderMonitor.alive(it) },
        healthSample = { com.vaulthome.app.ask.ProviderHealth.sample(it) },
        onHealth = { device, ok, detail ->
            com.vaulthome.app.ask.ProviderHealth.report(device, ok, detail)
            if (device == com.vaulthome.app.ask.ProviderRouting.TOWERX_DEVICE) com.vaulthome.app.towerx.TowerXMonitor.onHealth(ok, detail)
        },
        registry = { deviceRegistry.state.value.registry.devices },
        routerEndpoints = { eventSync.state.value.connect },
    )

    init {
        // Ask providers graph: bundled ontology instances (static named graphs); Oxigraph in debug builds.
        // Startup: restore the graph snapshot and catch up with the vault in the background (debug builds only).
        if (store.hasReadAccess()) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                if (com.vaulthome.app.BuildConfig.DEBUG) vaultGraph.syncInBackground()
                runCatching { indexer.pruneRemoved() }
            }
        }
        runCatching {
            val open: (String) -> String = { p -> app.assets.open(p).use { it.readBytes().toString(Charsets.UTF_8) } }
            com.vaulthome.app.ask.AskProviderGraph.instances = com.vaulthome.app.zorg.ZorgOntologyAssets.askInstances(open)
        }
        com.vaulthome.app.ask.AskProviderGraph.oxigraph = { files -> com.vaulthome.app.zorg.ZorgEngines.create(app, files) }
        // Agent chat fallback: read Agents/Results/YYYY-MM/<id>.md from the synced vault (read-only).
        com.vaulthome.app.ask.AgentChatMonitor.resultReader = { rel -> reader.findByPath(rel)?.let { reader.readText(it.uri) } }
        com.vaulthome.app.ask.ProviderMonitor.bind(
            store = com.vaulthome.app.ask.PrefsCapsStore(app),
            http = com.vaulthome.app.ask.UrlCapsHttp,
            bases = { device ->
                val suffix = com.vaulthome.app.ask.TailnetUrls.suffix(eventSync.state.value.connect)
                val reg = deviceRegistry.state.value.registry.devices.find { it.id == device }
                com.vaulthome.app.ask.DeviceUrls.resolve(device, suffix, reg).urls()
            },
        )
    }
}
