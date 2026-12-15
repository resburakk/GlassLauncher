package dev.glass.launcher.recents

import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.content.ComponentName
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.util.Log

/** Son kullanılanlardaki bir görev. */
data class RecentTask(
    val taskId: Int,
    val pkg: String,
    val component: ComponentName?,
    val label: String,
    val lastActive: Long,
)

/**
 * Son kullanılan görevler (Honor/MagicOS son kullanılanlar ekranının aynısı için). Sıradan bir uygulama görev listesini
 * ve görev görüntülerini alamaz; Shizuku üzerinden (ADB yetkisiyle) sistemin gizli IActivityTaskManager arayüzü
 * çağrılır: getRecentTasks, getTaskSnapshot, startActivityFromRecents, removeTask.
 * Yöntem imzaları Android sürümüne göre değiştiği için ada göre bulunur ve parametre sayısına göre çağrılır.
 */
object RecentTasks {
    private const val TAG = "GlassRecents"
    @Volatile private var atm: Any? = null
    @Volatile var appCtx: android.content.Context? = null
    @Volatile var lastError: String = ""
        private set

    private fun exempt() {
        runCatching { org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("L") }
            .onFailure { Log.w(TAG, "gizli API muafiyeti: ${it.message}") }
    }

    /** Shizuku hazır mı (çalışıyor ve izin verilmiş). */
    fun ready(): Boolean = dev.glass.launcher.service.SystemHeadsUp.shizukuState() == 2

