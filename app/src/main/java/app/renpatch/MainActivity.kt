package app.renpatch

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.widget.*
import java.io.*
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

class MainActivity : Activity() {
  lateinit var log: TextView
  var pkg: String? = null
  val mods = mutableListOf<Pair<String, () -> InputStream>>()
  val apk get() = File(cacheDir, "in.apk")
  val patched get() = File(cacheDir, "patched.apk")
  val ACT = "app.renpatch.INSTALL"

  fun say(s: String) = runOnUiThread { log.append(s + "\n") }
  fun name(u: Uri) = contentResolver.query(u, null, null, null, null)?.use {
    if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } ?: "file"

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 32) }
    log = TextView(this)
    fun btn(t: String, f: () -> Unit) = root.addView(Button(this).apply { text = t; setOnClickListener { f() } })
    btn("1. Pick game APK") { pick(1, false) }
    btn("2. Pick mods (.rpy .rpyc .rpa .zip)") { pick(2, true) }
    btn("3. Patch APK (Method A)") { patch() }
    btn("4. Uninstall original game (Method A)") {
      pkg?.let { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$it"))) } ?: say("Pick the APK first") }
    btn("5. Install patched APK (Method A)") { install() }
    btn("Method B: copy mods into game folder (Android 12-)") {
      say("Choose Android/data/<package>/files/game")
      startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 3) }
    root.addView(ScrollView(this).also { it.addView(log) },
      ViewGroup.LayoutParams(-1, -1))
    setContentView(root)
    val f = IntentFilter(ACT)
    val r = object : BroadcastReceiver() {
      override fun onReceive(c: Context, i: Intent) {
        if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_PENDING_USER_ACTION)
          startActivity((i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else say("Install: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
      }
    }
    if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
  }

  fun pick(code: Int, multi: Boolean) = startActivityForResult(
    Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
      .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multi), code)

  override fun onActivityResult(rc: Int, res: Int, d: Intent?) {
    if (res != RESULT_OK || d == null) return
    val uris = d.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(d.data)
    thread {
      try {
        when (rc) {
          1 -> {
            contentResolver.openInputStream(uris[0])!!.use { i -> apk.outputStream().use { i.copyTo(it) } }
            pkg = packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName
            say("APK loaded: $pkg")
          }
          2 -> { mods.clear(); uris.forEach { addMod(it) }; say("${mods.size} mod file(s) ready") }
          3 -> copyToTree(uris[0])
        }
      } catch (e: Throwable) { say("Error: $e") }
    }
  }

  fun addMod(u: Uri) {
    val n = name(u)
    if (!n.endsWith(".zip")) { mods += n to { contentResolver.openInputStream(u)!! }; return }
    val dir = File(cacheDir, "mods").apply { mkdirs() }
    ZipInputStream(contentResolver.openInputStream(u)!!).use { z ->
      generateSequence { z.nextEntry }.forEach { e ->
        if (e.isDirectory || e.name.contains("..")) return@forEach
        val rel = e.name.removePrefix("game/")
        val f = File(dir, rel.replace('/', '_')).also { it.parentFile!!.mkdirs() }
        f.outputStream().use { z.copyTo(it) }
        mods += rel to { f.inputStream() }
      }
    }
  }

  fun patch() = thread {
    try {
      if (!apk.exists() || mods.isEmpty()) return@thread say("Pick the APK and mods first")
      say("Patching, this can take a few minutes...")
      Patcher.patch(this, apk, mods, patched)
      say("Done. Now uninstall the original (4), then install (5).")
    } catch (e: Throwable) { say("Error: $e") }
  }

  fun install() {
    if (!patched.exists()) return say("Patch first")
    val pi = packageManager.packageInstaller
    val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
    pi.openSession(id).use { s ->
      patched.inputStream().use { i -> s.openWrite("p", 0, patched.length()).use { o -> i.copyTo(o); s.fsync(o) } }
      s.commit(PendingIntent.getBroadcast(this, id, Intent(ACT).setPackage(packageName), PendingIntent.FLAG_MUTABLE).intentSender)
    }
  }

  fun copyToTree(tree: Uri) {
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    for ((n, open) in mods) {
      val doc = DocumentsContract.createDocument(contentResolver, parent, "application/octet-stream", n.substringAfterLast('/'))
      if (doc == null) { say("Could not write $n"); continue }
      open().use { i -> contentResolver.openOutputStream(doc)!!.use { i.copyTo(it) } }
      say("Copied $n")
    }
  }
}
