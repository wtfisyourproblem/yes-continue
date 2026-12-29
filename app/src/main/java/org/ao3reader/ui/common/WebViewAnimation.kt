package org.ao3reader.ui.common

import android.webkit.WebView
import org.json.JSONObject

/** 关闭网页里的动画、过渡和平滑滚动，避免墨水屏上持续刷新。 */
private val NoAnimationCss = """
    *, *::before, *::after {
      animation: none !important;
      transition: none !important;
      scroll-behavior: auto !important;
    }
""".trimIndent()

fun WebView.disableAnimations() {
    val script = """
        (function() {
          var id = 'ao3-reader-no-animation';
          if (document.getElementById(id)) return;
          var style = document.createElement('style');
          style.id = id;
          style.textContent = ${JSONObject.quote(NoAnimationCss)};
          (document.head || document.documentElement).appendChild(style);
        })();
    """.trimIndent()
    evaluateJavascript(script, null)
}
