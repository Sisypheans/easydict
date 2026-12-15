package com.easydict

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.easydict.databinding.ActivityLanguageSettingsBinding

/** 语言设置：按语言进入各自的词典与分词设置。 */
class LanguageSettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLanguageSettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLanguageSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.backButton.setOnClickListener { finish() }
        binding.japaneseEntry.setOnClickListener {
            startActivity(Intent(this, JapaneseSettingsActivity::class.java))
        }
    }
}
