package dev.glass.launcher.ui

import androidx.compose.runtime.CompositionLocalProvider

import androidx.compose.ui.layout.onPlaced

import androidx.compose.ui.input.nestedscroll.nestedScroll

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.glass.launcher.data.LauncherSettings
import dev.glass.launcher.data.WidgetItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Widget sayfasının (iOS "Bugün" görünümü) açılma oranı: 0 = kapalı (ana ekran), 1 = tamamen açık.
 * İlk ana ekran sayfasında sağa kaydırınca parmakla birlikte açılır, bırakınca yayla yerine oturur.
 */
class TodayState {
    var progress by mutableFloatStateOf(0f)
        private set
    /** Ekran genişliği (px); kaydırma miktarını orana çevirmek için. */
    var widthPx = 1f
    /**
     * Sayfanın cam yerleşimi. Geçiş sürerken (arşivdeki gibi) sayfa hazır görüntü olarak kayar, widget camlarının
     * arkası sayfanın altındaki ince katmanda her karede doğru yerden çizilir.
     */
    val anchor = PageAnchor()
    /** Sayfa kayarak açılıyor/kapanıyor mu (yalnızca durum değişince okuyanları yeniler). */
    val moving by androidx.compose.runtime.derivedStateOf { hold || (progress > 0.001f && progress < 0.999f) }
    /**
     * Geçiş bittikten sonra kısa bir süre daha "kayıyor" sayılır (ana ekran sayfa kaydırmasındaki gibi): ertelenen işler
     * (camların kendi çizimi, saniye ibresi, hazır görüntünün bırakılması) sayfa tam otururken aynı karede yapılınca
     * sonda bir an duraksama hissi veriyordu.
     */
    var hold by mutableStateOf(false)
    private var anim: Job? = null
    /** Parmağın son hareket yönü (yakın geçmişe ağırlık veren toplam): bırakınca açılıp kapanmayı belirler. */
    private var recentDx = 0f

