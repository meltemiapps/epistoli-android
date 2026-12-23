package com.meltemiapps.epistoli

import android.app.Application
import android.os.Bundle
import android.os.StrictMode
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.meltemiapps.epistoli.ui.App
import com.meltemiapps.epistoli.ui.Appearance
import com.meltemiapps.epistoli.ui.AttachmentViewer
import com.meltemiapps.epistoli.ui.Router
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EpistoliApp : Application() {
    val model by lazy { AppModel(this) }
    val appearance by lazy { Appearance(this) }
    val router = Router()

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) TestHooks.strictMode()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        val app = application as EpistoliApp
        setContent { Box(Modifier.semantics { testTagsAsResourceId = true }) { App(app.model, app.appearance, app.router) } }
        lifecycleScope.launch {
            app.appearance.load()
            TestHooks.beforeOpen(intent, app)
            app.model.open()
            repeatOnLifecycle(Lifecycle.State.STARTED) { app.model.receiveWhileVisible() }
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch(Dispatchers.IO) { AttachmentViewer.cleanUp(applicationContext) }
    }
}
