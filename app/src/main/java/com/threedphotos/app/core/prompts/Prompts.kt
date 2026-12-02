package com.threedphotos.app.core.prompts
import com.threedphotos.app.core.model.*
import com.threedphotos.app.core.provider.*
import kotlinx.serialization.json.*

object BuiltInArtStyles {
    val ALL: List<Triple<ArtStyleId, String, GenerationSettings>> = listOf(
        Triple(ArtStyleId.LOW_POLY, "Low Poly", GenerationSettings(GeometryComplexity.MINIMAL, ReferenceFidelity.BALANCED, TextureResolution.NONE_VERTEX_ONLY, PaletteMode.MATCH_REFERENCE)),
        Triple(ArtStyleId.PIXELATED, "Pixelated", GenerationSettings(GeometryComplexity.BALANCED, ReferenceFidelity.BALANCED, TextureResolution.PX_64, PaletteMode.MATCH_REFERENCE)),
        Triple(ArtStyleId.VOXEL, "Voxel", GenerationSettings(GeometryComplexity.BALANCED, ReferenceFidelity.BALANCED, TextureResolution.NONE_VERTEX_ONLY, PaletteMode.MATCH_REFERENCE)),
        Triple(ArtStyleId.IMPRESSIONISTIC, "Impressionistic", GenerationSettings(GeometryComplexity.BALANCED, ReferenceFidelity.LOOSE_STYLIZED, TextureResolution.PX_64, PaletteMode.MATCH_REFERENCE))
    )
    fun displayName(id: ArtStyleId): String = ALL.firstOrNull { it.first == id }?.second ?: id.name.lowercase()
}

object ThreeJsContractSpec {
    const val CONTRACT_VERSION = "1.0"
    const val MAX_CODE_BYTES = 262144
    const val ENTRY_FUNCTION_NAME = "createAsset"
    const val DEFAULT_APPROXIMATION_NOTE = "Approximate artistic reconstruction; unseen parts estimated."
}

object PromptAssembler {
    const val MAX_CUSTOM_PALETTE_COLORS = 8
    const val MAX_CUSTOM_INSTRUCTIONS_CHARS = 500
    fun sanitizeInstructions(s: String): String {
        var t = s.replace("```", "")
        t = t.replace("\"", "'")
        t = t.replace(Regex("""[\u0000-\u001F\u007F]"""), " ")
        t = t.replace(Regex("""\\s+"""), " ").trim()
        // strip unpaired surrogates safely
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c.isHighSurrogate() && i+1 < t.length && t[i+1].isLowSurrogate()) {
                sb.append(c); sb.append(t[i+1]); i+=2
            } else if (c.isSurrogate()) {
                i++
            } else {
                sb.append(c); i++
            }
        }
        t = sb.toString()
        if (t.length > MAX_CUSTOM_INSTRUCTIONS_CHARS) {
            var end = MAX_CUSTOM_INSTRUCTIONS_CHARS
            if (end < t.length && t[end].isLowSurrogate() && t[end-1].isHighSurrogate()) end -= 1
            t = t.substring(0, end)
        }
        return t
    }
    fun sanitizePalette(colors: List<String>): List<String> {
        val filtered = colors.map { it.trim().uppercase() }.filter { Regex("^#RRGGBB$".replace("RRGGBB","[0-9A-F]{6}")).containsMatchIn(it) }
        // simpler hex check
        val valid = colors.map { it.trim() }.filter { Regex("^#[0-9A-Fa-f]{6}$").matches(it) }
        val deduped = valid.distinctBy { it.uppercase() }.map { it.uppercase() }
        return deduped.take(MAX_CUSTOM_PALETTE_COLORS).map { if (it.length > 32) it.substring(0,32) else it }
    }
    fun variationCue(index: Int, total: Int): String = when {
        total == 1 -> "canonical balanced form"
        index == 1 -> "canonical balanced form"
        index == 2 -> "alternative silhouette and secondary accent variation"
        else -> "bold surface rhythm and expressive secondary geometry"
    }
    fun assembleCreateAssetPrompt(target: OutputTargetSpec): String {
        val s = target.settings
        val base = "You are creating a Three.js model. Contract v1.0 entry function createAsset(THREE) returning THREE.Group or THREE.Mesh. Style=" + target.styleId + " variation " + target.variationIndex + "/" + target.variationTotal + " cue=" + variationCue(target.variationIndex, target.variationTotal) + " geometry=" + s.geometryComplexity + " fidelity=" + s.referenceFidelity + " texture=" + s.textureResolution + " palette=" + s.paletteMode
        val extra = sanitizeInstructions(s.customInstructions)
        return if (extra.isNotBlank()) base + " instructions=" + extra else base
    }
}

