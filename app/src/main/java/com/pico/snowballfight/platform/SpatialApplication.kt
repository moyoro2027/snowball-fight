package com.pico.snowballfight.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.snowballfight.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}
