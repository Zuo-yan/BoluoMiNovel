package com.novelai.assistant.ui.cloud

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.novelai.assistant.MainActivity
import com.novelai.assistant.data.cloud.CloudAccount
import com.novelai.assistant.data.cloud.CloudSync
import com.novelai.assistant.data.cloud.CloudWork
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class CloudLoginCallbackActivity : ComponentActivity() {
    @Inject internal lateinit var account: CloudAccount
    @Inject internal lateinit var sync: CloudSync
    @Inject internal lateinit var work: CloudWork

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (intent.action != Intent.ACTION_VIEW || uri == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            if (account.handleCallback(uri)) {
                sync.ensureAutoEnabled()
                work.schedule()
            }
            startActivity(Intent(this@CloudLoginCallbackActivity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
    }
}
