package com.abumuadh.videohunter

import androidx.lifecycle.SavedStateHandle

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

class HomePaparazziTest {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6,
        theme = "android:Theme.Material.NoActionBar",
    )

    @Test
    fun homeScreen() {
        paparazzi.snapshot { VideoHunterApp(DownloadViewModel(SavedStateHandle())) }
    }
}
