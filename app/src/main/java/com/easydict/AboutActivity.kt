package com.easydict

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.easydict.data.AppPrefs
import com.easydict.databinding.ActivityAboutBinding

/** 关于页：版本信息、检查更新、自动更新开关与源码地址。 */
class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding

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
        binding.githubRow.setOnClickListener { openGithub() }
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

    private fun openGithub() {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateManager.REPO_URL)))
        }.onFailure {
            toast(getString(R.string.no_browser))
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
