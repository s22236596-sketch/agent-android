package com.agent.app

import android.app.Application
import android.content.ComponentCallbacks2

class AgentApp : Application() {
    lateinit var db: Db
    lateinit var llm: Llm
    lateinit var models: Models
    lateinit var generator: Generator

    override fun onCreate() {
        super.onCreate()
        db = Db(this).also { it.recover() }
        llm = Llm(this)
        models = Models(this)
        generator = Generator(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Free the model only when the app is far in the background; active generation holds a foreground service.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !generator.busy) llm.unload()
    }
}
