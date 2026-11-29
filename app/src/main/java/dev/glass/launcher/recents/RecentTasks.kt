package dev.glass.launcher.recents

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
                if (pkg == ctx.packageName) return@mapNotNull null
                if (base?.hasCategory(android.content.Intent.CATEGORY_HOME) == true) return@mapNotNull null
                val last = runCatching { info.javaClass.getField("lastActiveTime").getLong(info) }.getOrDefault(0L)
                val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                RecentTask(id, pkg, comp, label, last)
            }.also { lastError = "" }
        }.getOrElse { lastError = "liste: ${it.cause?.message ?: it.message}"; Log.w(TAG, lastError); emptyList() }
    }

    /** Görevin son görüntüsü (sistemin son kullanılanlar için tuttuğu); alınamazsa null. */
    fun snapshot(taskId: Int, lowRes: Boolean = false): Bitmap? {
        val s = service() ?: return null
        return runCatching {
            val ms = method("getTaskSnapshot")
            val m = ms.firstOrNull() ?: error("getTaskSnapshot yok")
            val snap = when (m.parameterTypes.size) {
                2 -> m.invoke(s, taskId, lowRes)
                3 -> m.invoke(s, taskId, lowRes, true)
                else -> error("getTaskSnapshot imzası: ${m.parameterTypes.size}")
            } ?: return null
            val hb = snap.javaClass.getMethod("getHardwareBuffer").invoke(snap) as? android.hardware.HardwareBuffer ?: return null
            val cs = runCatching { snap.javaClass.getMethod("getColorSpace").invoke(snap) as? android.graphics.ColorSpace }.getOrNull()
            Bitmap.wrapHardwareBuffer(hb, cs ?: android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }.getOrElse { lastError = "görüntü: ${it.cause?.message ?: it.message}"; Log.w(TAG, lastError); null }
    }

    /** Görevi kaldığı yerden öne getirir. */
    fun open(taskId: Int, options: android.os.Bundle? = null): Boolean {
        val s = service() ?: return false
        return runCatching {
            val m = method("startActivityFromRecents").firstOrNull() ?: error("startActivityFromRecents yok")
            m.invoke(s, taskId, options)
            true
        }.getOrElse { lastError = "açma: ${it.cause?.message ?: it.message}"; Log.w(TAG, lastError); false }
    }

    /** Görevi kapatır (son kullanılanlardan kaldırır). */
    fun remove(taskId: Int): Boolean {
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
