package dev.glass.launcher.ui

import androidx.compose.ui.graphics.drawscope.clipRect

import androidx.compose.ui.geometry.Size

import androidx.compose.ui.graphics.addOutline

import androidx.compose.ui.layout.onPlaced

import androidx.compose.foundation.layout.fillMaxSize

import androidx.compose.runtime.snapshotFlow

import androidx.compose.runtime.rememberUpdatedState

import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.layout.LayoutCoordinates
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import dev.glass.launcher.data.Blurred
import dev.glass.launcher.data.LauncherSettings

private fun al(x: Float) = x.coerceIn(0f, 1f)

/**
 * Genel şeffaflık kaydırıcısının cam dolgusuna çarpanı: 0 → 0.35 (çok şeffaf), 0.5 → 1 (bugünkü görünüm),
 * 1 → 1.8 (renkli/opak).
 */
fun glassTintFactor(t: Float): Float =
    if (t < 0.5f) 0.35f + (t / 0.5f) * 0.65f else 1f + ((t - 0.5f) / 0.5f) * 0.8f

/** iOS 27 tarzı koyu derinlik kenarı: parlak kenar çizgisinin hemen içinde ince, yarı saydam koyu bant. */
private fun Modifier.darkEdge(shape: Shape, amount: Float, width: Dp): Modifier =
    if (amount <= 0.01f) this else this.border(width, black(0.22f * amount), shape)
private fun white(a: Float) = Color.White.copy(alpha = al(a))
private fun black(a: Float) = Color.Black.copy(alpha = al(a))

/** Cam yüzeylerin ortak görünüm bilgisi (tema, kalite). Kök bileşende sağlanır. */
@Immutable
data class GlassLook(
    val dark: Boolean = false,
    /** Düşük güç / otomatik kalite düşürme: gölge, parlama ve bulanıklık katmanları kapatılır. */
    val reduced: Boolean = false,
    /** Kaydırmada yavaşlık algılandı: kenar kırılması kapalı (bulanıklık açık kalır). */
    val noLens: Boolean = false,
    /** iOS 26 "Şeffaf" cam: arkası net (hafif yumuşak), dolgu çok ince, kenarda belirgin mercek. */
    val clear: Boolean = false,
    /** Launcher duvar kâğıdının NET kopyası (şeffaf cam için); yoksa null. */
    val sharp: Blurred? = null,
    /** [sharp] zaten hafif yumuşatılmış hazır kopya: mercekte ek yumuşatma yapılmaz. */
    val sharpSoft: Boolean = false,
    /** Launcher duvar kâğıdının bulanık kopyası (gerçek arka plan bulanıklığı için); yoksa null. */
    val backdrop: Blurred? = null,
    /** Duvar kâğıdının çizildiği kök alanın boyutu (px). */
    val rootW: Float = 0f,
    val rootH: Float = 0f,
)

val LocalGlass = staticCompositionLocalOf { GlassLook() }
/**
 * Arkasında duvar kâğıdı kopyası olmayan camın (telefonun kendi duvar kâğıdı) buzlu dolgu çarpanı: bulanıklık
 * kaydırıcıları burada camın sütlü beyazlığını azaltır (0 = net, şeffaf cam).
 */
val LocalGlassFrost = staticCompositionLocalOf { 1f }

/** Dock'a özel bulanık kopya (Ayarlar > Dock > Bulanıklık genel değerden farklıysa). */
val LocalDockBackdrop = staticCompositionLocalOf<dev.glass.launcher.data.Blurred?> { null }

/**
 * Ana ekran sayfası: içindeki camlar (klasör simgeleri, widget'lar) arkalarındaki duvar kâğıdını sayfanın DURDUĞU
 * andaki konumuna göre örnekler. Böylece sayfa kayarken camlar yeniden çizilmez ve sayfanın hazır çizilmiş hali
 * (bkz. [PageBox]) her karede yeniden kullanılabilir. Kayma sırasındaki fark bulanık arka planda fark edilmez.
 */
class PageAnchor {
    var coords: androidx.compose.ui.layout.LayoutCoordinates? = null
    /** Sayfa dururken sol üst köşesinin kökteki konumu. */
    var rest: Offset = Offset.Zero
    /** true iken (sayfalar kayarken) sayfadaki camların arkası sayfanın İÇİNDE değil, altındaki ayrı ince katmanda
     *  her karede gerçek konumuna göre çizilir ([drawPageGlassHoles]); sayfanın hazır görüntüsü hiç bozulmaz. */
    var holesActive: () -> Boolean = { false }
    /** Sayfanın kendisi (katman dönüşümüyle) kayıyorsa o anki kayması; çizimde okunur (widget sayfası). */
    var shift: (() -> Offset)? = null
    val holes = androidx.compose.runtime.mutableStateMapOf<Any, GlassHole>()
    /**
     * Ek alt katman çizimi (ana ekran): widget sayfası geçişinde ana ekran sayfalarındaki camların (widget, klasör)
     * arkası da bu katmanda, o anki kaymaya ([shiftX]) göre çizilir.
     */
    var drawExtra: (androidx.compose.ui.graphics.drawscope.DrawScope.(shiftX: Float) -> Unit)? = null
    /** true: camlar normal gölgesini korur (ana ekranın sayfa dışı camları: dock, arama çubuğu). */
    var normalShadow = false
}

