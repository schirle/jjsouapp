package com.jjsou.app

import android.app.Application
import com.yandex.metrica.YandexMetrica
import com.yandex.metrica.YandexMetricaConfig

class JjApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // AppMetrica 统计
        val config = YandexMetricaConfig.newConfigBuilder("458bbd0a-7579-416d-a6be-5a8a827e3046")
            .withLogs()
            .build()
        YandexMetrica.activate(this, config)
        YandexMetrica.enableActivityAutoTracking(this)
    }
}
