package com.fgm.downloader

import android.app.Application
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException

class FGMApp : Application() {
    companion object {
        var isEngineReady = false
            private set
        var initError: String? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        try {
            YoutubeDL.getInstance().init(this)
            FFmpeg.getInstance().init(this)
            isEngineReady = true
        } catch (e: YoutubeDLException) {
            initError = e.message ?: "Errore inizializzazione motore"
            Log.e("FGMDownloader", "Init failed", e)
        }
    }
}