/** Bir camın arkasını şeklin içine yumuşak kenarlı çizmek için fırça ve görüntü fırçası (cam başına bir tane). */
class BackdropPaint {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
    val matrix = android.graphics.Matrix()
    private var src: androidx.compose.ui.graphics.ImageBitmap? = null
    private var shader: android.graphics.BitmapShader? = null
    fun imageShader(img: androidx.compose.ui.graphics.ImageBitmap): android.graphics.BitmapShader {
        val cur = shader
        if (cur != null && src === img) return cur
        return android.graphics.BitmapShader(img.asAndroidBitmap(), android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
            .also { shader = it; src = img }
    }
}

/** Sayfa içindeki bir camın arkası: sayfaya göre alanı, şekli ve çizim ayarları. */
class GlassHole(
    val rect: androidx.compose.ui.geometry.Rect,
    val path: androidx.compose.ui.graphics.Path,
    val bd: Blurred,
    val lens: android.graphics.RuntimeShader,
    val refr: Float,
    val soft: Float,
    val clear: Boolean,
    val rootW: Float,
    val rootH: Float,
    /** Görünür kısım (liste kenarında kırpılan kart taşmasın). */
    val clip: androidx.compose.ui.geometry.Rect = rect,
    /** true: kayarken mercek çizilmez (çok sayıda büyük kart: arşiv). */
    val plain: Boolean = false,
    val ios: Boolean = false,
    val lensRadius: Float = -1f,
    /** Arka planın renk korunarak aydınlatılması (Honor klasör camı: ≈1,36). 1 = değişmez. */
    val gain: Float = 1f,
    /** Kenar kırılma bandı (camın kendi çiziminde kullanılanla aynı olmalı; yoksa kayma bitince mercek değişiyordu). */
    val edgeFraction: Float = GlassLens.edgeFrac,
)

/** Bir sayfanın cam arkalarını sayfa [dx] kadar kaymışken çizer. [rootOffset]: çizim alanının kökteki sol üst köşesi. */
fun DrawScope.drawPageGlassHoles(anchor: PageAnchor, dx: Float, rootOffset: Offset) {
    for (h in anchor.holes.values) {
        val left = h.rect.left + dx
        val top = h.rect.top
        if (left > size.width || left + h.rect.width < 0f) continue
        if (h.clip.width <= 0f || h.clip.height <= 0f) continue
        clipRect(h.clip.left + dx, h.clip.top, h.clip.right + dx, h.clip.bottom) {
            translate(left, top) {
                clipPath(h.path) {
                    if (h.plain) drawBackdrop(h.bd, h.rootW, h.rootH, rootOffset + Offset(left, top), soft = h.soft,
                        area = Size(h.rect.width, h.rect.height))
                    else drawBackdrop(
                        h.bd, h.rootW, h.rootH, rootOffset + Offset(left, top), h.lens, h.refr, h.soft, h.clear || h.ios,
                        area = Size(h.rect.width, h.rect.height), ios = h.ios, lensRadius = h.lensRadius, gain = h.gain,
                        edgeFraction = h.edgeFraction,
                    )
                }
            }
        }
    }
}

val LocalPageAnchor = staticCompositionLocalOf<PageAnchor?> { null }

/**
 * Bir ana ekran sayfasının kabı: içerik ayrı bir katmanda bir kez çizilir; sayfa kayarken yalnızca bu hazır
 * görüntü taşınır (simgeler, yazı gölgeleri ve camlar her karede yeniden çizilmez → 120 Hz'de akıcı kaydırma).
 */
@Composable
fun PageBox(
    anchor: PageAnchor, rest: Offset,
    /** false: önbellek katmanı yok (düzenleme modu: simgeler her karede sallanıyor, önbellek her karede baştan
     *  oluşturulup kaydırmayı 120 Hz'in altına düşürüyordu). */
    cache: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    anchor.rest = rest
    androidx.compose.runtime.CompositionLocalProvider(LocalPageAnchor provides anchor) {
        androidx.compose.foundation.layout.Box(
            Modifier
                .fillMaxSize()
                .onPlaced { anchor.coords = it }
                // Sayfa ayrı katmanda bir kez çizilir; kayarken yalnızca bu hazır görüntü taşınır. (Telefonun kısmi
                // yeniden çiziminde sayfanın bir kısmı donmasın diye kaydırma sırasında tüm ekran yenilenir: HomeContent.)
                .graphicsLayer {
                    compositingStrategy = if (cache) androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                    else androidx.compose.ui.graphics.CompositingStrategy.Auto
                },
            content = content,
        )
    }
}

/** Cam efektinin o anki durumu (Ayarlar > Liquid Glass'ta gösterilir). */
object GlassStatus {
    @Volatile var text: String = "Bilinmiyor (ana ekran henüz açılmadı)."
}

/**
 * Launcher içeriğinin (duvar kâğıdı kopyası + simgeler) kaydedilmiş çizim katmanı. Üst katmandaki menü ve
 * düğmeler bunu bulanıklaştırarak yalnızca KENDİ arkalarını gerçekten bulanık gösterir (tüm ekran değil).
 */
val LocalContentBackdrop = staticCompositionLocalOf<GraphicsLayer?> { null }

/**
 * Sistem duvar kâğıdını bulanıklaştırma (0 = net, 1 = tam bulanık). Activity, Android 12+ pencere arkası
 * bulanıklığıyla uygular; cihaz desteklemiyorsa etkisizdir.
 */
val LocalWindowBlur = staticCompositionLocalOf<((Float) -> Unit)?> { null }

/** Geçerli ayarlar; simge ve etiket çizen bileşenler buradan okur. */
val LocalLauncherSettings = staticCompositionLocalOf { LauncherSettings() }

/**
 * Sayfalar ya da arşiv listesi kayarken true. Katman camları (arşiv kartları vb.) o sırada kenar merceğini çizmez,
 * yalnızca bulanık arka planı gösterir: onlarca büyük kartta mercek her karede ekran kartını bütçenin üstüne
 * çıkarıyordu (arşive kaydırırken %15 takılma). Kaydırma bitince mercek geri gelir. Çizimde okunur.
 */
object GlassMotion {
    var scrolling by androidx.compose.runtime.mutableStateOf(false)
    /** Widget sayfası / arşiv / bulanıklık geçişi sürüyor (ekran tek parça kayıyor ya da açılıyor). */
    var transition by androidx.compose.runtime.mutableStateOf(false)
    /**
     * Arşiv listesi dikey kayıyor: sayfa içindeki kartlar konum izlemez ve arkalarının bulanık kopyasını çizmez
     * (arşivin zemini zaten aynı bulanık duvar kâğıdı; fark görünmez). Kayma bitince kopya bir kez doğru yerden çizilir.
     */
    var listScrolling by androidx.compose.runtime.mutableStateOf(false)
    /**
     * Ana ekran tek parça kaydırılıyor (widget sayfası geçişi, aramaya çekme): sayfaların konumu bu sırada güncellenmez
     * (güncellenince bütün sayfaların camları her karede baştan çiziliyordu).
     */
    var homeShift by androidx.compose.runtime.mutableStateOf(false)
    /**
     * Arşiv kayması bittikten sonraki kısa süre: kartların cam arkası birkaç kare daha alt katmanda çizilir; bu sırada
     * kartlar son konumlarını alır ve devir teslimde cam içi atlamaz.
     */
    var listHold by androidx.compose.runtime.mutableStateOf(false)
    /** Arşiv kartlarının cam arkası şu an sayfanın altındaki katmanda mı çiziliyor (dikey kaydırma). */
    val listHoles: Boolean get() = listScrolling || listHold
    /**
     * Katman camları şu an hareket halinde mi (kopya çizilmez, konum izlenmez; hareket bitince bir kez güncellenir).
     * Geçişler ([transition]) buna dahil değil: widget sayfası kayarken camlar takibi bırakınca içlerindeki duvar
     * kâğıdı dışarıdakiyle hizasız kalıyordu.
     */
    val moving: Boolean get() = scrolling
}

/** Arşiv/arama/widget sayfası açıkken arkadaki bulanık duvar kâğıdı (bu katmanlardaki camlar onu büker). */
val LocalOverlayBackdrop = androidx.compose.runtime.compositionLocalOf<Blurred?> { null }

/**
 * Liquid Glass benzeri yüzey: buzlu dolgu, üst-sol speküler parlama, alt iç gölge ve kırılmayı andıran
 * iki tonlu kenar ışığı. Koyu temada cam koyu tonlanır. Gerçek arka plan bulanıklığı, launcher'ın kendi
 * duvar kâğıdı seçiliyse [GlassBackdrop] ile ayrıca çizilir (Android, sistem duvar kâğıdının arkasını
 * bulanıklaştırmaya izin vermez).
 */
fun Modifier.liquidGlass(
    shape: Shape,
    strength: Float = 1f,
    elevation: Dp = 14.dp,
    /** true: üst katman paneli — arkasındaki launcher içeriğini gerçek zamanlı bulanıklaştırır. */
    panel: Boolean = false,
    /** true: "Şeffaf" cam stilinde bile arkada duvar kâğıdının BULANIK kopyası (okunabilirlik gereken yüzeyler). */
    frosted: Boolean = false,
    /**
     * true: bulanık arka planlı katmanlardaki (arşiv, arama, widget sayfası) cam ana ekrandaki klasör simgesiyle
     * AYNI görünür: ince dolgu, kenarda belirgin mercek. Arkasında net duvar kâğıdı yerine o katmanın bulanık arka
     * planı bükülür (cam, çevresindeki görüntünün devamı gibi durur).
     */
    overlay: Boolean = false,
    /** iOS 26 kalın kenar merceği (dışarıdan bükme, kavisli eğim, yönlü parlama). Bütün camlarda açık. */
    ios: Boolean = true,
    /**
     * iOS 26 dock kenarı: koyu kenar ve gölge yok; çevresinde açık, ışıklı ince çizgi (üst ve alt kavislerde
     * parlak). iOS ekran görüntüsüyle karşılaştırılarak ayarlandı.
     */
    brightRim: Boolean = false,
    /** Widget'lar: simgelerle birebir aynı kenar ışığı (ince, soluk, üst/alt ortada; köşede söner). */
    iconRim: Boolean = false,
    /** true: genel cam stili buzlu olsa da bu yüzey NET cam (Şeffaf simgelerin "Cam" yüzeyi). */
    forceClear: Boolean = false,
    /** Kenar kırılma bandının kısa kenara oranı (null: genel "kenar genişliği" ayarı). */
    edgeFraction: Float? = null,
    /**
     * Honor/MagicOS klasör camı (Honor ekranından piksel ölçümüyle): mercek yok, arkası güçlü bulanık ve DÜZ;
     * beyaz sis yerine doygunluk artırılıp parlaklık orta tona çekilir (koyu zeminde aydınlık, açık zeminde hafif koyu;
     * bkz. gainFilter); 1 dp ince kenar, parlak çizgi üstte ve
     * altta (yanlar silik); gölge, koyu kenar ve parlama lekesi yok.
     */
    honor: Boolean = false,
): Modifier = composed {
    val look1 = LocalGlass.current.let { g -> if (forceClear && !g.reduced && g.sharp != null) g.copy(clear = true) else g }
    val ov = LocalOverlayBackdrop.current
    val look0 = if (overlay && !look1.reduced) {
        val b = ov ?: look1.backdrop
        look1.copy(clear = true, sharp = b, backdrop = b)
    } else look1
    // Düşük güçte her cam buzlu kabul edilir (arkası hazır bulanık kopya); şeffaf cam net kopya ister.
    val look = if ((frosted && !overlay || look0.reduced || honor) && look0.clear) look0.copy(clear = false) else look0
    val st = LocalLauncherSettings.current
    // Açık ton (varsayılan): koyu temada bile cam karartmaz, Honor/MagicOS gibi hafif beyaz sis + ince parlak kenar.
    val lightTone = st.glassTone != "dark"
    val dk = look.dark && !lightTone
    val rimW = st.glassRimWidth
    val op = st.glassOpacity * glassTintFactor(st.glassTint)
    val glow = st.glassRimGlow
    val s = strength
    val lens = remember { GlassLens.newShader() }
    // Camın arkasını şeklin içine yumuşak kenarlı çizen fırça (kırpma katmanı olmadan).
    val maskPaint = remember { BackdropPaint() }
    // Panel: arkasındaki bulanıklığı ayrı bir [BlurBackdrop] kutusu çizer; burada yalnızca dolgu incelir.
    val content = if (panel && !look.reduced) LocalGlassRegions.current else null
    val clear = look.clear
    val bd = when {
        content != null -> null
        // Düşük güç: gerçek zamanlı bölge bulanıklığı yerine hazır bulanık duvar kâğıdı (ucuz, her yüzeyde aynı).
        look.reduced -> look.backdrop
        clear -> look.sharp ?: look.backdrop
        else -> look.backdrop
    }
    // Gerçek arka plan varken dolgu daha ince; şeffaf camda neredeyse yok (arkası görünsün).
    val fill = when {
        bd != null || content != null -> if (clear) 0.2f else 0.55f
        else -> (if (clear) 0.6f else 1f) * LocalGlassFrost.current
    }
    // Hafif yumuşatma yalnızca net kopyada; katman camlarının kopyası zaten bulanık (9 örneklik yumuşatma boşuna
    // ekran kartı yüküydü).
    val softPx = if (!overlay && clear && bd != null && bd === look.sharp && !look.sharpSoft) with(LocalDensity.current) { 2.5.dp.toPx() } else 0f
    val gain = if (honor) 1.36f else 1f
    val refr = when {
        honor || look.noLens || look.reduced -> 0f
        clear -> (st.glassRefraction * 1.3f).coerceAtMost(1.2f)
        else -> st.glassRefraction
    }
    val base = if (dk) {
        Brush.verticalGradient(listOf(black((0.30f * s + 0.08f) * fill * op), black((0.42f * s + 0.08f) * fill * op)))
    } else {
        Brush.verticalGradient(listOf(white(0.30f * s * fill * op), white(0.12f * s * fill * op)))
    }
    // iOS 26 kalın kenar merceği yalnızca kırılma açıkken (düşük güç / kırılma 0 ise kapalı).
    val iosLens = ios && refr > 0.01f && !honor
    var origin by remember { mutableStateOf(Offset.Zero) }
    // Katman camı: hareket sırasında konum her karede izlenmez (her kartın her karede yeniden çizilmesine yol
    // açıyordu); hareket bitince son konum bir kez alınır.
    val lastCoords = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    if (overlay) {
        LaunchedEffect(Unit) {
            snapshotFlow { GlassMotion.moving }.collect { m ->
                val c = lastCoords[0]
                if (!m && c != null && c.isAttached) origin = c.positionInRoot()
            }
        }
    }
    val pageAnchor = LocalPageAnchor.current
    if (pageAnchor != null) {
        // Arşiv listesi durunca kartın sayfaya göre konumu bir kez güncellenir (kayarken izlenmiyordu).
        LaunchedEffect(pageAnchor) {
            snapshotFlow { GlassMotion.listScrolling }.collect { s ->
                val c = lastCoords[0]; val pc = pageAnchor.coords
                if (!s && c != null && c.isAttached && pc != null && pc.isAttached) origin = pageAnchor.rest + pc.localPositionOf(c, Offset.Zero)
            }
        }
    }
    var inPage by remember { mutableStateOf(false) }
    val holeKey = remember { Any() }
    val holeDensity = LocalDensity.current
    val holeDir = androidx.compose.ui.platform.LocalLayoutDirection.current
    if (pageAnchor != null) {
        DisposableEffect(pageAnchor, holeKey) { onDispose { pageAnchor.holes.remove(holeKey) } }
    }
    val rim = if (brightRim) {
        // Varsayılan kenar parlaklığına (0,4) göre ölçeklenir; ayarla birlikte artıp azalır.
        val k = (glow / 0.4f).coerceIn(0f, 2.5f) * (if (lightTone) 0.72f else 1f)
        lightRim(0.70f * k, (if (lightTone) 0.18f else 0.30f) * k, st.glassLightAngle, 0.65f)
    } else if (dk) {
        lightRim(0.45f * s * glow, 0.05f * s * glow, st.glassLightAngle, st.glassLightBack)
    } else {
        lightRim(0.80f * s * glow, 0.10f * s * glow, st.glassLightAngle, st.glassLightBack)
    }
    val honorRim = if (honor) Brush.verticalGradient(
        // Ölçüm: üst ve alt kenar ≈+40 parlak, yanlarda çizgi yok.
        0f to white(0.42f * (glow / 0.4f).coerceIn(0f, 2f)),
        0.16f to white(0.0f),
        0.84f to white(0.0f),
        1f to white(0.38f * (glow / 0.4f).coerceIn(0f, 2f)),
    ) else null
    this
        .then(if (look.reduced || brightRim || honor) Modifier else Modifier.contactShadow(shape, st.glassContactShadow))
        .then(
            when {
                look.reduced || elevation == 0.dp || brightRim || honor -> Modifier
                // Sayfa içindeki cam (widget, klasör): sistem gölgesi saydam camın İÇİNDEN de görünür. Sayfa dururken
                // cam arkasını kendisi çizdiği için örtülüyordu; kayarken arka planı alt katman çizdiğinden gölge
                // camın içinde koyu bir kare olarak beliriyordu. Bunun yerine yalnızca camın DIŞINA düşen yumuşak gölge.
                pageAnchor != null && !pageAnchor.normalShadow -> Modifier.outsideShadow(shape, elevation)
                else -> Modifier.shadow(elevation, shape, clip = false, ambientColor = black(0.2f), spotColor = black(0.2f))
            }
        )
        .then(
            if (bd != null) Modifier.onGloballyPositioned { c ->
                // Sayfa içindeyse konum sayfaya göre (kayarken değişmez → yeniden çizim yok); değilse köke göre.
                val pc = pageAnchor?.coords
                lastCoords[0] = c
                val inPageNow = pc != null && pc.isAttached
                // Sayfa içindeki cam (arşiv kartları) konumunu hep izler: kayarken onu alt katman çizer, devir teslim
                // aynı karede olur. Yalnızca sayfa dışındaki katman camları hareket sırasında konum izlemez.
                if (inPageNow && GlassMotion.listScrolling) {
                    // Arşiv listesi kayıyor: konum izlenmez (kayma bitince bir kez güncellenir).
                } else if (inPageNow || !(overlay && GlassMotion.moving)) {
                    origin = if (inPageNow) pageAnchor!!.rest + pc!!.localPositionOf(c, Offset.Zero) else c.positionInRoot()
                }
                inPage = pc != null && pc.isAttached
                if (inPage && pageAnchor != null && pc != null) {
                    // Sayfaya göre alan: kayarken değişmez, yalnızca yerleşim değişince güncellenir.
                    val r = androidx.compose.ui.geometry.Rect(pc.localPositionOf(c, Offset.Zero),
                        Size(c.size.width.toFloat(), c.size.height.toFloat()))
                    val clipR = runCatching { pc.localBoundingBoxOf(c, clipBounds = true) }.getOrDefault(r)
                    val old = pageAnchor.holes[holeKey]
                    if (old == null || old.rect != r || old.clip != clipR || old.bd !== bd || old.refr != refr || old.clear != clear ||
                        old.soft != softPx || old.gain != gain || old.edgeFraction != (edgeFraction ?: st.glassEdgeWidth) || old.rootW != look.rootW || old.rootH != look.rootH
                    ) {
                        // Arşiv / widget sayfası kayarken alan her karede değişir ama boyutu aynı kalır: şekil ve köşe
                        // yarıçapı yeniden hesaplanmaz (önceden şekil her karede her cam için baştan oluşturuluyordu).
                        val same = old != null && old.rect.size == r.size
                        val outline = if (same) null else shape.createOutline(r.size, holeDir, holeDensity)
                        val path = if (same) old!!.path
                            else androidx.compose.ui.graphics.Path().apply { addOutline(outline!!) }
                        pageAnchor.holes[holeKey] = GlassHole(
                            // Kayarken de tam cam (mercek + parlama): önceden sade çiziliyor, sayfa yerine oturunca
                            // mercek birden gelip kartlar aydınlanıyordu.
                            r, path, bd, lens, refr, softPx, clear, look.rootW, look.rootH, clipR, plain = false,
                            ios = ios && refr > 0.01f && !honor, gain = gain,
                            // Camın kendi çizimiyle birebir aynı: kenar bandı ayardan, köşe yarıçapı yalnızca iOS merceğinde.
                            // Önceden kayarken varsayılan bant (0,6) ve şekil yarıçapı kullanılıyor, sayfa durunca camın
                            // kendi merceği (ayardaki bant, farklı köşe) devreye girip cam "sonradan geliyor" gibi değişiyordu.
                            edgeFraction = edgeFraction ?: st.glassEdgeWidth,
                            lensRadius = if (!(ios && refr > 0.01f && !honor)) -1f
                                else if (same && old!!.lensRadius >= 0f) old.lensRadius
                                else (shape as? SquircleShape)?.let { with(holeDensity) { it.radius.toPx() } } ?: outlineRadius(outline ?: shape.createOutline(r.size, holeDir, holeDensity)),
                        )
                    }
                }
            }
            else Modifier
        )
        // Camın ARKASI (bulanık/kırılmış duvar kâğıdı) kırpma katmanının DIŞINDA, şeklin kendisiyle yumuşak kenarlı
        // çizilir. Önceden kırpma katmanının (squircle için ekran dışı tampon) içindeydi: kaydırırken arka her karede
        // değiştiği için her camın tamponu ve bütün içeriği her karede baştan çiziliyordu (widget sayfasında 6 cam ×
        // 120 Hz → takılma). Şimdi kaydırırken yalnızca arka çizilir; içerik hazır görüntüsünden kullanılır.
        .then(
            if (bd != null) Modifier.drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val mask = androidx.compose.ui.graphics.Path().apply { addOutline(outline) }.asAndroidPath()
                onDrawBehind {
                    DrawCount.hit("Cam arkası")
                    // Sayfalar kayarken bu camın arkasını sayfanın altındaki ayrı katman çizer (bkz. drawPageGlassHoles).
                    if (!(inPage && pageAnchor != null && pageAnchor.holesActive())) {
                        // Katman camı hareket halindeyken kopya çizilmez: cam şeffaf kalır, arkadaki gerçek arka plan
                        // görünür (konumu her karede değişen kopya hem pahalıydı hem de yanlış yerden görünüyordu).
                        val sh = if (inPage) pageAnchor?.shift?.invoke() else null
                        if (sh != null) {
                            // Kendisi kayan sayfa (widget sayfası): kopya her karede doğru yerden. Yumuşatma geçişte de açık:
                            // kapatılınca kayarken cam içi keskin görünüp bırakınca birden bulanıklaşıyordu.
                            drawBackdrop(bd, look.rootW, look.rootH, origin + sh, lens, refr, softPx, clear || iosLens,
                                ios = iosLens, lensRadius = if (iosLens) shapeRadiusPx(shape, size, layoutDirection, this) else -1f, edgeFraction = edgeFraction ?: st.glassEdgeWidth, mask = mask, maskPaint = maskPaint, gain = gain)
                        } else if (inPage && GlassMotion.listScrolling) {
                            // Arşiv listesi kayıyor: kopya çizilmez (zemin zaten aynı bulanık duvar kâğıdı).
                        } else if (inPage || !(overlay && GlassMotion.moving)) {
                            // Sayfa içinde yalnızca alt katmanın da baktığı kaydırma bilgisi geçerli: bir kare geç güncellenen
                            // hareket işaretine bakınca kayma bitiminde kart bir kare boş kalıp göz kırpıyordu.
                            drawBackdrop(bd, look.rootW, look.rootH, origin, lens, refr, softPx, clear || iosLens,
                                ios = iosLens, lensRadius = if (iosLens) shapeRadiusPx(shape, size, layoutDirection, this) else -1f, edgeFraction = edgeFraction ?: st.glassEdgeWidth, mask = mask, maskPaint = maskPaint, gain = gain)
                        }
                    }
                }
            }
            else Modifier
        )
        .smoothClip(shape)
        // Camın İÇERİĞİ (yazılar, simgeler, parlama, kenar) ayrı katmanda: kaydırırken camın arkası her karede yeniden
        // çizilmek zorunda (arkasındaki görüntü değişiyor) ama içerik değişmiyor. Ayrı katman olmayınca arkanın her
        // yeniden çiziminde widget'ın bütün içeriği de baştan çiziliyordu (widget sayfasında 120 Hz'i yetiştiremiyordu).
        .then(if (bd != null) Modifier.graphicsLayer().drawBehind { DrawCount.hit("Cam içeriği") } else Modifier)
        // Honor camı: dolgu yok (aydınlatma arka planın kendisinde); arka plan kopyası yoksa düz hafif beyaz.
        .background(if (honor) (if (bd == null && content == null) androidx.compose.ui.graphics.SolidColor(white(0.16f)) else androidx.compose.ui.graphics.SolidColor(Color.Transparent)) else base)
        .accentTint(st.glassAccent, fill)
        .glassBrightness(st.glassBrightness)
        .then(
            if (look.reduced || honor) Modifier
            // Parlama camın kendisine aittir: içeriğin (simgeler, yazılar) ALTINDA çizilir, yoksa simgeler soluk görünür.
            else Modifier.drawBehind {
                // Speküler parlama (iOS 27: daha parlak).
                drawRect(
                    Brush.radialGradient(
                        listOf(white((if (dk) 0.18f else 0.32f) * s * glow), Color.Transparent),
                        // Işık yönüne göre kenara yakın (varsayılan sol üst: eski konum).
                        center = lightSpot(size, st.glassLightAngle),
                        radius = size.width * 0.7f,
                    )
                )
                if (!lightTone) drawRect(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, black(0.10f * s)),
                        startY = size.height * 0.55f,
                        endY = size.height,
                    )
                )
            }
        )
        .then(if (look.reduced || brightRim || iconRim || lightTone || honor) Modifier else Modifier.darkEdge(shape, st.glassEdgeDark, (rimW + 1.6f).dp))
        .then(
            when {
                honorRim != null -> Modifier.border(1.dp, honorRim, shape)
                iconRim -> Modifier.iosRim(shape, st.iconRimGlow, (1.2f * st.iconRimWidth).dp)
                rimW > 0f -> Modifier.border(rimW.dp, rim, shape)
                else -> Modifier
            }
        )
}

