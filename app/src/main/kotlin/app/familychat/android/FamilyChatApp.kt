package app.familychat.android

import android.app.Application
import android.content.Context
import android.content.res.Configuration

class FamilyChatApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    /** The language may be another one now: notifications and what Android's settings call their kinds follow. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.onPhoneChanged(this)
    }

    override fun onCreate() {
        super.onCreate()
        AppLanguage.onAppStart(this)
        container = AppContainer(this)
    }
}
