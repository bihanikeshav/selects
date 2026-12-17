package app.selects.mobile

import android.app.Application

/** Starts before any screen or background job, so an error in either is noted. */
class SelectsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        LastCrash.watch(this)
    }
}