/**
 * Bulanık duvar kâğıdının bu yüzeyin arkasına düşen bölümünü çizer. Kaynak bölge %4 küçültülür: içerik
 * hafifçe büyümüş görünür ve kenarlarda kayar — camdaki ışık kırılmasına benzer bir "mercek" hissi verir.
 */
/**
 * Düşük güç modunda kendi gerçek zamanlı bulanıklığı olmayan yüzeylerin (açılır menüler, "+" menüsü) arkasına
 * hazır bulanık duvar kâğıdı kopyası çizer: arkadaki simgeler yazıların arasından görünmez, okunur kalır.
 * Tam kalitede hiçbir şey yapmaz (orada gerçek bulanıklık var). Şekle kırpılmış bir zincirde kullanılmalı.
 */
fun Modifier.reducedBackdrop(): Modifier = composed {
    val look = LocalGlass.current
    val bd = look.backdrop
    if (!look.reduced || bd == null) return@composed this
    var origin by remember { mutableStateOf(Offset.Zero) }
    this
        .onGloballyPositioned { origin = it.positionInRoot() }
        .drawBehind { drawBackdrop(bd, look.rootW, look.rootH, origin) }
}

private fun DrawScope.drawBackdrop(
    bd: Blurred, rootW: Float, rootH: Float, origin: Offset,
    lens: android.graphics.RuntimeShader? = null, refraction: Float = 0f, soft: Float = 0f, forceLens: Boolean = false,
    /** Çizilecek alanın boyutu (varsayılan: çizim alanının tamamı). */
    area: Size = size,
    /** iOS 26 kalın kenar merceği. */
    ios: Boolean = false,
    /** Camın gerçek köşe yarıçapı (px); < 0: kısa kenarın %30'u. */
    lensRadius: Float = -1f,
    edgeFraction: Float = GlassLens.edgeFrac,
    /** Verilirse çizim bu şeklin içine, kenar yumuşatmalı yapılır (kırpma gerekmez). */
    mask: android.graphics.Path? = null,
    maskPaint: BackdropPaint? = null,
    /** Renk korunarak aydınlatma çarpanı (yalnızca merceksiz yolda); 1 = değişmez. */
    gain: Float = 1f,
) {
    if (rootW <= 0f || rootH <= 0f || bd.srcW <= 0 || bd.srcH <= 0) return
    val img = bd.image
    if (lens != null && (refraction > 0.01f || forceLens)) {
        // Kırılmalı yol: bulanık kopya, kök koordinatlarına eşlenmiş bir doku olarak merceğe verilir.
        val scaleR = maxOf(rootW / bd.srcW, rootH / bd.srcH)
        val kR = img.width.toFloat() / bd.srcW
        val bs = bd.shader
        val m = android.graphics.Matrix()
        m.setScale(scaleR / kR, scaleR / kR)
        m.postTranslate((rootW - bd.srcW * scaleR) / 2f, (rootH - bd.srcH * scaleR) / 2f)
        bs.setLocalMatrix(m)
        lens.setInputShader("content", bs)
        val rad = if (lensRadius >= 0f) lensRadius else minOf(area.width, area.height) * 0.3f
        GlassLens.configure(lens, area.width, area.height, rad, refraction, origin.x, origin.y, soft, ios, edgeFraction = edgeFraction)
        if (mask != null && maskPaint != null) {
            maskPaint.paint.shader = lens
            drawIntoCanvas { it.nativeCanvas.drawPath(mask, maskPaint.paint) }
            maskPaint.paint.shader = null
        } else drawRect(androidx.compose.ui.graphics.ShaderBrush(lens), size = area)
        return
    }
    // Duvar kâğıdı kökte ContentScale.Crop ile çizilir: aynı eşlemeyi bulanık kopyaya uygula.
    val scale = maxOf(rootW / bd.srcW, rootH / bd.srcH)
    val offX = (rootW - bd.srcW * scale) / 2f
    val offY = (rootH - bd.srcH * scale) / 2f
    val k = img.width.toFloat() / bd.srcW // orijinal → küçük kopya
    val lens = 1.04f
    val cx = origin.x + area.width / 2f
    val cy = origin.y + area.height / 2f
    val halfW = area.width / 2f / lens
    val halfH = area.height / 2f / lens
    val sl = ((cx - halfW - offX) / scale * k)
    val st = ((cy - halfH - offY) / scale * k)
    val sw = (halfW * 2f / scale * k)
    val sh = (halfH * 2f / scale * k)
    val il = sl.toInt().coerceIn(0, img.width - 1)
    val itop = st.toInt().coerceIn(0, img.height - 1)
    val iw = sw.toInt().coerceIn(1, img.width - il)
    val ih = sh.toInt().coerceIn(1, img.height - itop)
    if (mask != null && maskPaint != null) {
        // Aynı kesit, şeklin içine yumuşak kenarlı (görüntü fırçasıyla).
        val bs = maskPaint.imageShader(img)
        maskPaint.matrix.setScale(area.width / iw, area.height / ih)
        maskPaint.matrix.preTranslate(-il.toFloat(), -itop.toFloat())
        bs.setLocalMatrix(maskPaint.matrix)
        maskPaint.paint.shader = bs
        maskPaint.paint.colorFilter = if (gain != 1f) gainFilter(gain).asAndroidColorFilter() else null
        drawIntoCanvas { it.nativeCanvas.drawPath(mask, maskPaint.paint) }
        maskPaint.paint.shader = null
        maskPaint.paint.colorFilter = null
        return
    }
    drawImage(
        img,
        srcOffset = IntOffset(il, itop),
        srcSize = IntSize(iw, ih),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(area.width.toInt(), area.height.toInt()),
        filterQuality = FilterQuality.Low,
        colorFilter = if (gain != 1f) gainFilter(gain) else null,
    )
}

