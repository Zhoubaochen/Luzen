package com.luzen

import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 直接对布局做膨胀检查，绕开 Activity 的 try/catch 兜底逻辑。
 * ScrollView 只允许一个直接子元素，一旦有人往里面多塞一层就会在这里炸掉。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class LayoutInflateTest {

    private fun inflate(id: Int): View {
        val base = RuntimeEnvironment.getApplication()
        val ctx = androidx.appcompat.view.ContextThemeWrapper(base, R.style.Theme_ShengJian)
        return LayoutInflater.from(ctx).inflate(id, android.widget.FrameLayout(ctx), false)
    }

    private fun assertSingleScrollChild(root: View, scrollId: Int) {
        val sv = root.findViewById<ScrollView>(scrollId)
        requireNotNull(sv) { "找不到 ScrollView: $scrollId" }
        if (sv.childCount != 1) {
            // 打印实际结构，方便定位
            val names = (0 until sv.childCount).joinToString(", ") { i ->
                val c = sv.getChildAt(i)
                if (c is ViewGroup) c.javaClass.simpleName + "(" + c.childCount + ")" else c.javaClass.simpleName
            }
            throw AssertionError("ScrollView 直接子元素必须为 1 个，实际 ${sv.childCount} 个: $names")
        }
    }

    @Test
    fun `主界面布局能膨胀且滚动容器只有一个子元素`() {
        val root = inflate(R.layout.activity_main)
        assertSingleScrollChild(root, R.id.scrollList)
        requireNotNull(root.findViewById<View>(R.id.segList))
        requireNotNull(root.findViewById<View>(R.id.tvEmptyHint))
        requireNotNull(root.findViewById<View>(R.id.btnCopy))
    }

    @Test
    fun `历史页布局能膨胀`() {
        inflate(R.layout.activity_history)
    }

    @Test
    fun `设置页布局能膨胀`() {
        inflate(R.layout.activity_settings)
    }
}
