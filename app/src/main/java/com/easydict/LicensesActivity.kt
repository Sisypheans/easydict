package com.easydict

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.easydict.databinding.ActivityLicensesBinding

/** 开源许可页：本项目协议与第三方组件说明。 */
class LicensesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLicensesBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLicensesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.licenseBody.text = buildBody()
    }

    private fun buildBody(): String = buildString {
        appendLine(getString(R.string.app_name))
        appendLine("Copyright (C) 2026 Sisypheans")
        appendLine()
        appendLine(
            "本程序为自由软件：你可以依照自由软件基金会发布的 GNU 通用公共许可证第 3 版" +
                "（GPL-3.0）或任何更新版本的条款，重新发布和/或修改本程序。"
        )
        appendLine()
        appendLine(
            "本程序基于“有用”的目的发布，但不提供任何担保，甚至不提供适销性或" +
                "特定用途适用性的默示担保。完整条款见："
        )
        appendLine("https://www.gnu.org/licenses/gpl-3.0.html")
        appendLine()
        appendLine("第三方组件")
        appendLine("· AndroidX / Material Components — Apache License 2.0")
        appendLine("· OkHttp — Apache License 2.0")
        appendLine("· Jsoup — MIT License")
        appendLine("· lzo-core — Apache License 2.0")
        appendLine("· mdict4j（MDX 解析基础，已裁剪并改写索引结构） — GPL-3.0")
        appendLine()
        appendLine("在线服务")
        appendLine(
            "微软 Edge 在线语音合成、百度云语音合成以及各在线词典接口均遵循其各自的服务条款；" +
                "本应用只把待朗读或待查询的文本发送给对应服务。"
        )
    }
}
