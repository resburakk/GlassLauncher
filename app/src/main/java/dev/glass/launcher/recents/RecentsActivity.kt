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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
            // Önbellekteki bulanık arka plan ilk karede çizilir (launcher öne gelince hazırlanır). Yoksa yüklenir.
            val bd by produceState(RecentTasks.cachedBlur) {
                if (value == null) value = runCatching { repo.loadBlurred() }.getOrNull()?.also { RecentTasks.cachedBlur = it }
            }
            var hidden by remember { mutableStateOf(false) }
            // Uygulama açıldı: pencere hiçbir şey çizmez (tema duvar kâğıdı gösteren saydam pencere), kapanırken
            // uygulamanın üstünde küçülen kart görünmez.
            if (!hidden) Box(Modifier.fillMaxSize()) {
                bd?.let { Image(it.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (bd != null) 0.40f else 0.55f)))
                RecentsScreen(onClose = { goHome() }, onLaunched = { finishQuiet() }, standalone = true, onHide = { hidden = true })
            }
        }
    }

    private fun finishQuiet() {
        if (isFinishing) return
        finish()
        if (android.os.Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        // Görev sırası değişti: bir sonraki açılış için listeyi ve görüntüleri tazele.
        RecentTasks.prefetch(applicationContext)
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
