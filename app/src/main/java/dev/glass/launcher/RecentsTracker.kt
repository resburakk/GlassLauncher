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

    /** Erişilebilirlik hizmeti: öne gelen pencerenin paketi (launcher'ın kendisi hariç). */
    fun windowChanged(pkg: String, ownPkg: String) {
        if (pkg == ownPkg || pkg.contains("systemui", ignoreCase = true)) return
        lastPkg = pkg
        lastAt = SystemClock.uptimeMillis()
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
