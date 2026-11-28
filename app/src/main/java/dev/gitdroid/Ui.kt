package dev.gitdroid

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.AttributeSet
import android.view.View
import java.io.File

/** One repo's stretch of metro line with its station. While [moving], a train runs down it. */
class RailView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density

    var color = 0
        set(value) {
            field = value
            invalidate()
        }
    var moving = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val x = width / 2f
        val station = 34 * dp
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawRect(x - 5 * dp, 0f, x + 5 * dp, height.toFloat(), paint)
        paint.color = context.getColor(R.color.paper)
        canvas.drawCircle(x, station, 13 * dp, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 6 * dp
        paint.color = color
        canvas.drawCircle(x, station, 12 * dp, paint)
        if (!moving) return
        paint.style = Paint.Style.FILL
        paint.color = context.getColor(R.color.ink)
        if (!ValueAnimator.areAnimatorsEnabled()) {
            canvas.drawCircle(x, station, 6 * dp, paint)
            return
        }
        val phase = (SystemClock.uptimeMillis() % 1400) / 1400f
        canvas.drawCircle(x, station + phase * (height - station), 7 * dp, paint)
        postInvalidateOnAnimation()
    }
}

/** The setup line: one station per step, filled once reached. */
class StepsView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density
    private val count = 3

    var step = 0
        set(value) {
            field = value
            contentDescription = if (value < count) "Step ${value + 1} of $count" else "Setup complete"
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        val edge = 32 * dp
        val gap = (width - 2 * edge) / (count - 1)
        val done = context.getColor(R.color.line_blue)
        val todo = context.getColor(R.color.rule)
        paint.style = Paint.Style.FILL
        for (i in 0 until count - 1) {
            paint.color = if (i < step) done else todo
            canvas.drawRect(edge + i * gap, y - 4 * dp, edge + (i + 1) * gap, y + 4 * dp, paint)
        }
        for (i in 0 until count) {
            val x = edge + i * gap
            paint.style = Paint.Style.FILL
            paint.color = if (i < step) done else context.getColor(R.color.paper)
            canvas.drawCircle(x, y, 11 * dp, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 5 * dp
            paint.color = if (i <= step) done else todo
            canvas.drawCircle(x, y, 11 * dp, paint)
        }
    }
}

/** "Documents/GitDroid/notes" instead of "/storage/emulated/0/Documents/GitDroid/notes". */
fun shortPath(path: String): String =
    path.removePrefix(Environment.getExternalStorageDirectory().path + "/")

/** Shows [dir] in a file app: Samsung My Files, else Android's own, else just the path to copy. */
fun Context.openFolder(dir: File) {
    if (!dir.isDirectory) {
        AlertDialog.Builder(this).setTitle("Folder not found").setMessage(dir.path)
            .setPositiveButton("OK", null).show()
        return
    }
    val samsung = Intent("samsung.myfiles.intent.action.LAUNCH_MY_FILES")
        .putExtra("samsung.myfiles.intent.extra.START_PATH", dir.path)
    val android = documentUri(dir)?.let {
        Intent(Intent.ACTION_VIEW).setDataAndType(it, DocumentsContract.Document.MIME_TYPE_DIR)
    }
    for (intent in listOfNotNull(samsung, android)) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (e: ActivityNotFoundException) {
            // Try the next file app.
        } catch (e: SecurityException) {
            // Some file apps refuse outside callers.
        }
    }
    AlertDialog.Builder(this).setTitle("Open this folder in your file app").setMessage(shortPath(dir.path))
        .setNegativeButton("Close", null)
        .setPositiveButton("Copy path") { _, _ -> copy("Folder path", dir.path) }
        .show()
}

private fun documentUri(dir: File): Uri? {
    val primary = Environment.getExternalStorageDirectory().path
    val id = when {
        dir.path.startsWith(primary) -> "primary:" + dir.path.removePrefix(primary).trimStart('/')
        dir.path.startsWith("/storage/") -> dir.path.removePrefix("/storage/").replaceFirst("/", ":")
        else -> return null
    }
    return DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", id)
}

fun Context.copy(label: String, text: String) =
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))

/** The real folder behind a folder-picker result, or null for places Git cannot use. */
fun pickedFolder(uri: Uri): File? {
    if (uri.authority != "com.android.externalstorage.documents") return null
    val id = DocumentsContract.getTreeDocumentId(uri)
    val base = when (val volume = id.substringBefore(':')) {
        "primary" -> Environment.getExternalStorageDirectory()
        "home" -> Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        else -> File("/storage", volume)
    }
    return File(File(base, id.substringAfter(':')).path.trimEnd('/'))
}

fun fileAccessIntent(context: Context) = Intent(
    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
    Uri.parse("package:${context.packageName}"),
)
