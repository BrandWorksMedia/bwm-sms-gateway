package me.capcom.smsgateway.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.DialogPasswordPromptBinding
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.settings.backup.SettingsBackup
import me.capcom.smsgateway.modules.settings.backup.SettingsBackup.BackupException
import me.capcom.smsgateway.modules.settings.backup.SettingsBackup.Problem
import me.capcom.smsgateway.modules.settings.backup.SettingsBackupService
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.concurrent.thread

/**
 * The Export settings and Import settings flows of the Settings screen.
 * Create it while the fragment is being created: it registers file pickers.
 */
class SettingsBackupUi(
    private val fragment: Fragment,
    private val service: SettingsBackupService,
    private val orchestrator: OrchestratorService,
) {
    /** The finished file content, waiting for the user to pick where to save it. */
    private var pendingExport: String? = null

    private val createFile =
        fragment.registerForActivityResult(CreateJsonDocument()) { uri -> onExportTarget(uri) }
    private val openFile =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onImportSource(uri)
        }

    // --- Export ---

    fun startExport() {
        val context = fragment.context ?: return
        val binding = DialogPasswordPromptBinding.inflate(fragment.layoutInflater)
        binding.textMessage.setText(R.string.settings_export_message)
        binding.editPasswordLayout.hint = context.getString(R.string.settings_export_password_hint)

        AlertDialog.Builder(context)
            .setTitle(R.string.settings_export)
            .setView(binding.root)
            .setPositiveButton(R.string.settings_export_action) { _, _ ->
                val password = binding.editPassword.text?.toString().orEmpty()
                background(
                    work = { service.export(password.takeIf { it.isNotEmpty() }?.toCharArray()) },
                    done = { text ->
                        pendingExport = text
                        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                        createFile.launch("bwm-sms-gateway-settings-$day.json")
                    },
                    failed = { toast(R.string.settings_export_failed) },
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun onExportTarget(uri: Uri?) {
        val text = pendingExport
        pendingExport = null
        if (uri == null) return

        val context = fragment.context?.applicationContext ?: return
        if (text == null) {
            // The app was restarted while the file picker was open
            deleteQuietly(context, uri)
            toast(R.string.settings_export_interrupted)
            return
        }

        background(
            work = {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: throw java.io.IOException("Can't open the file")
                stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            },
            done = { toast(R.string.settings_export_done) },
            failed = {
                deleteQuietly(context, uri)
                toast(R.string.settings_export_failed)
            },
        )
    }

    // --- Import ---

    fun startImport() {
        // Any type: file managers label .json files in different ways
        openFile.launch(arrayOf("*/*"))
    }

    private fun onImportSource(uri: Uri) {
        val context = fragment.context?.applicationContext ?: return
        background(
            work = {
                val text = readText(context, uri)
                text to SettingsBackup.isEncrypted(text)
            },
            done = { (text, encrypted) ->
                if (encrypted) askPassword(text) else decode(text, null, null)
            },
            failed = { showProblem(it) },
        )
    }

    private fun askPassword(text: String) {
        val context = fragment.context ?: return
        val binding = DialogPasswordPromptBinding.inflate(fragment.layoutInflater)
        binding.textMessage.setText(R.string.settings_import_password_message)

        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.settings_import)
            .setView(binding.root)
            .setPositiveButton(R.string.btn_continue, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
                val password = binding.editPassword.text?.toString().orEmpty()
                if (password.isEmpty()) {
                    binding.editPasswordLayout.error =
                        context.getString(R.string.password_must_not_be_empty)
                    return@setOnClickListener
                }
                binding.editPasswordLayout.error = null
                button.isEnabled = false
                onOpened = { dialog.dismiss() }
                decode(text, password.toCharArray()) {
                    // wrong password: the dialog stays open for another try
                    button.isEnabled = true
                    binding.editPasswordLayout.error =
                        context.getString(R.string.settings_import_wrong_password)
                }
            }
        }
        dialog.show()
    }

    /** Closes the password dialog once its file has opened or cannot be used. */
    private var onOpened: (() -> Unit)? = null

    private fun decode(text: String, password: CharArray?, wrongPassword: ((Problem) -> Unit)?) {
        background(
            work = { SettingsBackup.decode(text, password) },
            done = { content ->
                onOpened?.invoke()
                onOpened = null
                confirm(content)
            },
            failed = { error ->
                val problem = (error as? BackupException)?.problem
                if (problem == Problem.WRONG_PASSWORD && wrongPassword != null) {
                    wrongPassword(problem)
                } else {
                    onOpened?.invoke()
                    onOpened = null
                    showProblem(error)
                }
            },
        )
    }

    private fun confirm(content: SettingsBackup.Content) {
        val context = fragment.context ?: return
        val saved = formatDate(content.createdAt)
            ?: context.getString(R.string.settings_import_unknown_date)
        val version = content.appVersion.ifEmpty {
            context.getString(R.string.settings_import_unknown_version)
        }

        AlertDialog.Builder(context)
            .setTitle(R.string.settings_import_confirm_title)
            .setMessage(context.getString(R.string.settings_import_confirm_message, saved, version))
            .setPositiveButton(R.string.settings_import_action) { _, _ -> replaceSettings(content) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun replaceSettings(content: SettingsBackup.Content) {
        val context = fragment.context?.applicationContext ?: return

        // Nothing may read or write settings while they are being replaced
        try {
            orchestrator.stop(context)
        } catch (e: Throwable) {
            e.printStackTrace()
        }

        background(
            work = { service.apply(content) },
            done = {
                val activity = fragment.activity ?: return@background
                AlertDialog.Builder(activity)
                    .setTitle(R.string.settings_import_done_title)
                    .setMessage(R.string.settings_import_done_message)
                    .setCancelable(false)
                    .setPositiveButton(android.R.string.ok) { _, _ -> closeApp(activity) }
                    .show()
            },
            failed = { toast(R.string.settings_import_failed_partly, long = true) },
        )
    }

    /** Every part of the app reads its settings again on the next start. */
    private fun closeApp(activity: Activity) {
        activity.finishAffinity()
        Process.killProcess(Process.myPid())
    }

    // --- Helpers ---

    private fun showProblem(error: Throwable) {
        val context = fragment.context ?: return
        val message = when ((error as? BackupException)?.problem) {
            Problem.NOT_A_BACKUP -> R.string.settings_import_not_a_backup
            Problem.NEWER_VERSION -> R.string.settings_import_newer
            Problem.WRONG_PASSWORD, Problem.PASSWORD_REQUIRED -> R.string.settings_import_wrong_password
            null -> R.string.settings_import_failed
        }
        AlertDialog.Builder(context)
            .setTitle(R.string.settings_import)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun formatDate(createdAt: String): String? = try {
        val parsed = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .parse(createdAt)
        parsed?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(it) }
    } catch (e: Exception) {
        null
    }

    private fun readText(context: Context, uri: Uri): String {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw java.io.IOException("Can't open the file")
        stream.use {
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                val read = it.read(chunk)
                if (read < 0) break
                buffer.write(chunk, 0, read)
                if (buffer.size() > MAX_FILE_BYTES) {
                    throw BackupException(Problem.NOT_A_BACKUP)
                }
            }
            return String(buffer.toByteArray(), Charsets.UTF_8)
        }
    }

    private fun deleteQuietly(context: Context, uri: Uri) {
        try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            // the empty file stays; nothing else to do
        }
    }

    private fun toast(message: Int, long: Boolean = false) {
        val context = fragment.context ?: return
        Toast.makeText(context, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    /** Runs [work] off the main thread, then [done] or [failed] on it while the screen is still there. */
    private fun <T> background(work: () -> T, done: (T) -> Unit, failed: (Throwable) -> Unit) {
        thread {
            val result = runCatching(work)
            fragment.activity?.runOnUiThread {
                if (!fragment.isAdded) return@runOnUiThread
                result.fold(done, failed)
            }
        }
    }

    private class CreateJsonDocument : ActivityResultContract<String, Uri?>() {
        override fun createIntent(context: Context, input: String): Intent =
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, input)

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
            intent?.takeIf { resultCode == Activity.RESULT_OK }?.data
    }

    companion object {
        private const val MAX_FILE_BYTES = 5 * 1024 * 1024
    }
}