private var vibrancyCache: androidx.compose.ui.graphics.ColorFilter? = null

/**
 * Honor/MagicOS klasör camının renk dönüşümü (iki farklı duvar kâğıdında piksel ölçümüyle bulundu):
 * doygunluk ×1,55, ardından parlaklık orta tona sıkıştırılır: c' = 0,78·c + 30.
 * Koyu zeminde camı aydınlatır (pembe-mor: 118,31,47 → 151,46,65; ölçülen 155,44,65), açık zeminde hafifçe
 * koyulaştırıp doygunlaştırır (limon sarısı: 249,213,130 → 239,195,95; ölçülen 237,196,97). Önceki düz
 * 1,36 kat aydınlatma açık zeminde rengi beyaza dayandırıp camı krem rengi çıkartmaya çeviriyordu.
 * [g] yalnızca açık/kapalı anlamında (1 = dönüşüm yok).
 */
private fun gainFilter(@Suppress("UNUSED_PARAMETER") g: Float): androidx.compose.ui.graphics.ColorFilter = vibrancyCache ?: run {
    val sat = 1.55f; val k = 0.78f; val off = 30f
    val lr = 0.2126f; val lg = 0.7152f; val lb = 0.0722f
    fun row(r: Float, g2: Float, b: Float) = floatArrayOf(k * r, k * g2, k * b, 0f, off)
    val m = row((1 - sat) * lr + sat, (1 - sat) * lg, (1 - sat) * lb) +
        row((1 - sat) * lr, (1 - sat) * lg + sat, (1 - sat) * lb) +
        row((1 - sat) * lr, (1 - sat) * lg, (1 - sat) * lb + sat) +
        floatArrayOf(0f, 0f, 0f, 1f, 0f)
    androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(m)).also { vibrancyCache = it }
}

