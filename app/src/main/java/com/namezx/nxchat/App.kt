package com.namezx.nxchat

import android.app.Application
import com.namezx.nxchat.data.LocationOptions

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // 国家/地区清单首次计算要加载系统的本地化地区名并排序；进程一启动就在后台预热，
        // 打开设置页时直接取缓存，不把这次计算压在界面线程上。
        LocationOptions.warmRegionOptions()
    }
}
