package com.autorep.app

import android.app.Application
import com.autorep.app.ai.AiPolisherClient
import com.autorep.app.data.AppDatabase
import com.autorep.app.data.AssetStorageManager
import com.autorep.app.data.PackRepository
import com.autorep.app.data.SecureSettingsRepository
import com.autorep.app.engine.IcebreakerSendEngine
import com.autorep.app.overlay.OverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AutorepApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: AppDatabase by lazy { AppDatabase.getInstance(this) }
    val assetStorage: AssetStorageManager by lazy { AssetStorageManager(this) }
    val settingsRepository: SecureSettingsRepository by lazy { SecureSettingsRepository(this) }
    val packRepository: PackRepository by lazy {
        PackRepository(database.packDao(), assetStorage)
    }
    val aiPolisherClient: AiPolisherClient by lazy { AiPolisherClient() }
    val sendEngine: IcebreakerSendEngine by lazy {
        IcebreakerSendEngine(settingsRepository)
    }
    val overlayController: OverlayController by lazy {
        OverlayController(
            appContext = this,
            packRepository = packRepository,
            settingsRepository = settingsRepository,
            sendEngine = sendEngine,
            aiPolisherClient = aiPolisherClient
        )
    }

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            packRepository.ensureSeedPacksIfEmpty()
        }
    }
}