object ThreeJsCodeExtractor {
    fun extract(response: String): GeneratedAssetCode? {
        val trimmed = response.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (lower.startsWith("<!doctype") || lower.startsWith("<html") || lower.startsWith("<svg")) return null
        // 2 nested fence depth check 16
        if (maxFenceDepth(response) > 16) return null
        // also reject if response starts with < inside fences? Check raw
        if (trimmed.startsWith("```")) {
            val after = trimmed.substring(3).trim().lowercase()
            if (after.startsWith("<!doctype") || after.startsWith("<html") || after.startsWith("<svg")) return null
        }
        // 3 try JSON envelope
        val envelope = tryParseEnvelope(response)
        if (envelope != null) {
            val codeEl = envelope["code"] ?: return null
            val codeStr = try { (codeEl as? JsonPrimitive)?.content ?: null } catch (_: Exception) { null }
            if (codeStr.isNullOrBlank()) {
                // planning preamble - skip to next
            } else {
                if (codeStr.contains("data:image/", true) || codeStr.contains("<html", true) || codeStr.contains("<script", true) || codeStr.contains("<iframe", true) || codeStr.contains("<svg", true)) return null
                val title = (envelope["title"] as? JsonPrimitive)?.contentOrNull ?: "Untitled"
                val summary = (envelope["summary"] as? JsonPrimitive)?.contentOrNull ?: ""
                val approxArr = envelope["approximations"] as? JsonArray
                val approximations = if (approxArr != null) {
                    approxArr.mapNotNull { try { (it as? JsonPrimitive)?.contentOrNull } catch (_: Exception) { null } }
                } else emptyList()
                val finalApprox = if (approximations.isEmpty()) listOf(ThreeJsContractSpec.DEFAULT_APPROXIMATION_NOTE) else approximations
                return GeneratedAssetCode(title, summary, finalApprox, codeStr)
            }
        }
        // 4 fenced JS fallback
        val fenced = extractFencedJs(response)
        if (fenced != null && hasCreateAsset(fenced)) {
            if (fenced.contains("data:image/", true)) return null
            return GeneratedAssetCode("Untitled", "", listOf(ThreeJsContractSpec.DEFAULT_APPROXIMATION_NOTE), fenced)
        }
        // 5 bare JS fallback - reject image-only
        if (response.trim().startsWith("![")) return null
        if (response.contains("data:image/") && !hasCreateAsset(response)) return null
        val idx1 = response.indexOf("function createAsset")
        val idx2 = response.indexOf("createAsset =")
        val idx3 = response.indexOf("createAsset=")
        val startCandidates = listOf(idx1, idx2, idx3).filter { it >= 0 }
        val start = startCandidates.minOrNull()
        if (start != null) {
            val snippet = response.substring(start)
            if (hasCreateAsset(snippet)) {
                return GeneratedAssetCode("Untitled", "", listOf(ThreeJsContractSpec.DEFAULT_APPROXIMATION_NOTE), snippet)
            }
        }
        return null
    }
    private fun maxFenceDepth(s: String): Int {
        var depth = 0
        var max = 0
        var i = 0
        while (i <= s.length - 3) {
            if (s.startsWith("```", i)) {
                depth++; if (depth > max) max = depth; i += 3
            } else i++
        }
        // also detect unclosed: if odd count of ``` not closed? spec says reject unclosed fences
        // Count total ```; if odd, then last fence unclosed -> depth not zero
        return max
    }
    private fun tryParseEnvelope(s: String): JsonObject? {
        val candidates = mutableListOf<String>()
        val trimmed = s.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) candidates.add(trimmed)
        val regex = Regex("""```(?:json)?\s*(\{.*\})\s*```""", RegexOption.DOT_MATCHES_ALL)
        for (m in regex.findAll(s)) candidates.add(m.groupValues[1])
        // balanced outer slice
        val first = s.indexOf("{")
        val last = s.lastIndexOf("}")
        if (first >= 0 && last > first) candidates.add(s.substring(first, last+1))
        for (c in candidates) {
            try {
                val el = Json.parseToJsonElement(c.trim())
                val obj = el as? JsonObject ?: continue
                if (obj.containsKey("code")) return obj
            } catch (_: Exception) { }
        }
        return null
    }
    private fun extractFencedJs(s: String): String? {
        val regex = Regex("""```(?:js|javascript)?\s*(.*?)```""", RegexOption.DOT_MATCHES_ALL)
        for (m in regex.findAll(s)) {
            val body = m.groupValues[1].trim()
            if (body.isNotBlank() && hasCreateAsset(body)) return body
        }
        // also try untagged fences that may contain createAsset
        val anyRegex = Regex("""```[^\n]*\n(.*?)```""", RegexOption.DOT_MATCHES_ALL)
        for (m in anyRegex.findAll(s)) {
            val body = m.groupValues[1].trim()
            if (hasCreateAsset(body)) return body
        }
        return null
    }
    private fun hasCreateAsset(code: String): Boolean {
        val stripped = stripCommentsAndStrings(code)
        return Regex("""function\s+createAsset\s*\(""").containsMatchIn(stripped) || Regex("""createAsset\s*=\s*(\(|function)""").containsMatchIn(stripped) || Regex("""(const|let|var)\s+createAsset\s*=""").containsMatchIn(stripped)
    }
    private fun stripCommentsAndStrings(code: String): String {
        // Remove /* */ and // comments, and string contents for detection
        var sb = StringBuilder()
        var i = 0
        var state = 0 // 0 code, 1 line_comment, 2 block_comment, 3 single_quote, 4 double_quote, 5 template
        while (i < code.length) {
            if (state == 0) {
                if (code.startsWith("//", i)) { state = 1; i+=2; continue }
                if (code.startsWith("/*", i)) { state = 2; i+=2; continue }
                if (code[i] == '\'' ) { state = 3; sb.append(code[i]); i++; continue }
                if (code[i] == '"') { state = 4; sb.append(code[i]); i++; continue }
                if (code[i] == '`') { state = 5; sb.append(code[i]); i++; continue }
                sb.append(code[i]); i++
            } else if (state == 1) {
                if (code[i] == '\n') { state = 0; sb.append('\n'); i++ } else i++
            } else if (state == 2) {
                if (code.startsWith("*/", i)) { state = 0; i+=2 } else i++
            } else if (state == 3 || state == 4 || state == 5) {
                val q = when(state){ 3 -> '\''; 4 -> '"'; else -> '`' }
                if (code[i] == '\\' && i+1 < code.length) { sb.append(code[i]); sb.append(code[i+1]); i+=2; continue }
                if (code[i] == q) { state = 0; sb.append(code[i]); i++; continue }
                sb.append(' '); i++
            }
        }
        return sb.toString()
    }
}

