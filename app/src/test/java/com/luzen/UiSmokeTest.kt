package com.luzen

import android.os.Build
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 只验证「界面能不能起来」，跑不了真机时用来拦住布局膨胀崩溃 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class UiSmokeTest {

    @Test
    fun `主界面能启动`() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { c ->
            val a = c.get()
            checkNotNull(a.findViewById<android.view.View>(R.id.btnRecord))
            checkNotNull(a.findViewById<android.view.View>(R.id.segList))
            checkNotNull(a.findViewById<android.view.View>(R.id.scrollList))
            checkNotNull(a.findViewById<android.view.View>(R.id.btnCopy))
        }
    }

    @Test
    fun `设置页能启动`() {
        Robolectric.buildActivity(SettingsActivity::class.java).setup().use { c ->
            checkNotNull(c.get().findViewById<android.view.View>(R.id.switchTermFix))
        }
    }

    @Test
    fun `历史页能启动`() {
        Robolectric.buildActivity(HistoryActivity::class.java).setup().use { c ->
            checkNotNull(c.get().findViewById<android.view.View>(R.id.recycler))
        }
    }
}
