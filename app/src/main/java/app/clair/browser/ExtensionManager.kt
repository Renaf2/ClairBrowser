package app.clair.browser

import android.content.Context
import android.util.Log
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * Installe uBlock Origin comme extension INTÉGRÉE à l'application (assets/ublock/) :
 * pas de store, pas de compte, pas de téléchargement à l'exécution.
 * Les extensions intégrées ne passent pas par la vérification de signature de Firefox ;
 * l'application embarque donc exactement le code que vous avez placé dans assets/ublock/.
 */
class ExtensionManager(
    private val context: Context,
    private val runtime: GeckoRuntime,
    private val host: Host
) {
    interface Host {
        /** Affiche la session de popup de l'extension (interface de uBlock Origin). */
        fun showPopup(popup: GeckoSession)
        /** Charge une page (options de l'extension) dans l'onglet courant. */
        fun openInCurrentTab(url: String)
        fun onUblockMissing()
        fun onUblockReady()
    }

    var extension: WebExtension? = null
        private set

    /** L'onglet affiché : à déclarer à l'extension, sinon son popup ne trouve pas d'onglet actif. */
    var tabSession: GeckoSession? = null

    private var defaultAction: WebExtension.Action? = null

    /** Texte du badge (nombre d'éléments bloqués) tel que l'affiche uBlock Origin. */
    val badgeText: String?
        get() = defaultAction?.badgeText

    private val actionDelegate = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(
            extension: WebExtension,
            session: GeckoSession?,
            action: WebExtension.Action
        ) {
            // Action propre à l'onglet, sinon action par défaut.
            defaultAction = defaultAction?.let { action.withDefault(it) } ?: action
        }

        override fun onTogglePopup(
            extension: WebExtension,
            action: WebExtension.Action
        ): GeckoResult<GeckoSession>? = openPopup()

        override fun onOpenPopup(
            extension: WebExtension,
            action: WebExtension.Action
        ): GeckoResult<GeckoSession>? = openPopup()
    }

    private val tabDelegate = object : WebExtension.TabDelegate {
        /** uBlock Origin ouvre son tableau de bord via tabs.create : on l'affiche dans l'onglet courant. */
        override fun onNewTab(
            source: WebExtension,
            createDetails: WebExtension.CreateTabDetails
        ): GeckoResult<GeckoSession>? {
            createDetails.url?.let { host.openInCurrentTab(it) }
            return null
        }

        override fun onOpenOptionsPage(source: WebExtension) {
            source.metaData.optionsPageUrl?.let { host.openInCurrentTab(it) }
        }
    }

    private fun openPopup(): GeckoResult<GeckoSession> {
        val popup = GeckoSession()
        // Contournement du bug 1758212 : un ContentDelegate doit exister avant l'ouverture.
        popup.setContentDelegate(object : GeckoSession.ContentDelegate {})
        popup.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                Log.i(TAG, "popup : chargement de $url")
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                Log.i(TAG, "popup : chargement terminé, succès=$success")
            }
        })
        // La session doit être ouverte AVANT d'être rendue au moteur, qui y charge alors le popup.
        popup.open(runtime)
        popup.setActive(true)
        popup.setFocused(true)
        host.showPopup(popup)
        return GeckoResult.fromValue(popup)
    }

    fun install() {
        val present = try {
            context.assets.list(ASSET_DIR)?.contains("manifest.json") == true
        } catch (e: Exception) {
            false
        }
        if (!present) {
            Log.e(TAG, "assets/$ASSET_DIR/manifest.json introuvable dans l'APK")
            host.onUblockMissing()
            return
        }

        val controller = runtime.webExtensionController
        // Installation silencieuse : l'extension est celle de l'application, pas une extension tierce.
        controller.setPromptDelegate(object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<out String>,
                origins: Array<out String>,
                dataCollectionPermissions: Array<out String>
            ): GeckoResult<WebExtension.PermissionPromptResponse>? =
                GeckoResult.fromValue(WebExtension.PermissionPromptResponse(true, false, false))
        })

        controller.ensureBuiltIn("resource://android/assets/$ASSET_DIR/", EXTENSION_ID).accept(
            { ext ->
                if (ext != null) {
                    ext.setActionDelegate(actionDelegate)
                    ext.setTabDelegate(tabDelegate)
                    extension = ext
                    tabSession?.let { tab ->
                        tab.webExtensionController.setTabDelegate(ext, object : WebExtension.SessionTabDelegate {})
                        runtime.webExtensionController.setTabActive(tab, true)
                        Log.i(TAG, "onglet déclaré à l'extension")
                    }
                    Log.i(TAG, "uBlock Origin chargé")
                    host.onUblockReady()
                }
            },
            { error ->
                Log.e(TAG, "ensureBuiltIn a échoué", error)
                host.onUblockMissing()
            }
        )
    }

    /** À appeler quand l'onglet affiché change (ici : une seule session). */
    fun setActiveTab(session: GeckoSession, active: Boolean) {
        if (ClairApp.SKIP_EXTENSION) return
        runtime.webExtensionController.setTabActive(session, active)
    }

    /** Équivalent d'un clic sur l'icône uBlock Origin : ouvre son popup. */
    fun clickToolbarIcon(): Boolean {
        val action = defaultAction ?: return false
        action.click()
        return true
    }

    private companion object {
        const val TAG = "ClairUBO"
        const val ASSET_DIR = "ublock"
        const val EXTENSION_ID = "uBlock0@raymondhill.net"
    }
}
