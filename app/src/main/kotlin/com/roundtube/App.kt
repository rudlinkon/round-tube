package com.roundtube

import android.app.Application
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.util.Locale

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Net.init(this)
        Store.init(this)
        Downloads.init(this)
        Update.init(this)
        // The device's country decides which regional feeds YouTube returns.
        val country = Locale.getDefault().country
            .takeIf { it.length == 2 }?.let(::ContentCountry) ?: ContentCountry.DEFAULT
        NewPipe.init(OkHttpDownloader(), Localization.DEFAULT, country)
    }
}
