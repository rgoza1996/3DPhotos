package com.threedphotos.app.feature.settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.threedphotos.app.core.provider.ProviderRegistry
import com.threedphotos.app.core.security.SecretStoreApi
import com.threedphotos.app.provider.ember.MetaUsageTracker
import com.threedphotos.app.provider.ember.MetaEmberConstants
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import java.text.NumberFormat

class SettingsViewModel(
    private val secretStore: SecretStoreApi,
    private val registry: ProviderRegistry,
    private val usageTracker: MetaUsageTracker
) : ViewModel() {
    val isConfigured: StateFlow<Boolean> = secretStore.hasSecretFlow(MetaEmberConstants.SLOT).stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    val snapshot: StateFlow<MetaUsageTracker.Snapshot> = usageTracker.snapshot
    init { viewModelScope.launch { usageTracker.refresh() } }
    fun saveKey(k: String) {
        // Reject blank keys so an empty field can never overwrite an existing secret with "".
        val clean = sanitizeKey(k) ?: return
        viewModelScope.launch { secretStore.saveSecret(MetaEmberConstants.SLOT, clean) }
    }
    fun clearKey() { viewModelScope.launch { secretStore.clearSlot(MetaEmberConstants.SLOT) } }
    suspend fun ping(): Boolean {
        val p = registry.providerFor("muse-ember") ?: return false
        return p.validateConnection().error == null
    }
    fun resetUsage() { viewModelScope.launch { usageTracker.reset() } }

    companion object {
        /** Returns the trimmed key, or null when the input is blank and must be rejected. */
        fun sanitizeKey(input: String): String? = input.trim().takeIf { it.isNotBlank() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusPill(text: String, configured: Boolean) {
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        color = if (configured) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.errorContainer
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier.size(8.dp),
                contentAlignment = Alignment.Center
            ) {
                // Solid dot tinted for configured / error states.
                androidx.compose.foundation.Canvas(modifier = Modifier.size(8.dp)) {
                    drawCircle(color = if (configured) androidx.compose.ui.graphics.Color(0xFF2E7D32) else androidx.compose.ui.graphics.Color(0xFFB3261E))
                }
            }
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: SettingsViewModel, modifier: Modifier = Modifier) {
    val cfg by vm.isConfigured.collectAsState(initial = false)
    val snap by vm.snapshot.collectAsState()
    val cost = snap.costUsd
    var keyInput by remember { mutableStateOf("") }
    var pingResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }
    Column(modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Meta Muse Ember API", style = MaterialTheme.typography.titleMedium)
                StatusPill(text = if (cfg) "Key saved" else "Key not set", configured = cfg)
                OutlinedTextField(value = keyInput, onValueChange = { keyInput = it }, label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(
                    onClick = { vm.saveKey(keyInput); keyInput = "" },
                    enabled = keyInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save") }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val scope = rememberCoroutineScope()
                    OutlinedButton(
                        onClick = {
                            if (!testing) scope.launch {
                                testing = true
                                val ok = vm.ping()
                                testing = false
                                pingResult = if (ok) "Connection OK" else "Connection failed"
                            }
                        },
                        enabled = cfg && !testing
                    ) {
                        if (testing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                        Text(if (testing) "Testing…" else "Test Connection")
                    }
                    TextButton(onClick = { showClearDialog = true }, enabled = cfg) { Text("Clear") }
                }
                if (pingResult != null) Text(pingResult!!, style = MaterialTheme.typography.labelSmall)
                if (showClearDialog) {
                    AlertDialog(
                        onDismissRequest = { showClearDialog = false },
                        title = { Text("Clear saved key?") },
                        text = { Text("Your saved API key will be removed from this device. You can add a new key anytime.") },
                        confirmButton = { TextButton(onClick = { vm.clearKey(); showClearDialog = false }) { Text("Clear") } },
                        dismissButton = { TextButton(onClick = { showClearDialog = false }) { Text("Cancel") } }
                    )
                }
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Usage & Credit Budget", style = MaterialTheme.typography.titleMedium)
                LinearProgressIndicator(progress = { (cost / 10.0).toFloat().coerceIn(0f,1f) }, modifier = Modifier.fillMaxWidth())
                Text("$" + String.format("%.2f", cost) + " / $10.00", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (cost >= 8.50) Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) { Text("$8.50 reached — stop new work", modifier = Modifier.padding(8.dp)) }
                else if (cost >= 7.00) Card { Text("$7.00 caution — limit batches", modifier = Modifier.padding(8.dp)) }
                else if (cost >= 5.00) Card { Text("$5.00 audit checkpoint", modifier = Modifier.padding(8.dp)) }
                val fmt = remember { NumberFormat.getIntegerInstance() }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1f)) { Text("Requests", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(fmt.format(snap.requests), style = MaterialTheme.typography.titleMedium) }
                    Column(modifier = Modifier.weight(1f)) { Text("Prompt", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(fmt.format(snap.promptTokens), style = MaterialTheme.typography.titleMedium) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1f)) { Text("Completion", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(fmt.format(snap.completionTokens), style = MaterialTheme.typography.titleMedium) }
                    Column(modifier = Modifier.weight(1f)) { Text("Total", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(fmt.format(snap.totalTokens), style = MaterialTheme.typography.titleMedium) }
                }
                TextButton(onClick = { showResetDialog = true }) { Text("Reset Local Counter") }
                Text("Resets local telemetry only, not server billing.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (showResetDialog) {
            AlertDialog(onDismissRequest = { showResetDialog = false }, title = { Text("Reset counter?") }, text = { Text("This resets local telemetry only, not server-side Meta billing. Continue?") }, confirmButton = { TextButton(onClick = { vm.resetUsage(); showResetDialog = false }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { showResetDialog = false }) { Text("Cancel") } })
        }
    }
}
