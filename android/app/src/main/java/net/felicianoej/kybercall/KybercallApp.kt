package net.felicianoej.kybercall

import android.app.Application
import net.felicianoej.kybercall.bridge.KybercallRepository

class KybercallApp : Application() {

    lateinit var repository: KybercallRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = KybercallRepository(this)
        repository.initializeAsync()
    }
}
