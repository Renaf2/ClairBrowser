package app.clair.browser

import android.app.Application
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

class ClairApp : Application() {

    /** Un seul GeckoRuntime par processus. */
    lateinit var runtime: GeckoRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        // Android exécute onCreate() dans CHAQUE processus de l'application, y compris les
        // processus enfants de Gecko (:tab, :gpu...). Le moteur ne doit être créé que dans le principal.
        if (getProcessName() != packageName) return
        PreferenceManager.setDefaultValues(this, R.xml.preferences, false)
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        AppCompatDelegate.setDefaultNightMode(Prefs.nightMode(prefs.getString(Prefs.THEME, "system")))

        val settings = if (SAFE_MODE) {
            Log.w("Clair", "SAFE_MODE actif : réglages Gecko par défaut")
            GeckoRuntimeSettings.Builder().consoleOutput(true).build()
        } else {
            fullSettings()
        }

        runtime = GeckoRuntime.create(this, settings)
    }

    private fun fullSettings(): GeckoRuntimeSettings =
        GeckoRuntimeSettings.Builder()
            .consoleOutput(true)                      // erreurs JavaScript des pages/extensions dans Logcat (diagnostic)
            .remoteDebuggingEnabled(false)
            .aboutConfigEnabled(false)
            .globalPrivacyControlEnabled(true)        // en-tête Sec-GPC
            .loginAutofillEnabled(false)              // pas de gestionnaire de mots de passe
            .contentBlocking(
                ContentBlocking.Settings.Builder()
                    .antiTracking(ContentBlocking.AntiTracking.STRICT)
                    .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
                    .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY)
                    .safeBrowsing(ContentBlocking.SafeBrowsing.NONE) // pas d'appel à Google
                    .build()
            )
            .build()

    companion object {
        /**
         * true  = réglages Gecko par défaut (pour diagnostiquer un plantage du moteur).
         * false = réglages de confidentialité complets de Clair.
         */
        const val SAFE_MODE = false

        /** true = n'installe pas uBlock Origin (pour savoir si l'extension fait planter le moteur). */
        const val SKIP_EXTENSION = false
    }
}
