package com.pekispace.pekifile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max

class ImageViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATHS = "paths"
        const val EXTRA_INDEX = "index"
    }

    private lateinit var img: ZoomImageView
    private lateinit var toolbar: MaterialToolbar
    private val paths = ArrayList<String>()
    private var index = 0
    private var token = 0
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var current: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val list = intent.getStringArrayListExtra(EXTRA_PATHS)
        if (list.isNullOrEmpty()) {
            finish()
            return
        }
        paths.addAll(list)
        index = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, paths.size - 1)

        setContentView(R.layout.activity_viewer)
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        img = findViewById(R.id.image)
        img.onSwipe = { d -> go(index + d) }
        img.onTap = { toolbar.visibility = if (toolbar.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        show()
    }

    override fun onDestroy() {
        super.onDestroy()
        exec.shutdownNow()
    }

    private fun go(i: Int) {
        if (i !in paths.indices) return
        index = i
        show()
    }

    private fun show() {
        val path = paths[index]
        title = File(path).name
        supportActionBar?.subtitle = "${index + 1} / ${paths.size}"
        val t = ++token
        val dm = resources.displayMetrics
        val target = (max(dm.widthPixels, dm.heightPixels) * 2).coerceAtMost(3000)
        exec.execute {
            val b = runCatching { Bitmaps.decode(path, target, cover = false) }.getOrNull()
            main.post {
                if (t != token || isDestroyed) return@post
                if (b == null) {
                    img.setImageDrawable(null)
                    toast("Obrázek nejde načíst")
                    return@post
                }
                img.setImageBitmap(b)
                current?.recycle()
                current = b
                img.post { img.reset() }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "Sdílet")
        menu.add(0, 2, 1, "Otevřít v…")
        menu.add(0, 3, 2, "Smazat")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val f = File(paths[index])
        when (item.itemId) {
            android.R.id.home -> finish()
            1 -> startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND)
                        .setType(FileTypes.mime(f.name))
                        .putExtra(Intent.EXTRA_STREAM, uri(f))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "Sdílet"
                )
            )
            2 -> try {
                startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri(f), FileTypes.mime(f.name))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        "Otevřít v…"
                    )
                )
            } catch (e: ActivityNotFoundException) {
                toast("Žádná aplikace")
            }
            3 -> delete(f)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun delete(f: File) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Smazat?")
            .setMessage("„${f.name}“ půjde do koše.")
            .setPositiveButton("Smazat") { _, _ ->
                val roots = Storage.roots(this)
                exec.execute {
                    val failed = runCatching {
                        Trash.move(listOf(f), roots, Progress(main) { _, _, _ -> })
                    }.getOrDefault(1)
                    main.post {
                        if (failed > 0) {
                            toast("Smazání se nepovedlo")
                            return@post
                        }
                        paths.removeAt(index)
                        if (paths.isEmpty()) {
                            finish()
                        } else {
                            index = index.coerceAtMost(paths.size - 1)
                            show()
                        }
                    }
                }
            }
            .setNegativeButton("Zrušit", null)
            .show()
    }

    private fun uri(f: File) = FileProvider.getUriForFile(this, "$packageName.files", f)

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
