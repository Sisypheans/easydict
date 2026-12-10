package com.easydict.anki

import android.content.Context
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import com.easydict.R
import com.easydict.databinding.DialogAnkiAddBinding

/** 加入 Anki 前的预览弹层：单词、音标可改，其余字段按查词结果自动填。 */
object AnkiAddDialog {

    fun show(
        context: Context,
        fields: Map<String, String>,
        onConfirm: (Map<String, String>) -> Unit
    ) {
        val binding = DialogAnkiAddBinding.inflate(LayoutInflater.from(context))
        binding.wordInput.setText(fields[AnkiNote.FIELD_WORD])
        binding.phoneticInput.setText(fields[AnkiNote.FIELD_PHONETIC])

        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.anki_add_title)
            .setView(binding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.anki_add_confirm, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val edited = fields.toMutableMap()
                edited[AnkiNote.FIELD_WORD] = binding.wordInput.text?.toString()?.trim().orEmpty()
                edited[AnkiNote.FIELD_PHONETIC] =
                    binding.phoneticInput.text?.toString()?.trim().orEmpty()
                if (edited[AnkiNote.FIELD_WORD].isNullOrBlank()) return@setOnClickListener
                dialog.dismiss()
                onConfirm(edited)
            }
        }
        dialog.show()
    }
}
