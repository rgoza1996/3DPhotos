package com.threedphotos.app.di
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
interface AppContainer {
    val appScope: CoroutineScope
    val json: Json
}
class DefaultAppContainer(private val context: Context) : AppContainer {
    override val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
}
