package org.scytale.app

import android.app.Application
import org.scytale.app.bridge.ScytaleRepository

class ScytaleApp : Application() {

    lateinit var repository: ScytaleRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = ScytaleRepository(this)
        repository.initializeAsync()
    }
}
