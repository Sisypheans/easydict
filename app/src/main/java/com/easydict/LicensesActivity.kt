package com.easydict

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.easydict.databinding.ActivityLicensesBinding

/**
 * 开源许可页：本项目 GPL-3.0 声明与第三方组件清单。
 *
 * 正文来自 assets/licenses_<lang>.txt，按应用当前语言选择；
 * 采用开源项目常见写法：版权行 + 标准 GPL notice + 许可证链接 + 逐组件列表。
 */
class LicensesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLicensesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLicensesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.licenseBody.text = loadLicenses()
    }

    private fun loadLicenses(): String {
        val asset = if (resources.configuration.locales[0].language == "zh") {
            "licenses_zh.txt"
        } else {
            "licenses_en.txt"
        }
        return runCatching {
            assets.open(asset).bufferedReader().use { it.readText() }
        }.getOrElse { "" }
    }
}
