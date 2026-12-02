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
import com.threedphotos.app.core.security.EncryptedSecretStore
import com.threedphotos.app.core.provider.ProviderRegistry
import com.threedphotos.app.provider.ember.MetaUsageTracker
import com.threedphotos.app.provider.ember.MetaEmberConstants
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val secretStore: EncryptedSecretStore,
    private val registry: ProviderRegistry,
    private val usageTracker: MetaUsageTracker
) : ViewModel() {
    val isConfigured: StateFlow<Boolean> = secretStore.hasSecretFlow(MetaEmberConstants.SLOT).stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    val snapshot: StateFlow<MetaUsageTracker.Snapshot> = usageTracker.snapshot
    init { viewModelScope.launch { usageTracker.refresh() } }
    fun saveKey(k: String) { viewModelScope.launch { secretStore.saveSecret(MetaEmberConstants.SLOT, k) } }
    fun clearKey() { viewModelScope.launch { secretStore.clearSlot(MetaEmberConstants.SLOT) } }
    suspend fun ping(): Boolean {
        val p = registry.providerFor("muse-ember") ?: return false
        return p.validateConnection().error == null
    }
    fun resetUsage() { viewModelScope.launch { usageTracker.reset() } }
}

@Composable
fun SettingsScreen(vm: SettingsViewModel, modifier: Modifier = Modifier) {
    val cfg by vm.isConfigured.collectAsState(initial = false)
    val snap by vm.snapshot.collectAsState()
    val cost = snap.costUsd
    var keyInput by remember { mutableStateOf("") }
    var pingResult by remember { mutableStateOf<String?>(null) }
    var showResetDialog by remember { mutableStateOf(false) }
    Column(modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Meta Muse Ember API", style = MaterialTheme.typography.titleMedium)
                AssistChip(onClick = {}, label = { Text(if (cfg) "Key saved" else "Key not set") })
                OutlinedTextField(value = keyInput, onValueChange = { keyInput = it }, label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.saveKey(keyInput.trim()); keyInput = "" }) { Text("Save") }
                    val scope = rememberCoroutineScope()
                    OutlinedButton(onClick = { scope.launch { val ok = vm.ping(); pingResult = if (ok) "Connection OK" else "Connection failed" } }) { Text("Test Connection") }
                    TextButton(onClick = { vm.clearKey() }) { Text("Clear") }
                }
                if (pingResult != null) Text(pingResult!!, style = MaterialTheme.typography.labelSmall)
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1f)) { Text("Requests"); Text(snap.requests.toString(), style = MaterialTheme.typography.titleSmall) }
                    Column(modifier = Modifier.weight(1f)) { Text("Prompt"); Text(snap.promptTokens.toString(), style = MaterialTheme.typography.titleSmall) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(modifier = Modifier.weight(1f)) { Text("Completion"); Text(snap.completionTokens.toString(), style = MaterialTheme.typography.titleSmall) }
                    Column(modifier = Modifier.weight(1f)) { Text("Total"); Text(snap.totalTokens.toString(), style = MaterialTheme.typography.titleSmall) }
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
