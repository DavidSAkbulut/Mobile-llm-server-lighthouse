package io.github.davidsakbulut.lighthouse

import android.app.Application

class LighthouseApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

val android.content.Context.appContainer: AppContainer
    get() = (applicationContext as LighthouseApplication).container