data class ValidationResult(val isValid: Boolean, val violations: List<String> = emptyList(), val codeBytes: Int = 0)

object ThreeJsStaticValidator {
    private val FORBIDDEN_EXECUTABLE = listOf(
        "WebGLRenderer","OrbitControls","fetch","XMLHttpRequest","WebSocket","EventSource",
        "localStorage","sessionStorage","indexedDB","innerHTML","outerHTML","ownerDocument","defaultView",
        "postMessage","globalThis","frames","opener","Reflect","Proxy","eval","Function",
        ".constructor",".prototype","__proto__","setTimeout","setInterval","fromCharCode","fromCodePoint",
        "importScripts","Worker","SharedWorker","BroadcastChannel","MessageChannel","sendBeacon",
        "Object.defineProperty","Object.defineProperties","Object.setPrototypeOf","Object.getOwnPropertyDescriptor","Object.getOwnPropertyDescriptors","Object.getPrototypeOf",
        "navigator","history","alert","confirm","prompt"
    )
    private val FORBIDDEN_WINDOW_CHAIN = listOf("window","parent","top","location")

    data class ScanResult(val withoutComments: String, val withoutCommentsOrRegexes: String, val forbiddenCodeView: String, val executableOnly: String, val regexInteriors: List<String>)

    fun scanJavaScript(js: String): ScanResult {
        val withoutComments = StringBuilder()
        val executableOnly = StringBuilder()
        val regexInteriors = mutableListOf<String>()
        var i = 0
        var state = "CODE"
        var templateStack = mutableListOf<Int>() // brace depth for ${}
        var inRegex = false
        var lastSignificant = ""
        while (i < js.length) {
            when (state) {
                "CODE" -> {
                    if (js.startsWith("//", i)) { state = "LINE_COMMENT"; i+=2 }
                    else if (js.startsWith("/*", i)) { state = "BLOCK_COMMENT"; i+=2 }
                    else if (js[i] == '\'' ) { state = "SINGLE_QUOTE"; withoutComments.append(js[i]); executableOnly.append(' '); i++ }
                    else if (js[i] == '"') { state = "DOUBLE_QUOTE"; withoutComments.append(js[i]); executableOnly.append(' '); i++ }
                    else if (js[i] == '`') { state = "TEMPLATE_TEXT"; withoutComments.append(js[i]); executableOnly.append(' '); i++ }
                    else if (js[i] == '/' && i+1 < js.length && (js[i+1] == '/' || js[i+1] == '*')) { /* handled */ withoutComments.append(js[i]); executableOnly.append(js[i]); i++ }
                    else if (js[i] == '/' && isRegexStart(js, i)) { state = "REGEX"; withoutComments.append(js[i]); i++; inRegex = true }
                    else {
                        withoutComments.append(js[i]); executableOnly.append(js[i])
                        if (js[i] != ' ' && js[i] != '\t' && js[i] != '\n') lastSignificant = js[i].toString()
                        i++
                    }
                }
                "LINE_COMMENT" -> {
                    if (js[i] == '\n') { state = "CODE"; withoutComments.append('\n'); executableOnly.append('\n'); i++ } else i++
                }
                "BLOCK_COMMENT" -> {
                    if (js.startsWith("*/", i)) { state = "CODE"; i+=2 } else i++
                }
                "SINGLE_QUOTE", "DOUBLE_QUOTE", "TEMPLATE_TEXT" -> {
                    val quote = when(state){ "SINGLE_QUOTE"->'\''; "DOUBLE_QUOTE"->'"'; else->'`' }
                    if (js[i] == '\\' && i+1 < js.length) { withoutComments.append(js[i]); withoutComments.append(js[i+1]); executableOnly.append(' '); executableOnly.append(' '); i+=2 }
                    else if (state == "TEMPLATE_TEXT" && js.startsWith("\${", i)) { state = "CODE"; withoutComments.append("\${"); executableOnly.append("\${"); i+=2 }
                    else if (js[i] == quote) { state = "CODE"; withoutComments.append(js[i]); executableOnly.append(' '); i++ }
                    else { withoutComments.append(js[i]); executableOnly.append(' '); i++ }
                }
                "REGEX" -> {
                    if (js[i] == '\\' && i+1 < js.length) { withoutComments.append(js[i]); withoutComments.append(js[i+1]); i+=2 }
                    else if (js[i] == '/') { state = "CODE"; withoutComments.append(js[i]); i++; inRegex=false; regexInteriors.add("regex") }
                    else if (js[i] == '\n') { state = "CODE"; withoutComments.append(js[i]); i++ }
                    else { withoutComments.append(js[i]); i++ }
                }
            }
        }
        val without = withoutComments.toString()
        val exec = executableOnly.toString()
        val forbiddenView = without
        return ScanResult(without, without, forbiddenView, exec, regexInteriors)
    }
    private fun isRegexStart(js: String, i: Int): Boolean {
        // Heuristic: regex if previous significant token is = ( , : [ ! & | ? { ; return or start
        var j = i-1
        while (j >= 0 && (js[j] == ' ' || js[j] == '\t' || js[j] == '\n' || js[j] == '\r')) j--
        if (j < 0) return true
        val c = js[j]
        return c in charArrayOf('=', '(', ',', ':', '[', '!', '&', '|', '?', '{', ';', '!')
    }

