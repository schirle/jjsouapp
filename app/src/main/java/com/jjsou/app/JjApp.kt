package com.jjsou.app

import android.app.Application

class JjApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Stats.init(this)
    }
}
