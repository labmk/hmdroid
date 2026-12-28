package com.arzumani.hmdroid

import androidx.compose.runtime.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*

/**
 * The shared bars of a web page (hmkit ui/bars.py), as the page itself drew them. A page that has them needs no
 * header above it. Inside a native section it is the other way round: the page's own are hidden, and what they held
 * is drawn by the native ones. The page is asked; it gets no bridge into the app.
 */
@Stable internal class WebBars(/** Hides the page's own bars, for a page inside native ones. */ val hides: Boolean, density: Float = 1f) {
    data class Row(val text: String, val on: Boolean, val rule: Boolean)
    data class Page(val context: String, val back: Boolean, val dot: Boolean, val options: List<Row>, val corner: List<Row>, val label: String)
    var page by mutableStateOf<Page?>(null); private set
    val state = FloatingState(density)
    var run: ((String) -> Unit)? = null
    fun press(menu: String, row: Int) { run?.invoke("window.hmNative && hmNative.press('$menu', $row)") }
    fun back() { run?.invoke("window.hmNative && hmNative.back()") }
    /** The page's answer to [READ]: JSON in a JavaScript string, or null while there is no page. */
    fun take(answer: String?) { val next = parse(answer); if (next != page) page = next }

    companion object {
        fun parse(answer: String?): Page? = runCatching {
            val body = Json.parseToJsonElement(Json.parseToJsonElement(answer!!).jsonPrimitive.content).jsonObject
            fun rows(key: String) = body.objects(key).map { Row(it.word("text").orEmpty(), it.flag("on"), it.flag("rule")) }
            if (!body.flag("bars")) null
            else Page(body.word("context").orEmpty(), body.flag("back"), body.flag("dot"), rows("options"), rows("corner"), body.word("label").orEmpty())
        }.getOrNull()

        /** Before the page draws, so its bars are never seen. On the element: the apps' content policy refuses a style sheet. */
        val HIDE = """
            (function () {
              var hide = function () { var top = document.querySelector('header.top'); if (top && top.querySelector('.toprow')) top.style.setProperty('display', 'none', 'important'); return !!top; };
              if (hide()) return;
              var seen = new MutationObserver(function () { if (hide()) seen.disconnect(); });
              seen.observe(document, { childList: true, subtree: true });
              addEventListener('load', function () { hide(); seen.disconnect(); });
            })();
        """.trimIndent()

        /** What the bars hold now. A press is the page's own link or button. */
        val READ = """
            (function () {
              if (!window.hmNative) {
                var row = function () { return document.querySelector('header.top .toprow'); };
                var menu = function (name) { var r = row(); return r && r.querySelector(name === 'corner' ? '.corner' : 'details.hdr-menu:not(.acct):not(.corner)'); };
                var items = function (name) {
                  var m = menu(name); if (!m) return [];
                  return m.matches('details') ? [].slice.call(m.querySelectorAll('[role^=menuitem]')).filter(function (e) { return !e.hidden; }) : [m];
                };
                var line = function (name) { return items(name).map(function (e) {
                  var b = e.previousElementSibling;
                  return { text: (e.textContent.trim() || e.getAttribute('aria-label') || ''), on: e.getAttribute('aria-checked') === 'true', rule: !!b && b.tagName === 'HR' }; }); };
                window.hmNative = {
                  read: function () {
                    var r = row(); if (!r) return { bars: false };
                    var back = r.querySelector('.back'), c = document.getElementById('context'), h = r.querySelector('.name h1'), k = menu('corner'), o = menu('options');
                    return { bars: true, back: !!back, context: back && h ? h.textContent.trim() : c ? c.textContent.trim() : '',
                      dot: !!(o && o.querySelector('.dot')), options: line('options'), corner: line('corner'),
                      label: k ? ((k.querySelector('summary') || k).getAttribute('aria-label') || '') : '' };
                  },
                  press: function (name, i) { var e = items(name)[i]; if (e) e.click(); },
                  back: function () { var r = row(), e = r && r.querySelector('.back'); if (e) e.click(); }
                };
              }
              return JSON.stringify(hmNative.read());
            })();
        """.trimIndent()
    }
}