    fun validate(code: String): ValidationResult {
        if (code.isBlank()) return ValidationResult(false, listOf("empty code"), 0)
        val byteCount = code.toByteArray(Charsets.UTF_8).size
        if (byteCount > ThreeJsContractSpec.MAX_CODE_BYTES) return ValidationResult(false, listOf("code exceeds 256 KiB: " + byteCount), byteCount)
        // raw check data:image
        if (code.contains("data:image/", true)) return ValidationResult(false, listOf("data:image URI is forbidden"), byteCount)
        val scan = scanJavaScript(code)
        val withoutComments = scan.withoutComments
        val executable = scan.executableOnly
        // entry point check on comment-stripped but executable aware (ignore strings/comments fake)
        val hasEntry = Regex("""function\s+createAsset\s*\(""").containsMatchIn(withoutComments) || Regex("""(const|let|var)\s+createAsset\s*=""").containsMatchIn(withoutComments) || Regex("""createAsset\s*=\s*(\(|function)""").containsMatchIn(withoutComments)
        if (!hasEntry) return ValidationResult(false, listOf("missing createAsset(THREE) entry function"), byteCount)

        val violations = mutableListOf<String>()

        // comment-stripped checks: HTML tags, createElementNS, etc
        val commentStripped = withoutComments.lowercase()
        if (commentStripped.contains("<!doctype") || commentStripped.contains("<html") || commentStripped.contains("<script") || commentStripped.contains("<iframe") || commentStripped.contains("<svg")) {
            violations.add("forbidden HTML/SVG tag")
        }
        if (Regex("""document\.createElement\s*\(\s*['\"]((?!canvas)[^'\"]*)['\"]\s*\)""").containsMatchIn(withoutComments)) violations.add("only canvas createElement allowed")
        if (withoutComments.contains("createElementNS")) violations.add("createElementNS forbidden")

        // executable checks
        for (f in FORBIDDEN_EXECUTABLE) {
            if (executable.contains(f)) {
                violations.add("forbidden executable identifier: " + f)
            }
        }
        if (withoutComments.contains("self") && Regex("""(?<![A-Za-z0-9_\$])self(?![A-Za-z0-9_\$])""").containsMatchIn(withoutComments)) {
            // allow `self` as substring inside other words? strict
            // Only flag if bare self reference
            if (Regex("""(?<![A-Za-z0-9_\$])self\b""").containsMatchIn(executable)) violations.add("bare self forbidden")
        }
        // Unicode escapes
        if (withoutComments.contains("\\u") && Regex("""u[0-9a-fA-F]{4}""").containsMatchIn(withoutComments)) violations.add("unicode escape")
        if (withoutComments.contains("\\u{")) violations.add("unicode braced escape")
        // window/parent/top chains — allow locally declared (const/let/var) top/parent/window variables; always block location and undeclared globals
        for (c in FORBIDDEN_WINDOW_CHAIN) {
            if (Regex("""(?<![A-Za-z0-9_\$])""" + c + """(\.|\[)""").containsMatchIn(withoutComments)) {
                val isDeclaredLocal = c != "location" && Regex("""(let|const|var)\s+""" + c + """\b""").containsMatchIn(withoutComments)
                if (!isDeclaredLocal) violations.add(c + " chain forbidden")
            }
        }
        val windowDeclaredLocally = Regex("""(let|const|var)\s+window\b""").containsMatchIn(withoutComments)
        if (Regex("""\b(document|window)\s*\.""").containsMatchIn(withoutComments)) {
            // Allow document.createElement canvas as safe; check if any document. remains after removing canvas usage
            var tmp = executable
            tmp = tmp.replace(Regex("""document\s*\.\s*createElement\s*\(\s*canvas\s*\)"""), "")
            tmp = tmp.replace(Regex("""document\s*\.\s*createElement"""), "")
            if (windowDeclaredLocally) {
                tmp = tmp.replace(Regex("""(?<![A-Za-z0-9_\$])window\s*\.""") , "")
            }
            if (Regex("""(?<![A-Za-z0-9_\$])document\s*\.""").containsMatchIn(tmp) || Regex("""(?<![A-Za-z0-9_\$])window\s*\.""").containsMatchIn(tmp)) {
                violations.add("bare document forbidden")
            }
        }

        // ScopeWalker
        if (ScopeWalker.hasUndeclaredGlobal(withoutComments)) violations.add("undeclared global reference window/parent/top/location")
        if (ScopeWalker.hasPrototypeDestructuring(withoutComments)) violations.add("prototype destructuring forbidden")
        if (ScopeWalker.hasComputedKeyDestructuring(withoutComments)) violations.add("computed-key destructuring forbidden")
        if (ScopeWalker.exceedsNestingDepth(withoutComments, 64)) violations.add("excessive nesting depth")

        // Bracket / collapsed string checks
        if (BracketAnalyzer.hasObfuscatedForbidden(withoutComments)) violations.add("bracket-obfuscated forbidden API")

        // re-run on regex interiors (if any)
        for (r in scan.regexInteriors) {
            if (r.contains("\\u")) violations.add("regex interior unicode escape")
            if (BracketAnalyzer.hasObfuscatedForbidden(r)) violations.add("regex interior bracket obfuscation")
        }

        return ValidationResult(violations.isEmpty(), violations.distinct(), byteCount)
    }
    private fun containsBareDocument(executable: String): Boolean {
        // flag document. unless it's safeDocument or comment
        return Regex("""(?<![A-Za-z0-9_\$])document\s*\.""").containsMatchIn(executable)
    }
}

