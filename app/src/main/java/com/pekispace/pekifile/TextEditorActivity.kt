package com.pekispace.pekifile

import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.IOException

class TextEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        private const val MAX = 2L * 1024 * 1024
    }

    private lateinit var prefs: Prefs
    private lateinit var file: File
    private lateinit var editor: EditText
    private var original = ""
    private var loaded = false
    private var readOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH)
        if (path == null) {
            finish()
            return
        }
        file = File(path)
        prefs = Prefs(this)
        setContentView(R.layout.activity_editor)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = file.name
        supportActionBar?.subtitle = file.parent

        editor = findViewById(R.id.editor)
        editor.isEnabled = false
        applyInputType()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })

        Thread {
            val r = runCatching {
                if (file.length() > MAX) {
                    throw IOException("Soubor má ${Fmt.size(file.length())}, editor bere max ${Fmt.size(MAX)}")
                }
                file.readText()
            }
            runOnUiThread {
                r.onSuccess {
                    original = it
                    // nečisté UTF-8 / binárka → jen číst, ať se uložením nic nerozbije
                    readOnly = it.contains('�') || it.contains('\u0000') || !file.canWrite()
                    editor.setText(it)
                    editor.isEnabled = true
                    if (readOnly) {
                        editor.keyListener = null
                        toast("Jen pro čtení")
                    }
                    applyInputType()
                    loaded = true
                    invalidateOptionsMenu()
                }.onFailure {
                    toast(it.message ?: "Nejde otevřít")
                    finish()
                }
            }
        }.start()
    }

    private fun applyWrap() {
        editor.setHorizontallyScrolling(!prefs.wrap)
    }

    /** Návrhy klávesnice zapnuté = jde psát tahem; vypnuté = klávesnice neopravuje (kód). */
    private fun applyInputType() {
        var t = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        if (!prefs.editorSuggestions) t = t or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        editor.inputType = t
        if (readOnly) editor.keyListener = null
        applyWrap()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_editor, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.ed_save).isVisible = loaded && !readOnly
        menu.findItem(R.id.ed_wrap).isChecked = prefs.wrap
        menu.findItem(R.id.ed_suggest).isChecked = prefs.editorSuggestions
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.ed_save -> save(null)
            R.id.ed_suggest -> {
                prefs.editorSuggestions = !prefs.editorSuggestions
                applyInputType()
                invalidateOptionsMenu()
            }
            R.id.ed_wrap -> {
                prefs.wrap = !prefs.wrap
                applyWrap()
                invalidateOptionsMenu()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        close()
        return true
    }

    private fun dirty() = loaded && !readOnly && editor.text.toString() != original

    private fun save(then: (() -> Unit)?) {
        if (!loaded || readOnly) return
        val text = editor.text.toString()
        Thread {
            val r = runCatching { file.writeText(text) }
            runOnUiThread {
                r.onSuccess {
                    original = text
                    toast("Uloženo")
                    then?.invoke()
                }.onFailure { toast("Uložení selhalo: ${it.message}") }
            }
        }.start()
    }

    private fun close() {
        if (!dirty()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Uložit změny?")
            .setPositiveButton("Uložit") { _, _ -> save { finish() } }
            .setNegativeButton("Zahodit") { _, _ -> finish() }
            .setNeutralButton("Zrušit", null)
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