/** Uygulama simgeleri için ince cam kenarı + üst parlama. */
fun Modifier.glassIcon(shape: Shape, enabled: Boolean, strength: Float, rimGlow: Float = 0f, rimWidth: Dp = 1.2.dp): Modifier =
    // iOS 26 simgelerinin altında gölge yok (ölçüldü); "Simge gölgesi" ayarıyla açılabilir.
    // Malzeme ve kenar ışığı her boyut/şekil için bir kez hazır görüntü olarak üretilir, her karede yalnızca
    // kopyalanır (her simge için her karede şekil çizgisi hesaplamak 120 Hz'i 60'a düşürüyordu).
    if (!enabled) this.contactShadow(shape, GlassLens.iconShadow).clip(shape).iosIconOverlay(shape, rimGlow, rimWidth)
    // Üst yarıdaki beyaz parlama kaldırıldı: iOS 26 simgelerinde yok (ekran görüntüsüyle karşılaştırıldı; koyu
    // simgeleri griye çekip soluk gösteriyordu).
    else this.contactShadow(shape, GlassLens.iconShadow).clip(shape).iosIconOverlay(shape, rimGlow, rimWidth)

@Composable
fun SearchGlyph(color: Color, glyphSize: Dp) {
    Canvas(Modifier.size(glyphSize)) {
        val s = this.size.minDimension
        val stroke = s * 0.12f
        val r = s * 0.34f
        val c = Offset(s * 0.42f, s * 0.42f)
        drawCircle(color, radius = r, center = c, style = Stroke(stroke))
        drawLine(
            color,
            Offset(c.x + r * 0.72f, c.y + r * 0.72f),
            Offset(s * 0.92f, s * 0.92f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

/**
 * Yalnızca kendi arkası bulanık olması gereken küçük cam yüzeylerin (menü, düğme) ekrandaki yuvarlak
 * köşeli alanları. Launcher içeriği, kendi çiziminde bulanık bir kopyasını yalnızca bu alanlara çizer.
 */
class GlassRegions {
    val regions = mutableStateMapOf<Any, RoundRect>()
    /** Yalnızca en alttaki ana ekran içeriğine uygulanan alanlar (ör. açık klasör paneli: kendi katmanı bulanmasın). */
    val rootRegions = mutableStateMapOf<Any, RoundRect>()
    /** Alanın gerçek şekli (ör. iOS sürekli köşe); yoksa düz yuvarlak köşe kullanılır. */
    val shapes = HashMap<Any, Shape>()
    /** Daha yoğun bulanık alanlar (arama paneli/çubuğu): arkadaki simge lekeleri kenarsız bir ışığa dönüşür. */
    val strong = HashSet<Any>()
    /** Basılı tutma / "+" menüleri: kendi (Ayarlar > Menü > Menü bulanıklığı) yarıçapıyla bulanır. */
    val menu = HashSet<Any>()
    /** Alanın görünürlüğü (0..1): menü açılırken/kapanırken bulanıklık da menüyle birlikte belirir ve söner. */
    val alphas = mutableStateMapOf<Any, Float>()
}

val LocalGlassRegions = staticCompositionLocalOf<GlassRegions?> { null }

/**
 * Bir menünün/düğmenin YALNIZCA kendi arkasını gerçekten bulanıklaştırır (ekranın geri kalanı net kalır).
 * Panelin arkasına aynı boyutta yerleştirilir; kendi alanını [GlassRegions]'a kaydeder.
 */
@Composable
fun BlurBackdrop(
    corner: Dp, modifier: Modifier = Modifier, rootOnly: Boolean = false, shape: Shape? = null,
    /** Panelin o anki görünürlüğü (açılış/kapanış animasyonu); bulanıklık buna göre belirir/söner. */
    alpha: (() -> Float)? = null,
    /** true: bu alanın arkası yaklaşık iki kat daha bulanık. */
    strongBlur: Boolean = false,
    /** true: menü bulanıklığı (genel cam ayarlarından bağımsız, yazılar okunur kalsın diye güçlü). */
    menuBlur: Boolean = false,
    /**
     * Alanın sabit (son) konumu: açılış animasyonunda menü büyürken bulanık alan her karede değişmez; yalnızca
     * görünürlüğü artar (alan her karede değişince bulanıklık her karede yeniden hesaplanıyordu).
     */
    fixedBounds: (() -> androidx.compose.ui.geometry.Rect?)? = null,
) {
    val reg = LocalGlassRegions.current ?: return
    val map = if (rootOnly) reg.rootRegions else reg.regions
    if (LocalGlass.current.reduced) return
    val key = remember { Any() }
    val cr = with(LocalDensity.current) { corner.toPx() }
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    fun update() {
        fixedBounds?.invoke()?.let { fb ->
            val rr = RoundRect(fb, CornerRadius(cr.coerceAtMost(minOf(fb.width, fb.height) / 2f)))
            if (map[key] != rr) map[key] = rr
            return
        }
        val c = coords[0] ?: return
        if (!c.isAttached) return
        val b = c.boundsInRoot()
        // Açılış animasyonundaki ölçek de hesaba katılır; köşe yarıçapı ölçekle küçülür.
        val k = if (c.size.width > 0) b.width / c.size.width else 1f
        val rr = RoundRect(b, CornerRadius((cr * k).coerceAtMost(minOf(b.width, b.height) / 2f)))
        if (map[key] != rr) map[key] = rr
    }
    if (shape != null) reg.shapes[key] = shape else reg.shapes.remove(key)
    if (strongBlur) reg.strong += key else reg.strong -= key
    if (menuBlur) reg.menu += key else reg.menu -= key
    DisposableEffect(reg, key) { onDispose { map.remove(key); reg.shapes.remove(key); reg.alphas.remove(key); reg.strong.remove(key); reg.menu.remove(key) } }
    if (alpha != null) {
        val a by rememberUpdatedState(alpha)
        // Her karede: görünürlük değiştikçe (kapanış dahil) bulanıklık ve alanı birlikte güncellenir.
        LaunchedEffect(key) {
            snapshotFlow { a().coerceIn(0f, 1f) }.collect { v ->
                reg.alphas[key] = v
                update()
            }
        }
    }
    // Yaylı açılış animasyonu (ölçek katmanda olduğu için yerleşim bildirimi gelmez) boyunca alan
    // HER KAREDE yeniden ölçülür; bulanıklık menüyle birlikte büyür. Sonra seyrek kontrol yeterli.
    LaunchedEffect(key) {
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            update()
            if (now - start > 1_400_000_000L) break
        }
        while (true) {
            delay(300)
            update()
        }
    }
    Box(
        modifier.onGloballyPositioned { c ->
            coords[0] = c
            update()
        }
    )
}

/**
 * İçerik katmanına uygulanır: içeriği net çizer, ardından [GlassRegions]'daki alanlara içeriğin bulanık
 * kopyasını kırparak çizer. (İçerik, kendi çiziminde iki kez çizilir; bu Android'in desteklediği yoldur.)
 */
/** Bölge bulanıklığının hesaplandığı küçültme oranı (4 = dörtte bir çözünürlük; menü açılışında ekran kartı yükü az). */
private const val BLUR_DOWNSCALE = 4f

fun Modifier.glassRegionBlur(
    reg: GlassRegions,
    radius: Dp = 30.dp,
    includeRoot: Boolean = false,
    /** Yoğun bulanık alanların (arama paneli/çubuğu) yarıçapı: cam stilinden bağımsız, arkadaki simge
     *  sıraları kenarı belli olmayan bir ışığa dönüşsün diye büyük. */
    strongRadius: Dp = 56.dp,
    /** Menülerin bulanıklık yarıçapı (genel bulanıklık ayarından bağımsız). */
    menuRadius: Dp = 40.dp,
): Modifier = composed {
    // Doğrudan platform RenderNode'u + RenderEffect bulanıklığı (Modifier.blur ile aynı yerel yol).
    val node = remember { android.graphics.RenderNode("glassRegionContent") }
    val blurNode = remember { android.graphics.RenderNode("glassRegionBlur") }
    val r = with(LocalDensity.current) { radius.toPx() }.coerceAtLeast(0.5f)
    val reduced = LocalGlass.current.reduced
    // Alanların altına çizilen bulanık duvar kâğıdı: sistem duvar kâğıdı gösterilirken içerikte duvar kâğıdı yoktur;
    // önceden alan açılınca tüm ekrana launcher'ın kendi kopyası çiziliyor, ekranın tonu değişiyordu.
    val under = LocalGlass.current.backdrop
    val underW = LocalGlass.current.rootW
    val underH = LocalGlass.current.rootH
    val refr = if (LocalGlass.current.noLens) 0f else LocalLauncherSettings.current.glassRefraction
    // Her cam alanı için ayrı mercek düğümü ve gölgelendirici (uniform'lar alana özeldir).
    val lensNodes = remember { ArrayList<android.graphics.RenderNode>() }
    val lensShaders = remember { ArrayList<android.graphics.RuntimeShader>() }
    // Yarı görünür alanda net içerik kısmen silinir (bulanık kopyayla karışır).
    val fadePaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
        }
    }
    val effect = remember(r) {
        android.graphics.RenderEffect.createBlurEffect(r / BLUR_DOWNSCALE, r / BLUR_DOWNSCALE, android.graphics.Shader.TileMode.CLAMP)
    }
    val strongNode = remember { android.graphics.RenderNode("glassRegionBlurStrong") }
    val sr = with(LocalDensity.current) { strongRadius.toPx() }.coerceAtLeast(r * 2.2f)
    val strongEffect = remember(sr) {
        android.graphics.RenderEffect.createBlurEffect(sr / BLUR_DOWNSCALE, sr / BLUR_DOWNSCALE, android.graphics.Shader.TileMode.CLAMP)
    }
    val menuNode = remember { android.graphics.RenderNode("glassRegionBlurMenu") }
    val mr = with(LocalDensity.current) { menuRadius.toPx() }.coerceAtLeast(0.5f)
    val menuEffect = remember(mr) {
        android.graphics.RenderEffect.createBlurEffect(mr / BLUR_DOWNSCALE, mr / BLUR_DOWNSCALE, android.graphics.Shader.TileMode.CLAMP)
    }
    this.drawWithContent {
        drawContent()
        val list = if (includeRoot) reg.regions.entries.toList() + reg.rootRegions.entries else reg.regions.entries.toList()
        if (reduced || list.isEmpty()) return@drawWithContent
        val w = size.width.toInt(); val h = size.height.toInt()
        if (w <= 0 || h <= 0) return@drawWithContent
        DrawCount.hit(if (includeRoot) "Kök cam bulanıklığı" else "Katman cam bulanıklığı")
        node.setPosition(0, 0, w, h)
        val rc = node.beginRecording(w, h)
        val prev = drawContext.canvas
        try {
            drawContext.canvas = androidx.compose.ui.graphics.Canvas(rc)
            drawContent()
        } finally {
            drawContext.canvas = prev
            node.endRecording()
        }
        // İki katman: bulanıklık, içerik düğümünü saran ayrı düğümde (Haze kütüphanesindeki gibi). Bulanıklık 1/3
        // çözünürlükte hesaplanır (yarıçap da 1/3): bu güçlü bulanıklıkta görünüm aynı, ekran kartı yükü ~9 kat az.
        // Önceden tam çözünürlükte her karede hesaplanıyordu; menü açılışı 120 Hz'in altına düşüyordu.
        val ds = BLUR_DOWNSCALE
        val sw = (w / ds).toInt().coerceAtLeast(1); val sh = (h / ds).toInt().coerceAtLeast(1)
        fun record(n: android.graphics.RenderNode, e: android.graphics.RenderEffect) {
            n.setPosition(0, 0, sw, sh)
            n.setRenderEffect(e)
            n.beginRecording(sw, sh).also { it.scale(1f / ds, 1f / ds); it.drawRenderNode(node) }
            n.endRecording()
        }
        if (list.any { it.key !in reg.menu && it.key !in reg.strong }) record(blurNode, effect)
        if (list.any { it.key in reg.strong }) record(strongNode, strongEffect)
        if (list.any { it.key in reg.menu }) record(menuNode, menuEffect)
        fun blurFor(k: Any) = when (k) { in reg.menu -> menuNode; in reg.strong -> strongNode; else -> blurNode }
        fun android.graphics.Canvas.drawBlur(n: android.graphics.RenderNode) { save(); scale(ds, ds); drawRenderNode(n); restore() }
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            list.forEachIndexed { i, entry ->
                val rr = entry.value
                // Alanın gerçek şekli (menü/klasör: iOS sürekli köşe). Kırpma yerine kenar yumuşatmalı silme
                // kullanılır: Android'de yol ile kırpma köşeleri basamak basamak yapar.
                val shp = reg.shapes[entry.key] ?: RoundedCornerShape(rr.topLeftCornerRadius.x)
                val path = shp.androidPath(rr.left, rr.top, rr.width, rr.height, layoutDirection, this)
                // Alanın net içeriği silinir (sistem duvar kâğıdı görünür), yerine bulanık kopyası çizilir.
                // İçerik saydam olduğu için silmeden çizilirse net simgeler bulanık kopyanın altından görünür.
                val vis = reg.alphas[entry.key] ?: 1f
                if (vis <= 0.01f) return@forEachIndexed
                if (vis >= 0.99f) nc.drawPath(path, AaClearPaint)
                else nc.drawPath(path, fadePaint.apply { alpha = (vis * 255).toInt() })
                nc.saveLayerAlpha(rr.left, rr.top, rr.right, rr.bottom, (vis * 255).toInt())
                if (under != null) translate(rr.left, rr.top) {
                    drawBackdrop(under, underW, underH, Offset(rr.left, rr.top), area = Size(rr.width, rr.height))
                }
                val rw = rr.width.toInt(); val rh = rr.height.toInt()
                if (refr > 0.01f && rw > 4 && rh > 4) {
                    // Kırılma: alanın bulanık kopyası kendi düğümüne alınır, kenarında mercek gibi bükülür.
                    while (lensNodes.size <= i) {
                        lensNodes += android.graphics.RenderNode("glassLens")
                        lensShaders += GlassLens.newShader()
                    }
                    val ln = lensNodes[i]; val sh = lensShaders[i]
                    val l = rr.left.toInt(); val t = rr.top.toInt()
                    // Kayıt kenar bandı kadar geniş: iOS kalın kenarı görüntüyü kenarda dışarıdan bükerek alır.
                    val pad = GlassLens.padPx()
                    ln.setPosition(l - pad, t - pad, l + rw + pad, t + rh + pad)
                    GlassLens.configure(
                        sh, rw.toFloat(), rh.toFloat(), rr.topLeftCornerRadius.x, refr,
                        ios = true, px = pad.toFloat(), py = pad.toFloat(),
                    )
                    ln.setRenderEffect(android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content"))
                    val lc = ln.beginRecording(rw + pad * 2, rh + pad * 2)
                    lc.translate(-(l - pad).toFloat(), -(t - pad).toFloat())
                    lc.drawBlur(blurFor(entry.key))
                    ln.endRecording()
                    nc.drawRenderNode(ln)
                } else {
                    nc.drawBlur(blurFor(entry.key))
                }
                // Şeklin dışında kalan bulanık kopya yumuşak kenarla silinir.
                path.fillType = android.graphics.Path.FillType.INVERSE_WINDING
                nc.drawPath(path, AaClearPaint)
                nc.restore()
            }
        }
    }
}

/** Parlaklık ayarı: pozitifse beyaz, negatifse siyah ince bir katman ekler. */
fun Modifier.glassBrightness(b: Float): Modifier = when {
    b > 0.01f -> this.background(white(0.35f * b))
    b < -0.01f -> this.background(black(0.35f * -b))
    else -> this
}

/**
 * Açık tonlu buzlu cam panel (klasörler ve arşiv kutuları). Saydamlık, parlaklık, kenar ışığı ve
 * çizgi kalınlığı ayarlarını uygular.
 */
fun Modifier.lightGlass(shape: Shape, rimTop: Float, rimBottom: Float, fill: Float = 1f): Modifier = composed {
    val st = LocalLauncherSettings.current
    val op = st.glassOpacity * glassTintFactor(st.glassTint) * (if (LocalGlass.current.clear) 0.5f else 1f) * fill
    val glow = st.glassRimGlow
    this
        .contactShadow(shape, st.glassContactShadow)
        .smoothClip(shape)
        .reducedBackdrop()
        .background(Brush.verticalGradient(listOf(white(0.24f * op), white(0.15f * op))))
        .accentTint(st.glassAccent)
        .glassBrightness(st.glassBrightness)
        .darkEdge(shape, if (st.glassTone != "dark") 0f else st.glassEdgeDark, (st.glassRimWidth + 1.6f).dp)
        .then(
            if (st.glassRimWidth > 0f && glow > 0f) Modifier.border(
                st.glassRimWidth.dp,
                lightRim(rimTop * glow, rimBottom * glow * 0.5f, st.glassLightAngle, st.glassLightBack),
                shape,
            ) else Modifier
        )
}

/**
 * iOS 26 simge kenar ışığı (ekran görüntüsüyle karşılaştırıldı): yalnızca üst ve alt kenarın ORTASINDA çok ince
 * (~1 piksel), soluk bir aydınlık; köşelere doğru tamamen söner, yanlarda yok. Kalın ve köşeye dönen beyaz
 * çizgi iOS'ta yok. [glow] 0 ise hiçbir şey çizilmez.
 */
private fun Modifier.iosRim(shape: Shape, glow: Float, width: Dp): Modifier =
    // Widget ve dock kenar ışığı: simgelerle aynı, bir kez üretilen hazır görüntü (her karede ekran kartında
    // gölgelendiriciyle çizmek emülatörde grafik sürücüsünü kilitliyor, telefonda da kare başına yük getiriyordu).
    if (glow <= 0.01f || width < 0.05.dp) this else this.cachedGlassOverlay(shape, glow, width, material = false)


/** Şeklin köşe yarıçapı (px): yuvarlak dikdörtgen ise sol üst köşe, değilse kısa kenarın %30'u. */
internal fun outlineRadius(o: androidx.compose.ui.graphics.Outline): Float = when (o) {
    is androidx.compose.ui.graphics.Outline.Rounded -> o.roundRect.topLeftCornerRadius.x
    is androidx.compose.ui.graphics.Outline.Rectangle -> 0f
    is androidx.compose.ui.graphics.Outline.Generic -> {
        val b = o.path.getBounds(); minOf(b.width, b.height) * 0.3f
    }
}

/** Köşe yarıçapı (px): yumuşak köşeli şekilde kendi yarıçapı, değilse çizgi şeklinden. */
internal fun shapeRadiusPx(
    shape: Shape, size: Size, dir: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density,
): Float = (shape as? SquircleShape)?.let { with(density) { it.radius.toPx() } }
    ?.coerceAtMost(minOf(size.width, size.height) / 2f)
    ?: outlineRadius(shape.createOutline(size, dir, density))


/**
 * Tek yönden gelen ışığın cam kenarı: ışığa bakan kenar parlak, yanlar sönük, karşı kenar yalnızca
 * [back] oranında (iOS'taki çapraz köşe yansıması). [angle] derece: 0 üst, 90 sağ, 180 alt, 270 sol.
 */
internal fun lightRim(lit: Float, mid: Float, angle: Float, back: Float): Brush =
    LightRimBrush(lit.coerceIn(0f, 1f), mid.coerceIn(0f, 1f), (lit * back).coerceIn(0f, 1f), angle)

@Immutable
private data class LightRimBrush(val lit: Float, val mid: Float, val back: Float, val angle: Float) :
    androidx.compose.ui.graphics.ShaderBrush() {
    override fun createShader(size: Size): androidx.compose.ui.graphics.Shader {
        val r = Math.toRadians(angle.toDouble())
        val lx = kotlin.math.sin(r).toFloat()
        val ly = -kotlin.math.cos(r).toFloat()
        // Gradyan şeklin ışık yönündeki en uç noktasından karşı uca uzanır.
        val ext = kotlin.math.abs(lx) * size.width / 2f + kotlin.math.abs(ly) * size.height / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        val d = Offset(lx * ext, ly * ext)
        return androidx.compose.ui.graphics.LinearGradientShader(
            from = c + d, to = c - d,
            colors = listOf(white(lit), white((lit + mid) * 0.5f), white(mid), white(mid), white(back)),
            colorStops = listOf(0f, 0.18f, 0.38f, 0.62f, 1f),
        )
    }
}

/** Speküler parlamanın merkezi: ışık yönünde kenarın biraz içi (315° → eski sol üst konum). */
internal fun lightSpot(size: Size, angle: Float): Offset {
    val r = Math.toRadians(angle.toDouble())
    return Offset(
        size.width * (0.5f + 0.42f * kotlin.math.sin(r).toFloat()),
        size.height * (0.5f - 0.71f * kotlin.math.cos(r).toFloat()),
    )
}


/**
 * iOS 26/27 temas gölgesi: camın alt kenarının hemen altında ince, koyu bir çizgi (nesne ekrandan hafifçe
 * kalkmış gibi durur). Bulanıklık filtresi yerine şeklin aşağı kaydırılmış 3 kopyası azalan opaklıkla çizilir
 * (ucuz; 120 Hz'i etkilemez). Şeklin içi kırpılır: saydam camın arkasında koyuluk görünmez.
 */
fun Modifier.contactShadow(shape: Shape, amount: Float): Modifier =
    if (amount <= 0.01f) this
    else this.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val path = Path().apply { addOutline(outline) }
        val dp1 = density
        val steps = floatArrayOf(0.6f, 1.3f, 2.3f)
        val alphas = floatArrayOf(0.20f, 0.11f, 0.05f)
        onDrawBehind {
            clipPath(path, androidx.compose.ui.graphics.ClipOp.Difference) {
                for (i in steps.indices) {
                    translate(0f, steps[i] * dp1) { drawPath(path, black(alphas[i] * amount * 2f)) }
                }
            }
        }
    }


