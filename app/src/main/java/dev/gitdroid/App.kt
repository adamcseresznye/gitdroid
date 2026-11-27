package dev.gitdroid

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // JGit looks for a home directory, which Android does not provide.
        System.setProperty("user.home", filesDir.path)
    }
}
