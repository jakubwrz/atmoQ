package com.atmoq.workshop

import android.app.Application
import com.atmoq.workshop.alerts.AlertNotificationManager
import com.atmoq.workshop.alerts.VibrationAlertManager
import com.atmoq.workshop.data.AtmoQRepository
import com.atmoq.workshop.data.BleProvisioningManager
import com.atmoq.workshop.data.SettingsStore
import com.atmoq.workshop.data.UnoQApiClient

class AtmoQApplication : Application() {

    lateinit var settingsStore: SettingsStore
        private set
    lateinit var bleManager: BleProvisioningManager
        private set
    lateinit var vibrationManager: VibrationAlertManager
        private set
    lateinit var notificationManager: AlertNotificationManager
        private set
    lateinit var repository: AtmoQRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        bleManager = BleProvisioningManager(this)
        vibrationManager = VibrationAlertManager(this)
        notificationManager = AlertNotificationManager(this)
        repository = AtmoQRepository(
            context = this,
            settingsStore = settingsStore,
            apiClient = UnoQApiClient(),
            bleManager = bleManager,
            vibrationManager = vibrationManager,
            notificationManager = notificationManager
        )
    }
}