object ScopeWalker {
    fun hasUndeclaredGlobal(code: String): Boolean {
        // Check for window/parent/top/location references where not declared via let/const/var/param
        val globals = listOf("window","parent","top","location")
        for (g in globals) {
            if (Regex("""(?<![A-Za-z0-9_\$])""" + g + """(\.|\[|\s+[^a-zA-Z0-9_\$])""").containsMatchIn(code)) {
                // check if declared
                val declRegex = Regex("""(let|const|var)\s+""" + g + """\b|function\s+""" + g + """\s*\(|\b""" + g + """\s*=>""")
                if (!declRegex.containsMatchIn(code)) {
                    // Need to ensure it's a real reference, not property name
                    // If contains window as standalone, flag
                    return true
                }
            }
        }
        return false
    }
    fun hasPrototypeDestructuring(code: String): Boolean {
        return Regex("""\.prototype\s*\{""").containsMatchIn(code) || Regex("""\{[^}]*\.prototype[^}]*\}""").containsMatchIn(code)
    }
    fun hasComputedKeyDestructuring(code: String): Boolean {
        return Regex("""\{\s*\[.*\]\s*:""").containsMatchIn(code)
    }
    fun exceedsNestingDepth(code: String, maxDepth: Int): Boolean {
        var depth = 0
        var max = 0
        for (c in code) {
            if (c == '{') { depth++; if (depth > max) max = depth }
            else if (c == '}') depth = maxOf(0, depth-1)
        }
        return max > maxDepth
    }
}

