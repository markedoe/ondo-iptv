package com.markedoe.ondo.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.markedoe.ondo.player.CardStorage
import com.markedoe.ondo.player.ExternalReserve
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

/**
 * What the device has for the films' reserve (Settings, Player), looked up in the background, and again when a card comes
 * or goes; null until known. What a film stopped short left on the card is erased on the way.
 */
@Composable
internal fun rememberCardStorage(): CardStorage? {
    val context = LocalContext.current.applicationContext
    val storage by produceState<CardStorage?>(null, context) {
        val changes = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                changes.trySend(Unit)
            }
        }
        val moves = IntentFilter().apply {
            listOf(Intent.ACTION_MEDIA_MOUNTED, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL).forEach(::addAction)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(context, receiver, moves, ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            for (change in changes) {
                value = withContext(Dispatchers.IO) { ExternalReserve.storage(context).also { ExternalReserve.sweep(context) } }
            }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
    return storage
}
