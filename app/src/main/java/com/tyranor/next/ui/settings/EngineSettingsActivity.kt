package com.tyranor.next.ui.settings

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.ui.common.AppScreenActivity
import com.tyranor.next.ui.common.motion.ProvideEntrance

class EngineSettingsActivity : AppScreenActivity() {
    /** 基类完成主题与动效档位初始化后校验引擎种类，缺少有效种类时不创建页面内容。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val kind = intent.readKind()
        if (kind == null) {
            finish()
            return
        }

        setAppScreenContent {
            ProvideEntrance {
                EngineSettingsDetailScreen(kind = kind)
            }
        }
    }

    companion object {
        private const val EXTRA_KIND = "extra_kind"
        private const val EXTRA_ENGINE = "extra_engine"

        @JvmOverloads
        fun createIntent(
            context: Context,
            kind: EngineSettingsKind,
            engine: EngineType? = null,
        ): Intent {
            return Intent(context, EngineSettingsActivity::class.java).apply {
                putExtra(EXTRA_KIND, kind.name)
                engine?.let { putExtra(EXTRA_ENGINE, it.name) }
            }
        }

        private fun Intent.readKind(): EngineSettingsKind? =
            resolveEngineSettingsKind(getStringExtra(EXTRA_KIND), getStringExtra(EXTRA_ENGINE))
    }
}
