package com.threedphotos.app.feature.presets
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.prompts.BuiltInArtStyles
import com.threedphotos.app.core.storage.PresetRepository
import kotlinx.coroutines.flow.*

class PresetsViewModel(private val repo: PresetRepository) : ViewModel() {
    private val _presets = MutableStateFlow<List<StylePreset>>(emptyList())
    val presets: StateFlow<List<StylePreset>> = _presets
    private val _activeId = MutableStateFlow("builtin_low_poly")
    val activeId: StateFlow<String> = _activeId
    init { refresh() }
    fun refresh() { _presets.value = repo.all(); _activeId.value = repo.active().id }
    fun save(p: StylePreset) { repo.save(p); refresh() }
    fun delete(id: String) { try { repo.delete(id) } catch (_: IllegalArgumentException) {}; refresh() }
    fun setActive(id: String) { repo.setActive(id); refresh() }
}

@Composable
fun ArtStyleSelector(selected: ArtStyleId, onSelect: (ArtStyleId)->Unit) {
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BuiltInArtStyles.ALL.forEach { (id,_,_) -> FilterChip(selected = id==selected, onClick = { onSelect(id) }, label = { Text(BuiltInArtStyles.displayName(id), maxLines = 1) }) }
    }
}
@Composable
fun VariationCountSelector(count: Int, onChange: (Int)->Unit) {
    Row { listOf(1,2,3).forEach { FilterChip(selected = count==it, onClick = { onChange(it) }, label = { Text(it.toString()) }) } }
}
@Composable
fun GenerationSettingsSheet(settings: GenerationSettings, onSave: (GenerationSettings)->Unit) {
    var geo by remember { mutableStateOf(settings.geometryComplexity) }
    var fid by remember { mutableStateOf(settings.referenceFidelity) }
    var tex by remember { mutableStateOf(settings.textureResolution) }
    var pal by remember { mutableStateOf(settings.paletteMode) }
    var hex by remember { mutableStateOf(settings.customPaletteHex.joinToString(",")) }
    var instr by remember { mutableStateOf(settings.customInstructions) }
    Column(Modifier.padding(16.dp)) {
        Text("Generation Settings")
        Text("Complexity: " + geo)
        Text("Fidelity: " + fid)
        Text("Texture: " + tex)
        Text("Palette: " + pal)
        OutlinedTextField(value = hex, onValueChange = { hex = it }, label = { Text("Palette hex") })
        OutlinedTextField(value = instr, onValueChange = { instr = it }, label = { Text("Instructions") })
        Button(onClick = { onSave(GenerationSettings(geo, fid, tex, pal, hex.split(",").map{it.trim()}.filter{it.isNotBlank()}, instr)) }) { Text("Save") }
    }
}
@Composable
fun PresetsScreen(vm: PresetsViewModel, modifier: Modifier = Modifier) {
    val pres by vm.presets.collectAsState()
    val active by vm.activeId.collectAsState()
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Style Presets", style = MaterialTheme.typography.headlineSmall)
    }
    if (pres.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text("No presets yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        LazyColumn(modifier = modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(pres) { p ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleSmall)
                            Text(p.id + " · " + p.baseStyleId.name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (p.id == active) AssistChip(onClick = {}, label = { Text("Active") }) else OutlinedButton(onClick = { vm.setActive(p.id) }) { Text("Activate") }
                    }
                }
            }
        }
    }
}
