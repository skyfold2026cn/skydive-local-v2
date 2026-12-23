package com.example.skydivelocal

import android.os.Handler
import android.os.Looper

object AgentBus {
    @Volatile
    var state: String = "空闲"

    var listener: ((String) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    fun updateState(value: String) {
        state = value
        mainHandler.post {
            listener?.invoke(value)
        }
    }
}
