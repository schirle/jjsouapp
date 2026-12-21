package com.jjsou.app

import android.app.Application

class JjApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Stats.init(this)
        // Microsoft Clarity：APP 端会话录制 / 热图 / 漏斗（APP 统计）
        ClarityTracker.init(this, Stats.did())
    }
}