/** Duvar kâğıdı vurgu renginden hafif cam tonu (Ayarlar > Liquid Glass > Duvar kâğıdı rengi). */
fun Modifier.accentTint(amount: Float, fill: Float = 1f): Modifier = composed {
    if (amount <= 0.01f) this
    else {
        val c = Color(LocalAccent.current)
        this.background(Brush.verticalGradient(listOf(c.copy(alpha = 0.22f * amount * fill.coerceIn(0.4f, 1f)), c.copy(alpha = 0.12f * amount * fill.coerceIn(0.4f, 1f)))))
    }
}


/**
 * Yalnızca şeklin dışına düşen yumuşak gölge (iOS widget gölgesi gibi, hafif aşağıda). Saydam camın içinde
 * koyuluk bırakmaz. Bulanık yol bir kez hazırlanır; her karede yalnızca çizilir.
 */
fun Modifier.outsideShadow(shape: Shape, elevation: Dp): Modifier = this.drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    val blur = elevation.toPx() * 0.9f
    val dy = elevation.toPx() * 0.35f
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(46, 0, 0, 0)
        if (blur > 0.5f) maskFilter = android.graphics.BlurMaskFilter(blur, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    val ap = path.asAndroidPath()
    onDrawBehind {
        clipPath(path, androidx.compose.ui.graphics.ClipOp.Difference) {
            drawIntoCanvas { c ->
                c.nativeCanvas.save()
                c.nativeCanvas.translate(0f, dy)
                c.nativeCanvas.drawPath(ap, paint)
                c.nativeCanvas.restore()
            }
        }
    }
}




