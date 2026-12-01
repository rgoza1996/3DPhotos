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
    Column(modifier.padding(16.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Text("API Key configured: " + cfg)
        OutlinedTextField(value = "", onValueChange = {}, label = { Text("API Key (encrypted)") })
        Button(onClick = { vm.saveKey("") }) { Text("Save") }
        if (cost >= 8.50) Card { Text("Runtime limit $8.50 reached \u2014 stop new work") }
        else if (cost >= 7.00) Card { Text("Caution \u2014 limit multi-output batches") }
        else if (cost >= 5.00) Card { Text("Audit checkpoint $5.00") }
        Text("Requests: " + snap.requests)
        Text("Prompt Tokens: " + snap.promptTokens)
        Text("Completion Tokens: " + snap.completionTokens)
        Text("Total Tokens: " + snap.totalTokens)
        Text("Estimated Spend ($" + String.format("%.4f", cost) + " USD / $10.00 ceiling)")
        TextButton(onClick = { vm.resetUsage() }) { Text("Reset Local Counter") }
        Text("Reset resets local telemetry only, not server-side Meta billing.")
    }
}
