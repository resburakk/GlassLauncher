package dev.glass.launcher.ui

import androidx.compose.ui.text.TextStyle

import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.glass.launcher.R

/**
 * Uygulama yazı tipi: Inter (SIL Open Font License 1.1).
 * iOS 26'nın SF Pro fontu Apple lisansı gereği Apple dışı platformlarda dağıtılamaz; Inter, SF Pro'ya
 * biçim ve ölçü olarak en yakın açık lisanslı yazı tipidir. Değişken font tek dosyadan tüm ağırlıkları verir.
 */
/**
 * Kullanıcının telefondan seçtiği yazı tipi dosyaları (ör. SF Pro). Ayarlar > Görünüm > Yazı tipi.
 * Dosyalar filesDir/fonts altına kopyalanır; ağırlık dosya adından anlaşılır (Thin…Black) ya da tek dosya
 * değişken yazı tipiyse bütün ağırlıklar ondan üretilir. Seçilen yazı tipi tüm launcher'da kullanılır.
 */
object UserFont {
    var family by mutableStateOf<FontFamily?>(null)
        private set
    private var loadedKey: String? = null

    fun weightOf(name: String): Int {
        val n = name.lowercase()
        return when {
            "ultralight" in n || "extralight" in n -> 200
            "thin" in n -> 100
            "light" in n -> 300
            "semibold" in n || "demibold" in n -> 600
            "extrabold" in n || "heavy" in n -> 800
            "black" in n -> 900
            "bold" in n -> 700
            "medium" in n -> 500
            else -> 400
        }
    }

    /** [spec]: virgülle ayrılmış dosya adları (filesDir/fonts içinde). Boşsa yerleşik Inter. */
    @OptIn(ExperimentalTextApi::class)
    fun load(ctx: android.content.Context, spec: String) {
        if (spec == loadedKey) return
        loadedKey = spec
        val files = spec.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            .map { java.io.File(java.io.File(ctx.filesDir, "fonts"), it) }.filter { it.exists() && it.length() > 0 }
        family = if (files.isEmpty()) null else runCatching {
            // İtalik dosyalar alınmaz (launcher'da italik yazı yok).
            val upright = files.filter { "italic" !in it.name.lowercase() }.ifEmpty { files }
            val fonts = if (upright.size == 1) {
                // Tek dosya: değişken yazı tipi olabilir; her ağırlık aynı dosyadan (değişken değilse aynı görünür).
                listOf(100, 200, 300, 400, 500, 600, 700, 800, 900).map { w ->
                    Font(upright[0], weight = FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
                }
            } else upright.map { f -> Font(f, weight = FontWeight(weightOf(f.name))) }
            FontFamily(fonts)
        }.getOrNull()
    }
}

/** Uygulama yazı tipi: kullanıcı bir yazı tipi seçtiyse o (ör. SF Pro), yoksa Inter. */
val AppFont: FontFamily get() = UserFont.family ?: InterFont

@OptIn(ExperimentalTextApi::class)
val InterFont: FontFamily = FontFamily(
    listOf(300, 400, 500, 600, 700).map { w ->
        Font(
            R.font.inter,
            weight = FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(w)),
        )
    }
)

/**
 * iOS 26 ana ekran yazılarının altındaki gölge: koyu ama dağınık ve belirsiz
 * (keskin bir kenar oluşturmaz; açık duvar kâğıtlarında okunurluğu korur).
 */
val IosTextShadow: Shadow
    get() = if (!TextShadowConfig.enabled || HomeInk.light) Shadow.None else Shadow(
        color = Color.Black.copy(alpha = TextShadowConfig.strength),
        offset = Offset(0f, 2f * TextShadowConfig.spread.coerceAtMost(1.5f)),
        blurRadius = 12f * TextShadowConfig.spread,
    )

/**
 * Duvar kâğıdı açık renkliyse (koyu yazıyı destekliyorsa) ana ekrandaki uygulama ve widget adları ile "Ara" düğmesi
 * iOS'taki gibi koyu olur, gölgesiz. Duvar kâğıdı değişince kendiliğinden güncellenir.
 */
object HomeInk {
    var light by mutableStateOf(false)
    /**
     * Duvar kâğıdının GERÇEK ortalama parlaklığından verilen karar (görüntü okunabiliyorsa). Android'in "koyu yazıya
     * uygun" işareti ve baskın renkleri bazı duvar kâğıtlarında (mavi, açık turkuaz bölgeli) yanıltıcıydı.
     */
    var measured by mutableStateOf<Boolean?>(null)

    /** Görüntünün ekranda görünen (ortadan kırpılmış) kısmının ortalama göreli parlaklığı (0..1). */
    fun meanLuminance(b: android.graphics.Bitmap, screenW: Int, screenH: Int): Float {
        val sw = screenW.coerceAtLeast(1).toFloat(); val sh = screenH.coerceAtLeast(1).toFloat()
        val scale = maxOf(sw / b.width, sh / b.height)
        val cw = (sw / scale).toInt().coerceIn(1, b.width); val ch = (sh / scale).toInt().coerceIn(1, b.height)
        val cx = (b.width - cw) / 2; val cy = (b.height - ch) / 2
        val src = if (b.config == android.graphics.Bitmap.Config.HARDWARE) b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else b
        val small = android.graphics.Bitmap.createScaledBitmap(android.graphics.Bitmap.createBitmap(src, cx, cy, cw, ch), 24, 48, true)
        val px = IntArray(24 * 48); small.getPixels(px, 0, 24, 0, 0, 24, 48)
        fun lin(v: Int): Double { val c = v / 255.0; return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        var sum = 0.0
        for (p in px) sum += 0.2126 * lin((p shr 16) and 255) + 0.7152 * lin((p shr 8) and 255) + 0.0722 * lin(p and 255)
        return (sum / px.size).toFloat()
    }
    val label = Color(0xF0242426)
    val soft = Color(0xB3242426)
}

/**
 * Duvar kâğıdı üstündeki yazı/simge rengi (ana ekran, klasör, Uygulama Arşivi, arama, widget sayfası): açık duvar
 * kâğıdında beyaz tonlar aynı saydamlıkta koyu griye çevrilir. Diğer renkler (kırmızı, mavi) değişmez.
 */
internal fun ink(c: Color): Color =
    if (HomeInk.light && c.red > 0.85f && c.green > 0.85f && c.blue > 0.85f) Color(0.141f, 0.141f, 0.149f, c.alpha) else c

/** Ana ekran (duvar kâğıdı üstü) etiket stili: açık duvar kâğıdında koyu, gölgesiz. */
internal fun TextStyle.onWallpaper(): TextStyle = if (HomeInk.light) copy(color = HomeInk.label, shadow = Shadow.None) else this

/** Yazı gölgesi ayarları (ayarlardan güncellenir; okuyan yazılar otomatik yenilenir). */
object TextShadowConfig {
    var enabled by mutableStateOf(false)
    var strength by mutableFloatStateOf(0.35f)
    var spread by mutableFloatStateOf(1f)
}

/** Ayardaki kalınlık değerini (300–700) en yakın font kalınlığına yuvarlar. */
fun fontWeightOf(w: Float): FontWeight = FontWeight(((w / 100f).roundToInt() * 100).coerceIn(100, 900))

/** Ayar ekranında kalınlık adı. */
fun fontWeightName(w: Float): String = when (((w / 100f).roundToInt() * 100)) {
    300 -> "İnce"
    400 -> "Normal"
    500 -> "Orta"
    600 -> "Yarı kalın"
    else -> "Kalın"
}
