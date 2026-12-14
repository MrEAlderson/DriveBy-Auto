package de.marcely.testauto.assistant

import android.service.voice.VoiceInteractionService

/**
 * What makes this app the phone's digital assistant: the system keeps it bound while it is the
 * chosen one, and starts a [CarAssistSession] whenever the user calls the assistant (power
 * button, navigation gesture, steering wheel key, or "Hey Google"-style triggers of the device).
 * The assistant that then answers is the Google app's, shown in Android Auto's way
 * ([AssistantController]).
 */
class CarAssistService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        AssistantRegistration.ready = true
    }

    override fun onShutdown() {
        AssistantRegistration.ready = false
        super.onShutdown()
    }
}
