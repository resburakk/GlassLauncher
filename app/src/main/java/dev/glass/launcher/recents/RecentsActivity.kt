package dev.glass.launcher.recents

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import dev.glass.launcher.HighRefresh
import dev.glass.launcher.LauncherApp

/**
 * Alttan kaydırmayla açılan Glass son kullanılanlar ekranı. Launcher'dan ayrı, hafif bir pencere: launcher öne
 * getirildiğinde Android önce onun son kaydedilmiş görüntüsünü (net ana ekran) 0,7–1 sn gösteriyordu; bu pencerenin
 * önceki görüntüsü yok. Arkasında bulanık duvar kâğıdı + karartma (Honor gibi).
 */
class RecentsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        HighRefresh.apply(this)
        val repo = (application as LauncherApp).wallpaperRepository
        setContent {
            val bd by produceState<dev.glass.launcher.data.Blurred?>(null) { value = runCatching { repo.loadBlurred() }.getOrNull() }
            Box(Modifier.fillMaxSize()) {
                bd?.let { Image(it.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (bd != null) 0.40f else 0.55f)))
                RecentsScreen(onClose = { goHome() }, onLaunched = { finishQuiet() }, standalone = true)
            }
        }
    }

    private fun finishQuiet() {
        if (isFinishing) return
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    /** Boşluğa dokunma / geri / hepsini kapat: ana ekrana dön. */
    private fun goHome() {
        if (isFinishing) return
        runCatching {
            startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        finishQuiet()
    }

    override fun onStop() {
        super.onStop()
        // Başka bir yere geçildiyse (ör. ana ekran tuşu) pencere arkada kalmasın.
        finishQuiet()
    }
}