/** Simge üst katmanlarının (malzeme + kenar ışığı) hazır görüntüleri: boyut, şekil ve parlaklığa göre. */
private object IconOverlayCache {
    private val map = object : LinkedHashMap<String, androidx.compose.ui.graphics.ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, androidx.compose.ui.graphics.ImageBitmap>?) = size > 24
    }
    @Synchronized fun get(key: String, make: () -> androidx.compose.ui.graphics.ImageBitmap) = map.getOrPut(key, make)
}

/**
 * iOS 26 simge malzemesi + kenar ışığı tek hazır görüntüde (bkz. [iosMaterial], [iosRim]: görünüm aynı).
 * 44 dp'den küçük simgelerde çizilmez.
 */
internal fun Modifier.iosIconOverlay(shape: Shape, rimGlow: Float, rimWidth: Dp): Modifier =
    // Kenar ışığı burada çizilmez (simge katmanının içinde görünmüyordu); simgenin ÜSTÜNE ayrı katman: [iconRim].
    cachedGlassOverlay(shape, 0f, rimWidth, material = true)

/** Simgenin üst ve alt kenarındaki ince ışık; simge görüntüsünün üstüne ayrı bir katman olarak çizilir. */
internal fun Modifier.iconRim(shape: Shape, rimGlow: Float, rimWidth: Dp): Modifier =
    cachedGlassOverlay(shape, rimGlow, rimWidth, material = true, rimOnly = true)

