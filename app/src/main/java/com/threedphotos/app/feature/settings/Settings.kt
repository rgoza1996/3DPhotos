package com.threedphotos.app.feature.settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
    Column(modifier.padding(16.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Text("API Key configured: " + cfg)
        OutlinedTextField(value = keyInput, onValueChange = { keyInput = it }, label = { Text("API Key (encrypted)") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
        Row {
            Button(onClick = { vm.saveKey(keyInput.trim()); keyInput = "" }) { Text("Save") }
            Spacer(modifier = Modifier.width(8.dp))
            Button(onClick = { vm.clearKey() }) { Text("Clear Key") }
            Spacer(modifier = Modifier.width(8.dp))
            Button(onClick = { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { val ok = vm.ping(); pingResult = if (ok) "Connection OK" else "Connection failed" } }) { Text("Test Connection") }
        }
        if (pingResult != null) Text(pingResult!!)
        if (cost >= 8.50) Card { Text("Runtime limit $8.50 reached \u2014 stop new work") }
        else if (cost >= 7.00) Card { Text("Caution \u2014 limit multi-output batches") }
        else if (cost >= 5.00) Card { Text("Audit checkpoint $5.00") }
        Text("Requests: " + snap.requests)
        Text("Prompt Tokens: " + snap.promptTokens)
        Text("Completion Tokens: " + snap.completionTokens)
        Text("Total Tokens: " + snap.totalTokens)
        Text("Estimated Spend ($" + String.format("%.4f", cost) + " USD / $10.00 ceiling)")
        TextButton(onClick = { showResetDialog = true }) { Text("Reset Local Counter") }
        if (showResetDialog) {
            AlertDialog(onDismissRequest = { showResetDialog = false }, title = { Text("Reset counter?") }, text = { Text("This resets local telemetry only, not server-side Meta billing. Continue?") }, confirmButton = { TextButton(onClick = { vm.resetUsage(); showResetDialog = false }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { showResetDialog = false }) { Text("Cancel") } })
        }
        Text("Reset resets local telemetry only, not server-side Meta billing.")
    }
}
