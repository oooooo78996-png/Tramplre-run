package com.example.deviceagent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.google.firebase.database.FirebaseDatabase

class SmsReceiver : BroadcastReceiver() {

    private val dbUrl = "https://chjejsj-default-rtdb.firebaseio.com/"
    private val deviceId = "device_01"

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val sender = messages[0].originatingAddress ?: "Unknown"
        val body = messages.joinToString(separator = "") { it.messageBody ?: "" }
        val timestamp = System.currentTimeMillis()

        val dbRef = FirebaseDatabase.getInstance(dbUrl)
            .getReference("devices/$deviceId/sms")
            .push()

        val payload = mapOf(
            "sender" to sender,
            "body" to body,
            "timestamp" to timestamp
        )

        dbRef.setValue(payload)
    }
}
