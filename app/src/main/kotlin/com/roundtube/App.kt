package com.roundtube

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.util.Locale

class App : Application(), ImageLoaderFactory {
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

    /**
     * Pictures come through [Net.client], like everything else. One that was
     * loaded before is shown from the device however old it is: without that,
     * most pictures would be missing with no connection and in offline mode.
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(Net.client)
        .respectCacheHeaders(false)
        .build()
}