/** Hazır görüntü olarak çizilen üst katman: [material] simge malzemesi + kenar parıltısı; false: yalnızca parıltı. */
private fun Modifier.cachedGlassOverlay(shape: Shape, rimGlow: Float, rimWidth: Dp, material: Boolean, rimOnly: Boolean = false): Modifier = this.drawWithCache {
    // Çok küçük simgelerde (klasör içi mini) çizilmez. Önceki 44 dp sınırı bazı telefonlarda ana ekran simgelerini de
    // dışarıda bırakıyordu: kenar ışığı hiç çizilmiyor, ayarı değiştirmek de etkisiz kalıyordu.
    if (size.minDimension < 26.dp.toPx() || size.width < 1f || size.height < 1f) return@drawWithCache onDrawWithContent { drawContent() }
    val wPx = size.width.toInt().coerceAtLeast(1)
    val hPx = size.height.toInt().coerceAtLeast(1)
    val rimPx = rimWidth.toPx()
    val key = "$wPx x $hPx|${shape.hashCode()}|${(rimGlow * 100).toInt()}|${(rimPx * 10).toInt()}|$material|$rimOnly"
    val img = IconOverlayCache.get(key) {
        val bmp = android.graphics.Bitmap.createBitmap(wPx, hPx, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val outline = shape.createOutline(Size(wPx.toFloat(), hPx.toFloat()), layoutDirection, this)
        val path = Path().apply { addOutline(outline) }.asAndroidPath()
        c.clipPath(path)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        if (material && !rimOnly) {
            // Malzeme: üstten alta hafif koyulaşma + kenarda yumuşak iç gölge.
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, hPx.toFloat(), intArrayOf(0, 0, 0x09000000), floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, wPx.toFloat(), hPx.toFloat(), p)
            p.shader = null
        }
        p.style = android.graphics.Paint.Style.STROKE
        // Kenardaki koyu iç gölge kaldırıldı: beyaz simgelerde içte etrafı saran gri bir çerçeve gibi görünüyordu
        // (iOS simgelerinde yok).
        // Kenar parıltısı (iOS 26 App Store simgesinden ölçüldü): üst kenarda simge renginden ~%35 parlak, hafif
        // camgöbeği-beyaz, ~2 px kalın ve içeri doğru yumuşakça sönen ışık; altta aynısı üsttekinin ~%60'ı.
        // Kenar ortasında (genişliğin ~%22–80'i) parlak, köşelerde yok.
        if (rimGlow > 0.01f && rimPx > 0.05f) {
            // iOS 26 ölçümü (simge ve widget): üst ve alt kenarda ~1 dp ince, beyazımsı yarı saydam çizgi (altındaki rengin
            // açık tonu gibi görünür), şekli izleyip köşe kavislerine kadar uzanır ve yan kenarlarda söner. Simgelerde ayrıca
            // üst kenarın hemen altında çok hafif bir aydınlık. Abartısız.
            val a = ((if (material) 0.38f else 0.45f) * rimGlow).coerceIn(0f, 1f)
            fun tint(x: Float) = android.graphics.Color.argb((x * 255).toInt(), 255, 255, 255)
            val w = (1.0f * density * (rimPx / (1.2f * density)).coerceIn(0.4f, 2.5f)).coerceAtLeast(1.5f)
            val rr = (shapeRadiusPx(shape, Size(wPx.toFloat(), hPx.toFloat()), layoutDirection, this) / wPx).coerceIn(0.08f, 0.32f)
            // Yatayda köşelere kadar (uçta ~%55), dikeyde köşe kavsinin yarısına kadar iner, yanlarda söner.
            val ends = 0x8C000000.toInt()
            val taper = android.graphics.LinearGradient(0f, 0f, wPx.toFloat(), 0f,
                intArrayOf(ends, android.graphics.Color.BLACK, android.graphics.Color.BLACK, ends),
                floatArrayOf(0f, rr, 1f - rr, 1f), android.graphics.Shader.TileMode.CLAMP)
            val band = (rr * wPx * 0.6f / hPx).coerceIn(0.03f, 0.2f)
            val vert = android.graphics.LinearGradient(0f, 0f, 0f, hPx.toFloat(),
                intArrayOf(tint(a), tint(a * 0.35f), 0, 0, tint(a * 0.35f), tint(a)),
                floatArrayOf(0f, band * 0.5f, band, 1f - band, 1f - band * 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            p.shader = android.graphics.ComposeShader(vert, taper, android.graphics.PorterDuff.Mode.DST_IN)
            p.strokeWidth = w * 2f // yarısı şeklin içinde (~1 dp görünür)
            c.drawPath(path, p)
            p.shader = null
            if (material) {
                // Üstten çok hafif aydınlatma: simge renginin üst kısmı birkaç ton açık başlar.
                p.style = android.graphics.Paint.Style.FILL
                p.shader = android.graphics.LinearGradient(0f, 0f, 0f, hPx * 0.28f, intArrayOf(tint(0.07f * rimGlow.coerceAtMost(1.5f)), 0), null, android.graphics.Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, wPx.toFloat(), hPx * 0.28f, p)
                p.shader = null
                p.style = android.graphics.Paint.Style.STROKE
            }
        }
        bmp.prepareToDraw()
        bmp.asImageBitmap()
    }
    onDrawWithContent {
        drawContent()
        drawImage(img, dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()))
    }
}

/**
 * Açılan katmanın (klasör, arşiv kategorisi, arama, widget galerisi) arkasındaki içeriğin bulanıklığı.
 * Önceden içerik tam çözünürlükte, her karede değişen yarıçapla bulanıklaştırılıyordu (RenderEffect yarıçapı
 * animasyonla değişince her kare baştan hesaplanır): klasör açılışı ve içindeki kaydırma 120 Hz'in altına düşüyordu.
 * Şimdi bulanık kopya 1/BLUR_DOWNSCALE çözünürlükte, SABİT yarıçapla çizilir (glassRegionBlur ile aynı yol);
 * geçişte net içerik söner, bulanık kopya belirir. Ekran kartı yükü ~16 kat az.
 */
fun Modifier.downsampledBlur(amount: () -> Float, radiusPx: () -> Float): Modifier = composed {
    val node = remember { android.graphics.RenderNode("downBlurContent") }
    val blurNode = remember { android.graphics.RenderNode("downBlur") }
    val lastR = remember { floatArrayOf(-1f) }
    this.drawWithContent {
        val a = amount().coerceIn(0f, 1f)
        val r = radiusPx()
        val w = size.width.toInt(); val h = size.height.toInt()
        if (a <= 0.003f || r < 0.5f || w <= 0 || h <= 0) { drawContent(); return@drawWithContent }
        DrawCount.hit("Arka plan bulanıklığı")
        node.setPosition(0, 0, w, h)
        val rc = node.beginRecording(w, h)
        val prev = drawContext.canvas
        try {
            drawContext.canvas = androidx.compose.ui.graphics.Canvas(rc)
            drawContent()
        } finally {
            drawContext.canvas = prev
            node.endRecording()
        }
        val ds = BLUR_DOWNSCALE
        val sw = (w / ds).toInt().coerceAtLeast(1); val sh = (h / ds).toInt().coerceAtLeast(1)
        if (lastR[0] != r) {
            lastR[0] = r
            blurNode.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(r / ds, r / ds, android.graphics.Shader.TileMode.CLAMP))
        }
        blurNode.setPosition(0, 0, sw, sh)
        blurNode.beginRecording(sw, sh).also { it.scale(1f / ds, 1f / ds); it.drawRenderNode(node) }
        blurNode.endRecording()
        val nc = drawContext.canvas.nativeCanvas
        // İçerik düğümünün kendi saydamlığına DOKUNULMAZ: bulanık kopyanın kaynağı da odur. Önceden net içeriği
        // söndürmek için düğümün saydamlığı azaltılıyordu; açılışın son karesinde ~%1'de kalıyor, bulanık kopya da
        // neredeyse görünmez oluyordu (120 Hz telefonda klasörün arkasında ana ekran hiç görünmüyordu).
        node.setAlpha(1f)
        if (a < 0.997f) {
            // Net içerik ayrı bir ara katmanda söner (bulanık kopyanın altından net kenarlar görünmesin).
            nc.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), ((1f - a) * 255f).toInt())
            nc.drawRenderNode(node)
            nc.restore()
        }
        blurNode.setAlpha(a)
        nc.save()
        nc.scale(ds, ds)
        nc.drawRenderNode(blurNode)
        nc.restore()
    }
}


/** Dolu (beyaz / koyu / hava durumu) widget'ların iOS 26 kenar ışığı: altta belirgin, üstte hafif ince parlak çizgi. */
@Composable
fun Modifier.widgetRim(shape: Shape): Modifier {
    val st = LocalLauncherSettings.current
    return this.iosRim(shape, st.iconRimGlow, (1.2f * st.iconRimWidth).dp)
}