    private fun service(): Any? {
        atm?.let { return it }
        return runCatching {
            exempt()
            val raw: IBinder = rikka.shizuku.SystemServiceHelper.getSystemService("activity_task")
                ?: error("activity_task hizmeti yok")
            val wrapped = rikka.shizuku.ShizukuBinderWrapper(raw)
            val stub = Class.forName("android.app.IActivityTaskManager\$Stub")
            stub.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)
        }.onFailure { lastError = "hizmet: ${it.cause?.message ?: it.message}"; Log.w(TAG, lastError) }.getOrNull().also { atm = it }
    }

    private fun method(name: String) = service()?.javaClass?.methods?.filter { it.name == name }.orEmpty()

    private fun userId(): Int = android.os.Process.myUserHandle().hashCode()

    /** En son kullanılan önce; launcher'ın kendisi ve ana ekran görevleri hariç. */
    fun list(ctx: android.content.Context, max: Int = 30): List<RecentTask> {
        appCtx = ctx.applicationContext
        val s = service() ?: return emptyList()
        return runCatching {
            val m = method("getRecentTasks").firstOrNull() ?: error("getRecentTasks yok")
            // RECENT_WITH_EXCLUDED değil; RECENT_IGNORE_UNAVAILABLE = 0x0002
            val res = when (m.parameterTypes.size) {
                3 -> m.invoke(s, max, 0x0002, userId())
                else -> error("getRecentTasks imzası: ${m.parameterTypes.size} parametre")
            }
            @Suppress("UNCHECKED_CAST")
            val items = res.javaClass.getMethod("getList").invoke(res) as List<Any>
            val pm = ctx.packageManager
            items.mapNotNull { info ->
                val id = info.javaClass.getField("taskId").getInt(info).takeIf { it >= 0 }
                    ?: info.javaClass.getField("persistentId").getInt(info)
                val base = info.javaClass.getField("baseIntent").get(info) as? android.content.Intent
                val top = runCatching { info.javaClass.getField("topActivity").get(info) as? ComponentName }.getOrNull()
                val comp = base?.component ?: top
                val pkg = comp?.packageName ?: return@mapNotNull null
                if (pkg == ctx.packageName || pkg == dev.glass.launcher.RecentsTracker.recentsPkg) return@mapNotNull null
                if (base?.hasCategory(android.content.Intent.CATEGORY_HOME) == true) return@mapNotNull null
                val last = runCatching { info.javaClass.getField("lastActiveTime").getLong(info) }.getOrDefault(0L)
                val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                RecentTask(id, pkg, comp, label, last)
            }.also { lastError = "" }
        }.getOrElse { lastError = "liste: ${it.cause?.message ?: it.message}"; Log.w(TAG, lastError); emptyList() }
    }

    @Volatile private var wm: Any? = null
    private fun windowService(): Any? {
        wm?.let { return it }
        return runCatching {
            exempt()
            val raw: IBinder = rikka.shizuku.SystemServiceHelper.getSystemService("window") ?: error("window hizmeti yok")
            Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, rikka.shizuku.ShizukuBinderWrapper(raw))
        }.getOrNull().also { wm = it }
    }

    @Volatile private var snapMgr: Any? = null

    /**
     * Android 16: görev görüntüleri ayrı bir arayüzden verilir (IActivityTaskManager.getTaskSnapshotManager()).
     * Dönen nesnenin bağlantısı da Shizuku üzerinden (ADB yetkisiyle) sarılır; yoksa çağrı launcher yetkisiyle
     * gider ve reddedilir.
     */
    private fun snapshotManager(): Any? {
        snapMgr?.let { return it }
        return runCatching {
            val s = service() ?: return null
            val m = s.javaClass.methods.firstOrNull { it.name == "getTaskSnapshotManager" } ?: return null
            val mgr = m.invoke(s) ?: return null
            val binder = mgr.javaClass.getMethod("asBinder").invoke(mgr) as IBinder
            val desc = binder.interfaceDescriptor ?: error("arayüz adı yok")
            Class.forName("$desc\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, rikka.shizuku.ShizukuBinderWrapper(binder))
        }.onFailure { Log.w(TAG, "görüntü yöneticisi: ${it.cause?.message ?: it.message}") }.getOrNull().also { snapMgr = it }
    }

    /** Tanı: hizmetlerde adında "napshot" geçen yöntemler ve parametre türleri. */
    fun snapshotMethods(): String = listOfNotNull(service()?.let { "atm" to it }, windowService()?.let { "wm" to it }, snapshotManager()?.let { "yönetici" to it })
        .joinToString("; ") { (n, o) ->
            n + ": " + o.javaClass.methods.filter { it.name.contains("napshot") }
                .joinToString { m -> m.name + "(" + m.parameterTypes.joinToString(",") { it.simpleName } + ")" }
        }

    /** Tanı: son görüntü çağrısının döndürdüğü şey. */
    @Volatile private var lastReturn = ""

    private fun bitmapOf(snap: Any?): Bitmap? {
        if (snap == null) { lastReturn = "null"; return null }
        val cls = snap.javaClass
        // Arabellek: HardwareBuffer döndüren parametresiz bir yöntem ya da HardwareBuffer türünde bir alan.
        val hb = runCatching {
            cls.methods.firstOrNull { it.parameterTypes.isEmpty() && it.returnType == android.hardware.HardwareBuffer::class.java }
                ?.invoke(snap) as? android.hardware.HardwareBuffer
        }.getOrNull() ?: runCatching {
            var c: Class<*>? = cls
            var found: android.hardware.HardwareBuffer? = null
            while (c != null && found == null) {
                c.declaredFields.firstOrNull { it.type == android.hardware.HardwareBuffer::class.java }?.let { f ->
                    f.isAccessible = true; found = f.get(snap) as? android.hardware.HardwareBuffer
                }
                c = c.superclass
            }
            found
        }.getOrNull()
        if (hb == null) {
            lastReturn = cls.simpleName + " (arabellek yok; yöntemler: " +
                cls.methods.filter { it.parameterTypes.isEmpty() && it.name.startsWith("get") }.joinToString(",") { it.name } + ")"
            return null
        }
        val cs = runCatching {
            cls.methods.firstOrNull { it.parameterTypes.isEmpty() && it.returnType == android.graphics.ColorSpace::class.java }?.invoke(snap) as? android.graphics.ColorSpace
        }.getOrNull()
        val b = runCatching { Bitmap.wrapHardwareBuffer(hb, cs ?: android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)) }
            .onFailure { lastReturn = "arabellek ${hb.width}x${hb.height} çevrilemedi: ${it.message}" }.getOrNull()
        if (b == null && lastReturn.isEmpty()) lastReturn = "arabellek ${hb.width}x${hb.height}, kullanım ${hb.usage}: bitmap'e çevrilemedi"
        return b
    }

    /** (int görev, boolean...) imzalı bir görüntü yöntemini çağırır; diğer parametreler false/0/null. */
    private fun callSnap(target: Any, m: java.lang.reflect.Method, taskId: Int, lowRes: Boolean): Any? {
        val p = m.parameterTypes
        if (p.isEmpty() || p[0] != Int::class.javaPrimitiveType) return null
        val args = arrayOfNulls<Any>(p.size)
        args[0] = taskId
        for (k in 1 until p.size) args[k] = when (p[k]) {
            Boolean::class.javaPrimitiveType -> if (k == 1) lowRes else (m.name.startsWith("get")) // takeSnapshotIfNeeded = true
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            else -> null
        }
        return m.invoke(target, *args)
    }

    /**
     * Görevin son görüntüsü (sistemin son kullanılanlar için tuttuğu); alınamazsa null. Android 16 / MagicOS'ta
     * IActivityTaskManager.getTaskSnapshot yok (telefonda denendi): adında "napshot" geçen yöntemler sırayla denenir.
     */
    fun snapshot(taskId: Int, lowRes: Boolean = false): Bitmap? {
        val cands = buildList {
            // Android 16: ayrı görüntü yöneticisinin get/take…Snapshot yöntemleri (ilk parametre görev numarası).
            snapshotManager()?.let { g ->
                g.javaClass.methods.filter { (it.name.startsWith("get") || it.name.startsWith("take")) && it.name.contains("napshot") &&
                    it.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType }
                    .sortedBy { if (it.name.startsWith("get")) 0 else 1 }
                    .forEach { add(g to it) }
            }
            service()?.let { s -> s.javaClass.methods.filter { it.name == "getTaskSnapshot" }.forEach { add(s to it) } }
            service()?.let { s -> s.javaClass.methods.filter { it.name == "takeTaskSnapshot" }.forEach { add(s to it) } }
            windowService()?.let { w -> w.javaClass.methods.filter { it.name.contains("TaskSnapshot") && it.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType }.forEach { add(w to it) } }
            service()?.let { s -> s.javaClass.methods.filter { it.name.contains("napshot") && it.name != "getTaskSnapshot" && it.name != "takeTaskSnapshot" &&
                it.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType }.forEach { add(s to it) } }
        }
        val errs = ArrayList<String>()
        lastReturn = ""
        // Görüntü önbellekte yoksa sistemden çektir (Android 16: IWindowManager.snapshotTaskForRecents(görev)).
        windowService()?.let { w ->
            w.javaClass.methods.firstOrNull { it.name == "snapshotTaskForRecents" && it.parameterTypes.size == 1 }?.let { m ->
                runCatching { m.invoke(w, taskId) }.onFailure { errs += "snapshotTaskForRecents: " + (it.cause?.message ?: it.message) }
            }
        }
        // Android 16 görüntü yöneticisi: getTaskSnapshot(görev, enGeçYakalamaZamanı, çözünürlük). Çözünürlük 0 kabul
        // edilmiyor ("Invalidate resolution=0", telefonda görüldü): 1 = herhangi, 2 = yüksek, 3 = düşük denenir.
        for ((t, m) in cands) {
            val p = m.parameterTypes
            if (m.name != "getTaskSnapshot" || p.size != 3 || p[1] != Long::class.javaPrimitiveType || p[2] != Int::class.javaPrimitiveType) continue
            for (res in if (lowRes) intArrayOf(3, 1, 2) else intArrayOf(1, 2, 3)) {
                val b = runCatching { bitmapOf(m.invoke(t, taskId, 0L, res)) }
                    .onFailure { errs += "getTaskSnapshot(çöz=$res): " + (it.cause?.message ?: it.message) }.getOrNull()
                if (b == null && lastReturn.isNotEmpty()) errs += "getTaskSnapshot(çöz=$res) → $lastReturn"
                if (b != null) { snapMethod = "getTaskSnapshot(çözünürlük $res)"; return b }
            }
        }
        // Görüntü önbellekte yoksa sistemden yenisini iste: takeTaskSnapshot(görev, …) — boolean'ların farklı birleşimleri.
        for ((t, m) in cands) {
            val p = m.parameterTypes
            if (m.name != "takeTaskSnapshot" || p.isEmpty() || p.drop(1).any { it != Boolean::class.javaPrimitiveType }) continue
            val n = p.size - 1
            for (mask in 0 until (1 shl n)) {
                val args = arrayOfNulls<Any>(p.size); args[0] = taskId
                for (k in 0 until n) args[k + 1] = (mask shr k) and 1 == 1
                val b = runCatching { bitmapOf(m.invoke(t, *args)) }
                    .onFailure { if (mask == 0) errs += "takeTaskSnapshot: " + (it.cause?.message ?: it.message) }.getOrNull()
                if (b == null && mask == 0 && lastReturn.isNotEmpty()) errs += "takeTaskSnapshot(${args.drop(1).joinToString(",")}) → $lastReturn"
                if (b != null) { snapMethod = "takeTaskSnapshot(${args.drop(1).joinToString(",")})"; return b }
            }
        }
        for ((t, m) in cands) {
            if (m.name == "getTaskSnapshot" && m.parameterTypes.size == 3 && m.parameterTypes[1] == Long::class.javaPrimitiveType) continue
            if (m.name == "takeTaskSnapshot") continue
            val b = runCatching { bitmapOf(callSnap(t, m, taskId, lowRes)) }
                .onFailure { errs += m.name + ": " + (it.cause?.message ?: it.message) }.getOrNull()
            if (b != null) { snapMethod = m.name + "(" + m.parameterTypes.size + ")"; return b }
        }
        lastError = "görüntü alınamadı. Denenen: " + (if (cands.isEmpty()) "yok" else cands.joinToString { it.second.name }) +
            (if (errs.isNotEmpty()) ". Hatalar: " + errs.joinToString(" | ") else "") + ". Yöntemler: " + snapshotMethods()
        Log.w(TAG, lastError)
        return null
    }

    /** Tanı: görüntünün alındığı yöntem. */
    @Volatile var snapMethod: String = ""

    // ---------------------------------------------------------------- önbellek (kartlar boş açılmasın)

    /** Son alınan görev listesi ve görüntüleri: ekran açılınca kartlar ilk karede dolu çizilir. */
    @Volatile var cachedList: List<RecentTask> = emptyList()
    val cachedShots = java.util.concurrent.ConcurrentHashMap<Int, Bitmap>()
    private val prefetching = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Uygulama simgeleri: başlıkta ilk karede simge olsun (önceden yazı önce, simge sonra geliyordu). */
    val cachedIcons = java.util.concurrent.ConcurrentHashMap<String, androidx.compose.ui.graphics.ImageBitmap>()
    /** Ayrı pencerenin bulanık arka planı: ilk karede hazır olsun (önceden her açılışta yeniden hesaplanıyor,
     *  ilk karelerde siyah/net duvar kâğıdı görünüyordu). */
    @Volatile var cachedBlur: dev.glass.launcher.data.Blurred? = null
    @Volatile private var blurStamp = -1L

    fun iconOf(ctx: android.content.Context, pkg: String): androidx.compose.ui.graphics.ImageBitmap? =
        cachedIcons[pkg] ?: runCatching {
            ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
        }.getOrNull()?.also { cachedIcons[pkg] = it }

    /** Bulanık duvar kâğıdını (değiştiyse) yeniden hazırlar. Arka plan iş parçacığında çağrılır. */
    fun refreshBlur(ctx: android.content.Context) {
        val app = ctx.applicationContext as? dev.glass.launcher.LauncherApp ?: return
        val f = java.io.File(ctx.filesDir, "wallpaper.img")
        val stamp = if (f.exists()) f.lastModified() xor f.length() else 0L
        if (stamp == blurStamp && cachedBlur != null) return
        runCatching { kotlinx.coroutines.runBlocking { app.wallpaperRepository.loadBlurred() } }.getOrNull()?.let {
            cachedBlur = it
            blurStamp = stamp
        }
    }

    /** Arka planda listeyi ve görüntüleri hazırlar (launcher öne geldiğinde çağrılır). */
    fun prefetch(ctx: android.content.Context) {
        if (!ready() || !prefetching.compareAndSet(false, true)) return
        Thread {
            try {
                runCatching { refreshBlur(ctx) }
                val l = list(ctx)
                l.forEach { iconOf(ctx, it.pkg) }
                cachedList = l
                val ids = l.map { it.taskId }.toSet()
                cachedShots.keys.retainAll(ids)
                l.take(8).forEach { t -> snapshot(t.taskId)?.let { cachedShots[t.taskId] = it } }
            } finally { prefetching.set(false) }
        }.start()
    }

    /** Görevi kaldığı yerden öne getirir. */
    fun open(taskId: Int, options: android.os.Bundle? = null): Boolean {
        val s = service() ?: return false
        return runCatching {
            val m = method("startActivityFromRecents").firstOrNull() ?: error("startActivityFromRecents yok")
            // Sistem açılış animasyonu yok: kartımız zaten tam ekrana büyüdü, uygulama aynı yerde doğrudan görünür
            // (önceden sistem uygulamayı ikinci kez yuvarlak pencereyle büyütüyordu).
            val opts = options ?: android.app.ActivityOptions.makeCustomAnimation(appCtx ?: return@runCatching false, 0, 0).toBundle()
            m.invoke(s, taskId, opts)
            true
        }.getOrElse { lastError = "açma: ${it.cause?.message ?: it.message}"; Log.w(TAG, lastError); false }
    }

    /** Görevi kapatır (son kullanılanlardan kaldırır). */
    fun remove(taskId: Int): Boolean {
        cachedShots.remove(taskId)
        cachedList = cachedList.filter { it.taskId != taskId }
        val s = service() ?: return false
        return runCatching {
            val m = method("removeTask").firstOrNull { it.parameterTypes.size == 1 } ?: error("removeTask yok")
            m.invoke(s, taskId) as? Boolean ?: true
        }.getOrElse { lastError = "kapatma: ${it.cause?.message ?: it.message}"; Log.w(TAG, lastError); false }
    }

    /** Shizuku izni yoksa ister; sonuç ana iş parçacığında (true = hazır). */
    fun requestPermission(done: (Boolean) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        when (dev.glass.launcher.service.SystemHeadsUp.shizukuState()) {
            2 -> done(true)
            0 -> done(false)
            else -> {
                val code = 7302
                val l = object : rikka.shizuku.Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != code) return
                        rikka.shizuku.Shizuku.removeRequestPermissionResultListener(this)
                        main.post { done(grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) }
                    }
                }
                rikka.shizuku.Shizuku.addRequestPermissionResultListener(l)
                runCatching { rikka.shizuku.Shizuku.requestPermission(code) }.onFailure { done(false) }
            }
        }
    }
}
