package app.clair.browser

import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.StorageController

object DataCleaner {
    /** Efface cookies, caches, stockage des sites, permissions. */
    fun clearAll(runtime: GeckoRuntime): GeckoResult<Void> =
        runtime.storageController.clearData(StorageController.ClearFlags.ALL)
}
