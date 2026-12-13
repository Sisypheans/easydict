package com.easydict

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.easydict.data.AppPrefs
import com.easydict.data.DictionaryManager
import com.easydict.databinding.ActivityAboutBinding
import com.easydict.tts.TtsAudioCache
import java.util.concurrent.Executors

/** 关于页：版本信息、检查更新、自动更新开关、问题反馈、缓存清理与源码地址。 */
class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.versionText.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)
        binding.autoUpdateSwitch.isChecked = AppPrefs.autoUpdate(this)
        binding.autoUpdateSwitch.setOnCheckedChangeListener { _, checked ->
            AppPrefs.setAutoUpdate(this, checked)
        }
        binding.checkUpdateRow.setOnClickListener { checkUpdate() }
        binding.githubRow.setOnClickListener { openUrl(UpdateManager.REPO_URL) }
        binding.feedbackRow.setOnClickListener { openUrl(UpdateManager.ISSUES_URL) }
        binding.clearCacheRow.setOnClickListener { clearCache() }
        binding.licenseRow.setOnClickListener {
            startActivity(Intent(this, LicensesActivity::class.java))
        }
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun checkUpdate() {
        val progress = AlertDialog.Builder(this)
            .setMessage(R.string.update_checking)
            .setCancelable(false)
            .create()
        progress.show()
        UpdateManager.check(this) { result ->
            if (isFinishing || isDestroyed) return@check
            progress.dismiss()
            AppPrefs.setLastUpdateCheck(this, System.currentTimeMillis())
            when (result) {
                is UpdateManager.Result.UpToDate ->
                    toast(getString(R.string.update_up_to_date))
                is UpdateManager.Result.Available ->
                    UpdateUi.show(this, result.info)
                is UpdateManager.Result.Error ->
                    toast(getString(R.string.update_check_failed, result.message))
            }
        }
    }

    /** 清理句子音频缓存与已失效的词库索引缓存。 */
    private fun clearCache() {
        binding.clearCacheRow.isEnabled = false
        io.execute {
            val audio = TtsAudioCache.clear(this@AboutActivity)
            val dict = DictionaryManager.get(this@AboutActivity).clearStaleCaches()
            val total = audio + dict
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.clearCacheRow.isEnabled = true
                toast(
                    if (total <= 0L) getString(R.string.clear_cache_empty)
                    else getString(
                        R.string.clear_cache_done,
                        Formatter.formatShortFileSize(this@AboutActivity, total)
                    )
                )
            }
        }
    }

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            toast(getString(R.string.no_browser))
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
