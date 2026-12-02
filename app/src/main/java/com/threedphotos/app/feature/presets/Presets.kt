package com.threedphotos.app.feature.presets
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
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
    Column(modifier.padding(16.dp)) {
        Text("Presets", style = MaterialTheme.typography.headlineSmall)
        pres.forEach { p ->
            Row(modifier = Modifier.fillMaxWidth().padding(8.dp)) {
                Text(p.name + if (p.isBuiltIn) " (built-in)" else " (custom)")
                Spacer(Modifier.weight(1f))
                if (p.id == active) Text("Active") else Button(onClick = { vm.setActive(p.id) }) { Text("Activate") }
            }
        }
    }
}
