package com.threedphotos.app
import android.app.Application
import com.threedphotos.app.di.DefaultAppContainer
class ThreeDPhotosApplication : Application() {
    lateinit var container: DefaultAppContainer
    override fun onCreate() {
        super.onCreate()
        container = DefaultAppContainer(applicationContext)
    }
}
