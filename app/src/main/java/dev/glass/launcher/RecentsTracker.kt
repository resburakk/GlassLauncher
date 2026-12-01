package dev.glass.launcher

import android.content.ComponentName
import android.content.res.Resources
import android.os.SystemClock

/**
 * Ana ekrana son kullanılanlar ekranından mı dönüldü? Android 11+'da son kullanılanlar ekranını telefonun kendi
 * launcher'ı (Honor'da Honor launcher'ı) sağlar. Erişilebilirlik hizmeti öndeki pencerenin paketini bildirir; launcher
 * öne gelmeden hemen önceki pencere bu paketse dönüş son kullanılanlardan yapılmıştır.
 *
 * Böyle dönüşte bizim "uygulamadan dönüş" kartı ve simge belirme animasyonu oynatılmaz: Honor'un kart animasyonu zaten
 * oynadı, ikisi arka arkaya gelince geçiş kopuk ve takılıyor gibi görünüyordu. Bunun yerine tek bir hareket oynar
 * (ana ekran hafif büyük ve bulanıktan netleşerek yerine oturur, Honor launcher'ındaki gibi).
 */
object RecentsTracker {
    @Volatile private var lastPkg: String? = null
    @Volatile private var lastAt = 0L

    /** Sistemin son kullanılanlar sağlayıcısının paketi (ör. com.hihonor.android.launcher). */
    val recentsPkg: String? by lazy {
        runCatching {
            val id = Resources.getSystem().getIdentifier("config_recentsComponentName", "string", "android")
            if (id == 0) null else ComponentName.unflattenFromString(Resources.getSystem().getString(id))?.packageName
        }.getOrNull()
    }

    /**
     * Alttan kaydırınca açılan telefonun son kullanılanlar ekranı yerine Glass ekranı (HomeScreen ayarlardan yazar).
     * Sistem hareketi rootsuz launcher'a yönlendirilemiyor; telefonun ekranı öne geldiği an (erişilebilirlik olayı)
     * launcher öne getirilip kendi ekranı açılır. Telefonun ekranı bir anlığına görünür.
     */
    @Volatile var hijack = false
    /** Glass son kullanılanlar ekranı açık mı (önbellek hazırlığı için). */
    @Volatile var ownEnabled = false
    @Volatile private var lastHijack = 0L
    const val EXTRA_OPEN_RECENTS = "dev.glass.launcher.OPEN_RECENTS"

    /** Erişilebilirlik hizmeti: öne gelen pencerenin paketi (launcher'ın kendisi hariç). */
    fun windowChanged(ctx: android.content.Context, pkg: String) {
        if (pkg == ctx.packageName || pkg.contains("systemui", ignoreCase = true)) return
        lastPkg = pkg
        lastAt = SystemClock.uptimeMillis()
        val rp = recentsPkg ?: return
        if (hijack && pkg == rp && lastAt - lastHijack > 1200 && dev.glass.launcher.recents.RecentTasks.ready()) {
            lastHijack = lastAt
            lastPkg = null
            runCatching {
                // Launcher değil ayrı hafif pencere: launcher öne gelirken Android önce son ana ekran görüntüsünü
                // gösteriyordu (0,7–1 sn net ana ekran).
                ctx.startActivity(
                    android.content.Intent(ctx, dev.glass.launcher.recents.RecentsActivity::class.java)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
            }.onFailure { android.util.Log.w("GlassRecents", "launcher öne getirilemedi: ${it.message}") }
        }
    }

    /** Launcher öne gelirken çağrılır: hemen önceki pencere son kullanılanlar ekranıysa true (bir kez). */
    fun consumeFromRecents(): Boolean {
        val p = lastPkg
        val rp = recentsPkg
        val hit = p != null && (if (rp != null) p == rp else p.contains("launcher", ignoreCase = true))
        val age = SystemClock.uptimeMillis() - lastAt
        val fresh = age < 15_000L
        lastDiag = "önceki pencere: ${p ?: "bilinmiyor (erişilebilirlik olayı gelmedi)"}" +
            (if (p != null) " (${age} ms önce)" else "") + ", son kullanılanlar sağlayıcısı: ${rp ?: "?"}"
        lastPkg = null
        return hit && fresh
    }

    /** Tanı (Ayarlar > Performans): son dönüşte görülen önceki pencere. */
    @Volatile var lastDiag: String = ""
}
