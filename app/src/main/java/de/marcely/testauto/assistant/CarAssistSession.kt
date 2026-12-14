package de.marcely.testauto.assistant

import android.content.Context
import android.os.Bundle
import android.service.voice.VoiceInteractionSession

/**
 * One call of the assistant. It has no window of its own: the Android Auto style screen is an
 * activity ([AssistantActivity]), so that it can be shown on any display, and this session only
 * starts it and steps aside.
 */
class CarAssistSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        AssistantController.invoke(context, showFlags)
        hide()
    }
}
