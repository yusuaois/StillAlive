package com.yusuaois.stillalive.core.runtime

import com.yusuaois.stillalive.core.model.id.PluginId
import com.yusuaois.stillalive.core.pluginhost.SettingsStore
import com.yusuaois.stillalive.core.sensing.pipeline.RecognitionSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The live pipeline's view of the core settings: the personal sitting threshold of a calibration and the cap of
 * presumed sitting. Follows the store, so a new calibration or cap applies from the next window on.
 */
class StoredRecognitionSettings(store: SettingsStore, scope: CoroutineScope) : RecognitionSettings {
    @Volatile override var sitThreshold: Double? = null
        private set

    @Volatile override var presumedCapMs: Long = CoreDefaults.PRESUMED_SITTING_CAP.inWholeMilliseconds
        private set

    init {
        scope.launch {
            store.observe(PluginId.CORE).collect { stored ->
                sitThreshold = CoreSettings.calibration(stored)?.sitThreshold
                presumedCapMs = CoreSettings.presumedSittingCapMs(stored)
            }
        }
    }
}