object BracketAnalyzer {
    fun hasObfuscatedForbidden(code: String): Boolean {
        // Detect obj['fe'+'tch'] style and template literal smuggling
        val bracketRegex = Regex("""\[\s*['\"][^'\"]*['\"]\s*(\+\s*['\"][^'\"]*['\"]\s*)*\]""")
        for (m in bracketRegex.findAll(code)) {
            val inside = m.value
            // collapse string parts
            val parts = Regex("""['\"]([^'\"]*)['\"]""").findAll(inside).map { it.groupValues[1] }.joinToString("")
            val lowered = parts.lowercase()
            if (lowered in listOf("fetch","xmlhttprequest","websocket","localstorage","sessionstorage","indexeddb","innerhtml","outerhtml","websocket","fetch","eval","function","worker","prototype","constructor","__proto__","fromcharcode","fromcodepoint","importscripts","sendbeacon","postmessage","globalthis")) return true
            if (lowered.contains("fetch") || lowered.contains("eval") || lowered.contains("innerhtml")) return true
        }
        // collapsed concatenated strings: 'fe' + 'tch'
        val concatRegex = Regex("""['\"]([^'\"]+)['\"]\s*\+\s*['\"]([^'\"]+)['\"]""")
        for (m in concatRegex.findAll(code)) {
            val collapsed = (m.groupValues[1] + m.groupValues[2]).lowercase()
            if (collapsed == "fetch" || collapsed == "xmlhttprequest" || collapsed == "eval") return true
        }
        // hex / unicode/octal inside brackets
        if (Regex("""\\x[0-9a-fA-F]{2}""").containsMatchIn(code)) {
            // if bracket contains hex escapes that decode to forbidden
            if (code.contains("\\x")) return Regex("""\[.*\\x.*\]""").containsMatchIn(code)
        }
        return false
    }
}