package com.misura.phone.spotify

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import com.misura.phone.MisuraGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Spotify's redirect after the owner signs in. Only [SpotifyAuth.handle] decides what counts; this screen shows the outcome and closes. */
class SpotifyCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data ?: run { finish(); return }
        MisuraGraph.scope.launch {
            val result = MisuraGraph.spotify.handle(uri)
            withContext(Dispatchers.Main) {
                Toast.makeText(applicationContext, if (result.isSuccess) "Spotify connected." else "Spotify not connected: ${result.exceptionOrNull()?.message ?: "try again"}", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }
}