    fun dragBy(dx: Float) {
        anim?.cancel()
        recentDx = recentDx * 0.6f + dx
        progress = (progress + dx / widthPx.coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    /**
     * Parmak kalkınca (iOS gibi): parmak en son sağa gidiyorsa açılır, sola gidiyorsa kapanır; neredeyse
     * duruyorsa yarıyı geçip geçmediğine bakılır. Hız yalnızca animasyonun başlangıç hızı olarak kullanılır.
     */
    fun settle(scope: CoroutineScope, velocityX: Float) {
        val px = widthPx.coerceAtLeast(1f)
        val minMove = px * 0.004f
        val target = when {
            recentDx > minMove -> 1f
            recentDx < -minMove -> 0f
            else -> if (progress > 0.5f) 1f else 0f
        }
        recentDx = 0f
        val v = kotlin.math.abs(velocityX) / px * (if (target > progress) 1f else -1f)
        animateTo(scope, target, v)
    }

    fun open(scope: CoroutineScope) = animateTo(scope, 1f, 0f)
    fun close(scope: CoroutineScope) = animateTo(scope, 0f, 0f)

    /** Kapatmayı beklemeden hemen kapatır (ör. Home tuşu). */
    fun snapClosed() { anim?.cancel(); progress = 0f }

    private fun animateTo(scope: CoroutineScope, target: Float, velocity: Float) {
        anim?.cancel()
        if (progress == target) return
        anim = scope.launch {
            // Bitiş eşiği yarım piksel: varsayılan (0,01 = ekranın %1'i ≈ 12 px) sayfayı son pikselleri süzülmeden
            // yerine atlatıyordu; geçişin sonunda "dayanma" gibi görünüyordu. Ana ekran sayfa kaydırmasıyla aynı his.
            val th = (0.5f / widthPx.coerceAtLeast(1f)).coerceAtLeast(0.00005f)
            animate(progress, target, velocity, spring(dampingRatio = 1f, stiffness = 420f, visibilityThreshold = th)) { v, _ -> progress = v }
        }
    }
}

/**
 * Widget sayfası (iOS Bugün görünümü): bulanık duvar kâğıdı üstünde arama çubuğu, büyük tarih ve alt alta
 * widget'lar (küçükler yan yana iki tane, orta/büyükler tam genişlik). Altta "Düzenle".
 * Düzenleme modunda widget'lar sallanır, köşede "−" ile kaldırılır, sürüklenerek sıralanır.
 */
@Composable
fun TodayPage(
    state: TodayState,
    widgets: List<WidgetItem>,
    vm: LauncherViewModel,
    settings: LauncherSettings,
    edit: Boolean,
    jiggle: State<Float>,
    onOpenSearch: () -> Unit,
    onAddWidget: () -> Unit,
    onEdit: () -> Unit,
    onMenu: (WidgetItem, Rect) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val u = LocalPt.current
    val hm = LocalHomeMetrics.current ?: return
    val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val navBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    val editNow by rememberUpdatedState(edit)
    // Widget'ların ekrandaki alanları (sürükleyerek sıralama ve uzun basmanın widget'a mı boşluğa mı olduğu için).
    // Düz (gözlemlenmeyen) harita: kaydırırken her karede her widget için yazılıyordu; gözlemlenen durum haritası
    // her yazımda anlık görüntü işlemi yapıyordu. Yalnızca dokunma anında okunur, gözlemlenmesine gerek yok.
    val bounds = remember { HashMap<String, Rect>() }
    val hostView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.LaunchedEffect(widgets) {
        val ids = widgets.map { it.id }.toSet()
        bounds.keys.retainAll(ids)
    }

    val todayAnchor = state.anchor
    todayAnchor.shift = { Offset((state.progress - 1f) * state.widthPx, 0f) }
    // Geçişte camların arkasını alt katman çizer (HomeScreen); widget'lar kendi arkalarını çizmez, sayfa yeniden çizilmez.
    todayAnchor.holesActive = { state.moving }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationX = (state.progress - 1f) * size.width
                // Kayarken sayfa bir kez hazır görüntüye çizilir, sonra yalnızca bu görüntü taşınır (arşiv gibi).
                compositingStrategy = if (state.moving) androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                    else androidx.compose.ui.graphics.CompositingStrategy.Auto
            }
            .onPlaced { todayAnchor.coords = it }
            // Sola kaydırınca sayfa kapanır (dikey kaydırma içerikte kalır).
            .draggable(
                orientation = Orientation.Horizontal,
                state = rememberDraggableState { dx -> state.dragBy(dx) },
                onDragStopped = { v -> state.settle(scope, v) },
            )
            // Boş yere uzun basınca düzenleme modu (iOS gibi).
            .pointerInput(Unit) {
                detectTapGestures(onLongPress = { p ->
                    // Widget'ın üstündeyse onun menüsü açılır; düzenleme modu yalnızca boşlukta.
                    if (!editNow && bounds.values.none { it.contains(p) }) onEdit()
                })
            }
    ) {
    // Sayfa kayarak gelirken camlar (arama çubuğu, kartlar) bulanık kopyayı sayfanın o anki yerinden çizer
    // (önceden son konumdan çizildiği için "resmi önceden kopyalamış" gibi görünüyordu).
    CompositionLocalProvider(LocalPageAnchor provides todayAnchor) {
        // Yatayda ızgara 8 sütuna kadar çıkıyor; widget'lar dikeydeki gibi 4 sütun genişliğinde, ortada kalsın.
        val columns = hm.columns.coerceAtMost(4)
        val contentW = hm.widgetWidth(columns)
        val smallW = hm.widgetWidth(2)
        val gapX = contentW - smallW * 2f
        // iDroid ölçümü: Bugün sayfasında satırlar arası boşluk yan yana iki widget arasındaki boşlukla aynı (34 px).
        val gapY = gapX.coerceAtLeast(12.dp)
        var dragId by remember { mutableStateOf<String?>(null) }
        var dragOffset by remember { mutableStateOf(Offset.Zero) }
        // En üstteyken aşağı çekince arama açılır (klavyeyle), iOS gibi. Sayfa aşağı kaydırılmışsa önce yukarı kayar.
        val pullPx = with(density) { (u * 70f).toPx() }
        val openSearchNow by rememberUpdatedState(onOpenSearch)
        val pullToSearch = remember(pullPx) {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                var acc = 0f
                var fired = false
                override fun onPreScroll(available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                    if (available.y < 0f) acc = 0f
                    return Offset.Zero
                }
                override fun onPostScroll(consumed: Offset, available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                    if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput && available.y > 0f && !fired && !editNow) {
                        acc += available.y
                        if (acc > pullPx) { fired = true; acc = 0f; openSearchNow() }
                    }
                    return Offset.Zero
                }
                override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                    acc = 0f; fired = false
                    return androidx.compose.ui.unit.Velocity.Zero
                }
            }
        }

        // iOS gibi esnek: en üstte/altta çekmeye devam edince içerik direnç artarak kayar, bırakınca geri döner.
        val rb = rememberRubberBand()
        rb.extent = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        // Arama çubuğunun üst kenarı, ana ekrandaki ilk simge satırının üst kenarıyla aynı hizada. Çubuk SABİT kalır
        // (uygulama arşivindeki gibi): widget'lar kayarken altında yumuşakça solarak kaybolur.
        val searchTop = maxOf(statusTop + u * 6f, hm.firstTop)
        val searchH = u * 43f
        val listScroll = rememberScrollState()
        // Dikey kaydırmanın gerçek kare ölçümü: Ayarlar > Performans'ta "Widget sayfası (kaydırma)" olarak görünür.
        MeasureFrames(listScroll.isScrollInProgress, "Widget sayfası (kaydırma)")
        Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = searchTop + searchH)
                .todayEdgeFade(u * 16f)
                .nestedScroll(rb.connection)
                .nestedScroll(pullToSearch)
                .verticalScroll(listScroll)
                .padding(top = u * 16f, bottom = navBottom + u * 28f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        Column(Modifier.fillMaxWidth().rubberY(rb), horizontalAlignment = Alignment.CenterHorizontally) {
            // Bugünün tarihi (büyük): üstte gün adı, altında gün ve ay. Yalnızca sayfa boşken; widget eklenince kalkar.
            val today = remember { LocalDate.now() }
            val tr = remember { Locale("tr", "TR") }
            if (widgets.isEmpty()) Column(Modifier.width(contentW).padding(top = u * 6f, bottom = u * 18f)) {
                Text(
                    today.format(DateTimeFormatter.ofPattern("EEEE", tr)).replaceFirstChar { it.titlecase(tr) },
                    color = ink(Color(0xD9FFFFFF)), fontSize = (u.value * 17f).sp, fontWeight = FontWeight.SemiBold,
                    fontFamily = AppFont, style = TextStyle(shadow = IosTextShadow),
                )
                Text(
                    today.format(DateTimeFormatter.ofPattern("d MMMM", tr)),
                    color = ink(Color.White), fontSize = (u.value * 34f).sp, fontWeight = FontWeight.Bold,
                    fontFamily = AppFont, style = TextStyle(shadow = IosTextShadow),
                )
            }

            if (widgets.isEmpty()) {
                // Boş sayfa: kısa açıklama ve "Widget Ekle".
                Column(
                    Modifier
                        .width(contentW)
                        .liquidGlass(widgetShape(widgetCorner()), settings.panelGlassStrength, 0.dp, overlay = true)
                        .padding(u * 20f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Henüz widget yok", color = ink(Color.White), fontSize = (u.value * 17f).sp,
                        fontWeight = FontWeight.SemiBold, fontFamily = AppFont,
                    )
                    Spacer(Modifier.height(u * 6f))
                    Text(
                        "Saat, takvim, hava durumu gibi widget'ları buraya ekleyebilirsin.",
                        color = ink(Color(0xCCFFFFFF)), fontSize = (u.value * 14f).sp, fontFamily = AppFont,
                    )
                    Spacer(Modifier.height(u * 14f))
                    TodayButton("Widget Ekle", settings) { onAddWidget() }
                }
            } else {
                // Satırlar: küçük (≤2 sütun) widget'lar ikişer yan yana, diğerleri tam genişlikte.
                val rows = remember(widgets) {
                    val out = ArrayList<List<WidgetItem>>()
                    var pending: WidgetItem? = null
                    for (w in widgets) {
                        if (w.spanX <= 2) {
                            if (pending == null) pending = w else { out += listOf(pending, w); pending = null }
                        } else {
                            pending?.let { out += listOf(it); pending = null }
                            out += listOf(w)
                        }
                    }
                    pending?.let { out += listOf(it) }
                    out
                }
                rows.forEachIndexed { ri, row ->
                    if (ri > 0) Spacer(Modifier.height(gapY))
                    Row(Modifier.width(contentW), horizontalArrangement = Arrangement.spacedBy(gapX)) {
                        row.forEach { w ->
                            val ww = if (w.spanX <= 2) smallW else contentW
                            val wh = hm.widgetHeight(w.spanY.coerceAtLeast(1))
                            val sign = remember(w.id) { if ((w.id.hashCode() and 1) == 0) 1f else -1f }
                            val dragging = dragId == w.id
                            Box(
                                Modifier
                                    .zIndex(if (dragging) 1f else 0f)
                                    .onGloballyPositioned { bounds[w.id] = it.boundsInRoot() }
                                    .graphicsLayer {
                                        if (dragging) { translationX = dragOffset.x; translationY = dragOffset.y; scaleX = 1.04f; scaleY = 1.04f }
                                        rotationZ = if (edit && !dragging) jiggle.value * sign * 0.5f else 0f
                                    }
                                    .then(
                                        if (edit) Modifier.pointerInput(w.id) {
                                            // Düzenleme modunda doğrudan sürükleyerek sıralama.
                                            detectDragGestures(
                                                onDragStart = { dragId = w.id; dragOffset = Offset.Zero },
                                                onDrag = { c, d -> c.consume(); dragOffset += d },
                                                onDragEnd = {
                                                    val from = bounds[w.id]
                                                    if (from != null) {
                                                        val drop = from.center + dragOffset
                                                        val target = widgets.minByOrNull { o ->
                                                            val b = bounds[o.id] ?: return@minByOrNull Float.MAX_VALUE
                                                            (b.center - drop).getDistance()
                                                        }
                                                        val to = widgets.indexOfFirst { it.id == target?.id }
                                                        if (to >= 0 && target?.id != w.id) vm.editLayout { it.moveTodayWidget(w.id, to) }
                                                    }
                                                    dragId = null; dragOffset = Offset.Zero
                                                },
                                                onDragCancel = { dragId = null; dragOffset = Offset.Zero },
                                            )
                                        } else Modifier.pointerInput(w.id) {
                                            // Basılı tutunca widget menüsü (boyut, düzenle, kaldır).
                                            detectTapGestures(
                                                onLongPress = { bounds[w.id]?.let { r -> onMenu(w, r) } },
                                                // Dokununca ilgili uygulama (launcher widget'ları; sistem widget'ları kendileri yönetir).
                                                onTap = if (w.kind != dev.glass.launcher.data.WidgetKind.System && w.stack.isEmpty()) {
                                                    { vm.openWidget(w, hostView, bounds[w.id]) }
                                                } else null,
                                            )
                                        }
                                    ),
                            ) {
                                CompositionLocalProvider(LocalLibraryGlass provides true) {
                                    WidgetBody(w, vm, ww, wh, settings.glassStrength)
                                }
                                if (edit) {
                                    // iOS: sol üst köşede "−" ile kaldırma.
                                    Box(
                                        Modifier
                                            .offset(x = (-8).dp, y = (-8).dp)
                                            .size(24.dp)
                                            .background(Color(0xE6E5E5EA), CircleShape)
                                            .clickable { vm.removeWidget(w) },
                                        contentAlignment = Alignment.Center,
                                    ) { GlyphIcon(Glyph.Minus, Color(0xFF1C1C1E), 14.dp) }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(u * 26f))
                if (!edit) TodayButton("Düzenle", settings) { onEdit() }
                else TodayButton("Widget Ekle", settings) { onAddWidget() }
            }
        }
        }
        // Sabit arama çubuğu (dokununca launcher araması açılır). Düzenleme modunda iOS gibi kaybolur: üstteki
        // "+" ve "Bitti" düğmeleri onun yerine geçer (üst üste binmesinler).
        val searchAlpha by androidx.compose.animation.core.animateFloatAsState(
            if (edit) 0f else 1f, androidx.compose.animation.core.tween(180), label = "todaySearch",
        )
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = searchTop)
                .width(contentW)
                .height(searchH)
                .graphicsLayer { alpha = searchAlpha; scaleX = 0.94f + 0.06f * searchAlpha; scaleY = scaleX }
                .liquidGlass(CircleShape, settings.panelGlassStrength, 0.dp, overlay = true)
                .clickable(remember { MutableInteractionSource() }, null, enabled = !edit) { onOpenSearch() }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchGlyph(ink(Color(0xCCFFFFFF)), u * 17f)
            Spacer(Modifier.width(8.dp))
            Text("Ara", color = ink(Color(0xB3FFFFFF)), fontSize = 17.sp, fontFamily = AppFont, style = TextStyle(shadow = IosTextShadow))
        }
        }
    }
    }
}

@Composable
private fun TodayButton(text: String, settings: LauncherSettings, onClick: () -> Unit) {
    val u = LocalPt.current
    Box(
        Modifier
            .height(u * 36f)
            .liquidGlass(CircleShape, settings.panelGlassStrength, 0.dp, overlay = true)
            .clickable(onClick = onClick)
            .padding(horizontal = u * 18f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = ink(Color.White), fontSize = (u.value * 15f).sp, fontWeight = FontWeight.SemiBold,
            fontFamily = AppFont, style = TextStyle(shadow = IosTextShadow),
        )
    }
}

/** Yardımcı: dp genişliği için widget köşesi (Widgets.kt ile aynı kural). */


/** Widget sayfası: kayan içerik üst kenarda (sabit arama çubuğunun altında) yumuşakça solar. */
private fun Modifier.todayEdgeFade(top: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val h = size.height
        if (h <= 0f) return@drawWithContent
        val t = (top.toPx() / h).coerceIn(0f, 0.5f)
        drawRect(
            androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color.Transparent, t to Color.Black),
            blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
        )
    }
