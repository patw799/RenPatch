package app.renpatch

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageInstaller
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.*
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

class MainActivity : Activity() {
  lateinit var log: TextView
  lateinit var apkInfo: TextView
  lateinit var modInfo: TextView
  lateinit var busyText: TextView
  lateinit var bar: ProgressBar
  val buttons = mutableListOf<Button>()

  var pkg: String? = null
  var apkLabel: String? = null
  val mods = mutableListOf<Pair<String, () -> InputStream>>()
  val apk get() = File(cacheDir, "in.apk")
  val patched get() = File(cacheDir, "patched.apk")
  val ACT = "app.renpatch.INSTALL"

  fun say(s: String) = runOnUiThread { log.append(s + "\n") }
  fun name(u: Uri) = contentResolver.query(u, null, null, null, null)?.use {
    if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } ?: "file"
  fun mb(f: File) = String.format("%.1f MB", f.length() / 1048576.0)
  /** Ren'Py only reads script source from a real folder, never from inside an APK or archive. */
  fun isSource(n: String) = n.endsWith(".rpy", true) || n.endsWith(".rpym", true) || n.endsWith("_ren.py", true)

  // ---- status cards -------------------------------------------------------------------------

  fun refresh() = runOnUiThread {
    val loaded = apkLabel != null
    apkInfo.text = if (loaded) "GAME APK LOADED\n$apkLabel\n${pkg ?: "unknown package"}  -  ${mb(apk)}"
      else "NO GAME APK LOADED\nTap button 1"
    apkInfo.setBackgroundColor(if (loaded) 0xFFC8F0CF.toInt() else 0xFFE6E6E6.toInt())

    modInfo.text = if (mods.isNotEmpty())
      "MOD FILES LOADED: ${mods.size}\n" + mods.take(8).joinToString("\n") { "  - " + it.first + (if (isSource(it.first)) "   (source: ignored by Method A)" else "") } +
        (if (mods.size > 8) "\n  ...and ${mods.size - 8} more" else "")
      else "NO MOD FILES LOADED\nTap button 2"
    modInfo.setBackgroundColor(if (mods.isNotEmpty()) 0xFFC8E0F5.toInt() else 0xFFE6E6E6.toInt())
  }

  // ---- loading / busy state -----------------------------------------------------------------

  fun setBusy(on: Boolean, msg: String = "") = runOnUiThread {
    buttons.forEach { it.isEnabled = !on }
    bar.visibility = if (on) View.VISIBLE else View.GONE
package app.renpatch

import android.app.Activity
import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageInstaller
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.*
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

class MainActivity : Activity() {
  lateinit var log: TextView
  lateinit var apkInfo: TextView
  lateinit var modInfo: TextView
  lateinit var busyText: TextView
  lateinit var bar: ProgressBar
  val buttons = mutableListOf<Button>()

  var pkg: String? = null
  var apkLabel: String? = null
  val mods = mutableListOf<Pair<String, () -> InputStream>>()
  val apk get() = File(cacheDir, "in.apk")
  val patched get() = File(cacheDir, "patched.apk")
  val ACT = "app.renpatch.INSTALL"

  fun say(s: String) = runOnUiThread { log.append(s + "\n") }
  fun name(u: Uri) = contentResolver.query(u, null, null, null, null)?.use {
    if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } ?: "file"
  fun mb(f: File) = String.format("%.1f MB", f.length() / 1048576.0)

  // ---- status cards -------------------------------------------------------------------------

  fun refresh() = runOnUiThread {
    val loaded = apkLabel != null
    apkInfo.text = if (loaded) "GAME APK LOADED\n$apkLabel\n${pkg ?: "unknown package"}  -  ${mb(apk)}"
      else "NO GAME APK LOADED\nTap button 1"
    apkInfo.setBackgroundColor(if (loaded) 0xFFC8F0CF.toInt() else 0xFFE6E6E6.toInt())

    modInfo.text = if (mods.isNotEmpty())
      "MOD FILES LOADED: ${mods.size}\n" + mods.take(8).joinToString("\n") { "  - " + it.first + (if (Patcher.isSource(it.first)) "   (game compiles it on first launch)" else "") } +
        (if (mods.size > 8) "\n  ...and ${mods.size - 8} more" else "")
      else "NO MOD FILES LOADED\nTap button 2"
    modInfo.setBackgroundColor(if (mods.isNotEmpty()) 0xFFC8E0F5.toInt() else 0xFFE6E6E6.toInt())
  }

  // ---- loading / busy state -----------------------------------------------------------------

  fun setBusy(on: Boolean, msg: String = "") = runOnUiThread {
    buttons.forEach { it.isEnabled = !on }
    bar.visibility = if (on) View.VISIBLE else View.GONE
    busyText.visibility = if (on) View.VISIBLE else View.GONE
    bar.isIndeterminate = true
    busyText.text = msg
  }

  fun setProgress(stage: String, done: Int, total: Int) = runOnUiThread {
    if (total <= 0) { bar.isIndeterminate = true; busyText.text = stage }
    else {
      bar.isIndeterminate = false; bar.max = total; bar.progress = done
      busyText.text = "$stage  (${done * 100 / total}%)"
    }
  }

  /** Runs f on a background thread with the loading bar shown and buttons disabled. */
  fun work(msg: String, f: () -> Unit) = thread {
    setBusy(true, msg)
    try { f() } catch (e: Throwable) { say("Error: $e") } finally { setBusy(false); refresh() }
  }

  // ---- UI -----------------------------------------------------------------------------------

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 32) }

