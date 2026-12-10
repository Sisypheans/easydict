package com.easydict

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** 更新提示与下载进度：主界面和关于页共用。 */
object UpdateUi {

    fun show(activity: AppCompatActivity, info: UpdateManager.ReleaseInfo) {
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.update_available_title, info.version))
            .setMessage(
                info.notes.take(600).ifBlank {
                    activity.getString(R.string.update_no_notes)
                }
            )
            .setPositiveButton(R.string.update_download) { _, _ ->
                downloadAndInstall(activity, info)
            }
            .setNegativeButton(R.string.update_later, null)
            .show()
    }

    private fun downloadAndInstall(activity: AppCompatActivity, info: UpdateManager.ReleaseInfo) {
        val progress = AlertDialog.Builder(activity)
            .setMessage(R.string.update_downloading)
            .setCancelable(false)
            .create()
        progress.show()
        UpdateManager.download(activity, info) { file, error ->
            progress.dismiss()
            if (file == null) {
                toast(activity, activity.getString(R.string.update_download_failed, error.orEmpty()))
            } else if (!UpdateManager.install(activity, file)) {
                toast(activity, activity.getString(R.string.update_install_permission))
            }
        }
    }

    private fun toast(activity: AppCompatActivity, message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }
}
