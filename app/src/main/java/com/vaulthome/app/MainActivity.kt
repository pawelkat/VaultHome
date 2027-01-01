package com.vaulthome.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vaulthome.app.ui.HomeScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vaulthome.app.ui.SettingsScreen
import com.vaulthome.app.ui.VaultHomeTheme
import com.vaulthome.app.ui.VaultHomeViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pickVault = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data ?: return@registerForActivityResult
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                return@registerForActivityResult
            }
            pendingVault.value?.onVaultPicked(uri)
        }
        // Event sync writes incoming notes into the vault, so it needs the tree grant with write access.
        val pickVaultWritable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data ?: return@registerForActivityResult
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                return@registerForActivityResult
            }
            pendingVault.value?.onVaultPicked(uri)
            val graph = (application as VaultHomeApp).graph
            if (graph.eventSync.state.value.enabled) com.vaulthome.app.events.EventSyncService.start(this)
        }
        val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            pendingVault.value?.startIndex()
        }
        // "Synced notes" notifications (Settings → Event sync); the answer is read back by the notifier.
        val askSyncNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
        val requestSyncNotifications = {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                askSyncNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        openNote.value = intent?.getStringExtra(EXTRA_OPEN_NOTE)
        setContent {
            val viewModel: VaultHomeViewModel = viewModel()
            pendingVault.value = viewModel
            var showSettings by rememberSaveable { mutableStateOf(false) }
            val requested = openNote.value
            androidx.compose.runtime.LaunchedEffect(requested) { if (requested != null) showSettings = false }
            val askViewModel: com.vaulthome.app.ask.AskViewModel = viewModel()
            val showDevices by com.vaulthome.app.devices.DevicesNav.open.collectAsStateWithLifecycle()
            val showProviders by com.vaulthome.app.ask.ProvidersNav.open.collectAsStateWithLifecycle()
            val showGraph by com.vaulthome.app.ui.GraphNav.open.collectAsStateWithLifecycle()
            val showNotes by com.vaulthome.app.notes.NotesNav.open.collectAsStateWithLifecycle()
            val pickVaultTree = {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                    )
                }
                pickVault.launch(intent)
            }
            val pickVaultTreeWritable = {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                    )
                    (application as VaultHomeApp).graph.store.treeUri()?.let {
                        putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, it)
                    }
                }
                pickVaultWritable.launch(intent)
            }
            val startIndex = {
                val needsNotification = Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) != PackageManager.PERMISSION_GRANTED
                if (needsNotification) {
                    askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.startIndex()
                }
            }
            val onTagClick: (String) -> Unit = androidx.compose.runtime.remember(viewModel) {
                { tag ->
                    viewModel.filterByTag(tag)
                    com.vaulthome.app.notes.NotesNav.hide()
                    com.vaulthome.app.ui.GraphNav.hide()
                    com.vaulthome.app.devices.DevicesNav.hide()
                    com.vaulthome.app.ask.ProvidersNav.hide()
                    showSettings = false
                }
            }
            VaultHomeTheme {
              androidx.compose.runtime.CompositionLocalProvider(com.vaulthome.app.markdown.LocalTagClick provides onTagClick) {
                Box(Modifier.fillMaxSize()) {
                // Home stays in a saveable slot so its note back stack & scroll survive Settings.
                val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                when {
                    showNotes -> com.vaulthome.app.ui.NotesBrowserScreen(
                        onBack = { com.vaulthome.app.notes.NotesNav.hide() },
                    )
                    showGraph -> com.vaulthome.app.ui.GraphScreen(
                        onBack = { com.vaulthome.app.ui.GraphNav.hide() },
                        onOpenFile = { path ->
                            com.vaulthome.app.ui.GraphNav.leaveForFile()
                            openNote.value = path
                        },
                    )
                    showDevices -> holder.SaveableStateProvider("devices") {
                        com.vaulthome.app.ui.DevicesScreen(onBack = { com.vaulthome.app.devices.DevicesNav.hide() })
                    }
                    showProviders -> com.vaulthome.app.ui.ProvidersScreen(onBack = { com.vaulthome.app.ask.ProvidersNav.hide() })
                    showSettings -> SettingsScreen(
                        viewModel = viewModel,
                        onPickVault = pickVaultTree,
                        onGrantVaultWrite = pickVaultTreeWritable,
                        onRequestNotifications = requestSyncNotifications,
                        onBack = { showSettings = false },
                    )
                    else -> holder.SaveableStateProvider("home") {
                        HomeScreen(
                            viewModel = viewModel,
                            onIndex = startIndex,
                            onSettings = { showSettings = true },
                            onExit = { finish() },
                            requestedNote = requested,
                            onRequestedNoteClosed = {
                                openNote.value = null
                                // Opened from the TTL graph page: go back to it.
                                if (com.vaulthome.app.ui.GraphNav.consumeReturn()) com.vaulthome.app.ui.GraphNav.show()
                            },
                        )
                    }
                }
                val capsView by com.vaulthome.app.ask.CapsViewer.open.collectAsStateWithLifecycle()
                capsView?.let { req ->
                    com.vaulthome.app.ui.CapsJsonSheet(req.device, onDismiss = { com.vaulthome.app.ask.CapsViewer.hide() })
                }
                }
              }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Bring the X4 display MCP back after a reboot or process kill, while the app is in the foreground.
        val graph = (application as VaultHomeApp).graph
        if (graph.x4Settings.server.value.enabled && !com.vaulthome.app.x4.mcp.X4McpService.state.value.running) {
            com.vaulthome.app.x4.mcp.X4McpService.start(this)
        }
        if (graph.eventSync.state.value.enabled && !com.vaulthome.app.events.EventSyncService.state.value.running) {
            com.vaulthome.app.events.EventSyncService.start(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_OPEN_NOTE)?.let { openNote.value = it }
    }

    private val pendingVault = androidx.compose.runtime.mutableStateOf<VaultHomeViewModel?>(null)

    /** Note to open from a "Synced notes" notification (vault-relative path). */
    private val openNote = androidx.compose.runtime.mutableStateOf<String?>(null)

    companion object {
        const val EXTRA_OPEN_NOTE = "com.vaulthome.app.extra.OPEN_NOTE"
    }
}