    fun card() = TextView(this).apply { setPadding(28, 22, 28, 22); setTextColor(0xFF111111.toInt()); textSize = 14f; typeface = Typeface.DEFAULT_BOLD }
    apkInfo = card(); modInfo = card()
    root.addView(apkInfo, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })
    root.addView(modInfo, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })

    bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { visibility = View.GONE; isIndeterminate = true }
    busyText = TextView(this).apply { visibility = View.GONE; textSize = 14f }
    root.addView(bar, LinearLayout.LayoutParams(-1, -2))
    root.addView(busyText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })

    log = TextView(this).apply { setTextIsSelectable(true) }
    fun btn(t: String, f: () -> Unit) = root.addView(Button(this).apply { text = t; setOnClickListener { f() } }.also { buttons += it })

    btn("1. Pick game APK") { pick(1, false) }
    btn("2. Pick mods (.rpy .rpyc .rpa .zip)") { pick(2, true) }
    btn("3. Patch APK (Method A)") { patch() }
    btn("4. Uninstall original game (Method A)") {
      pkg?.let { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$it"))) } ?: say("Pick the APK first") }
    btn("5. Install patched APK (Method A)") { install() }
    btn("Diagnose APK (print how the game is packaged)") {
      if (apkLabel == null) say("Pick the APK first (button 1)") else work("Reading APK...") { say(Diag.run(apk)) } }
    btn("Method B: copy mods into game folder (Android 12-)") {
      if (mods.isEmpty()) say("Pick mods first (button 2)")
      else { say("Choose Android/data/<package>/files/game"); startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 3) } }

    root.addView(log)
    setContentView(ScrollView(this).also { it.addView(root, ViewGroup.LayoutParams(-1, -2)) })
    refresh()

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
    when (rc) {
      1 -> work("Loading APK (copying, large games take a while)...") {
        val label = name(uris[0])
        contentResolver.openInputStream(uris[0])!!.use { i -> apk.outputStream().use { i.copyTo(it) } }
        pkg = packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName
        apkLabel = label
        say("APK loaded: $label ($pkg, ${mb(apk)})")
      }
      2 -> work("Loading mod files...") {
        mods.clear(); uris.forEach { addMod(it) }
        say("${mods.size} mod file(s) ready")
      }
      3 -> work("Copying mods into game folder...") { copyToTree(uris[0]) }
    }
  }

  fun addMod(u: Uri) {
    val n = name(u)
    if (!n.endsWith(".zip")) { mods += n to { contentResolver.openInputStream(u)!! }; return }
    val dir = File(cacheDir, "mods").apply { mkdirs() }
    ZipInputStream(contentResolver.openInputStream(u)!!).use { z ->
      generateSequence { z.nextEntry }.forEach { e ->
        if (e.isDirectory || e.name.contains("..") || e.name.startsWith("__MACOSX") || e.name.endsWith(".DS_Store")) return@forEach
        // drop any leading folders up to and including "game/" (e.g. "MyMod/game/script.rpy" -> "script.rpy")
        val rel = e.name.replace(Regex("^(?:.*?/)?game/"), "")
        val f = File(dir, rel.replace('/', '_')).also { it.parentFile!!.mkdirs() }
        f.outputStream().use { z.copyTo(it) }
        mods += rel to { f.inputStream() }
      }
    }
  }

  fun patch() {
    if (!apk.exists() || apkLabel == null || mods.isEmpty()) return say("Pick the APK and mods first")
    work("Patching, this can take a few minutes...") {
      say(Patcher.patch(this, apk, mods, patched) { stage, done, total -> setProgress(stage, done, total) })
      say("Done (${mb(patched)}). Now uninstall the original (4), then install (5).")
    }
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
      open().use { i -> contentResolver.openOutputStream(doc)!!.use { o -> i.copyTo(o) } }
      say("Copied $n")
    }
  }
}
    busyText.visibility = if (on) View.VISIBLE else View.GONE
    bar.isIndeterminate = true
    busyText.text = msg
  }

  fun setProgress(stage: String, done: Int, total: Int) = runOnUiThread {
    if (total <= 0) { bar.isIndeterminate = true; busyText.text = stage }
    else {
      bar.isIndeterminate = false; bar.max = total; bar.progress = done
      busyText.text = "$stage  (${done * 100 / total}%)"
    }
  }

  /** Runs f on a background thread with the loading bar shown and buttons disabled. */
  fun work(msg: String, f: () -> Unit) = thread {
    setBusy(true, msg)
    try { f() } catch (e: Throwable) { say("Error: $e") } finally { setBusy(false); refresh() }
  }

  // ---- UI -----------------------------------------------------------------------------------

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 64, 32, 32) }

    fun card() = TextView(this).apply { setPadding(28, 22, 28, 22); setTextColor(0xFF111111.toInt()); textSize = 14f; typeface = Typeface.DEFAULT_BOLD }
    apkInfo = card(); modInfo = card()
    root.addView(apkInfo, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })
    root.addView(modInfo, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })

    bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { visibility = View.GONE; isIndeterminate = true }
    busyText = TextView(this).apply { visibility = View.GONE; textSize = 14f }
    root.addView(bar, LinearLayout.LayoutParams(-1, -2))
    root.addView(busyText, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 12 })

    log = TextView(this).apply { setTextIsSelectable(true) }
    fun btn(t: String, f: () -> Unit) = root.addView(Button(this).apply { text = t; setOnClickListener { f() } }.also { buttons += it })

RA_STATUS, -1) == PackageInstaller.STATUS_PENDING_USER_ACTION)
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
    when (rc) {
      1 -> work("Loading APK (copying, large games take a while)...") {
        val label = name(uris[0])
        contentResolver.openInputStream(uris[0])!!.use { i -> apk.outputStream().use { i.copyTo(it) } }
        pkg = packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName
        apkLabel = label
        say("APK loaded: $label ($pkg, ${mb(apk)})")
      }
      2 -> work("Loading mod files...") {
        mods.clear(); uris.forEach { addMod(it) }
        say("${mods.size} mod file(s) ready")
      }
      3 -> work("Copying mods into game folder...") { copyToTree(uris[0]) }
    }
  }

  fun addMod(u: Uri) {
    val n = name(u)
    if (!n.endsWith(".zip")) { mods += n to { contentResolver.openInputStream(u)!! }; return }
    val dir = File(cacheDir, "mods").apply { mkdirs() }
    ZipInputStream(contentResolver.openInputStream(u)!!).use { z ->
      generateSequence { z.nextEntry }.forEach { e ->
        if (e.isDirectory || e.name.contains("..") || e.name.startsWith("__MACOSX") || e.name.endsWith
