package com.nitesh.auficlone.parser

import org.json.JSONArray
import org.json.JSONObject

data class LiveWebPage(
    val title: String,
    val paragraphs: List<String>,
    val nextUrl: String?
)

object WebLiveReader {

    /**
     * Tags every readable paragraph directly in the live WebView DOM with data-ane-idx,
     * injects burnt-orange highlight styling, wires tap-to-jump via AneBridge.onParagraphTap(idx),
     * and returns the clean ordered paragraphs + next chapter link!
     */
    val TAG_AND_EXTRACT_JS = """
        (function() {
            try {
                if (!document.getElementById('ane-live-style')) {
                    var st = document.createElement('style');
                    st.id = 'ane-live-style';
                    st.textContent = '.ane-speaking { background: rgba(224,90,43,0.24) !important; border-left: 3px solid #E05A2B !important; border-radius: 6px !important; padding: 4px 8px !important; transition: background 0.25s ease !important; }';
                    document.head.appendChild(st);
                }

                // Clear old tags
                document.querySelectorAll('[data-ane-idx]').forEach(function(el) {
                    el.classList.remove('ane-speaking');
                    el.removeAttribute('data-ane-idx');
                });

                var skipSel = 'nav, header, footer, aside, script, style, noscript, button, form, select, .ads, .advertisement, .adblock, .comments, #comments, .sidebar, .pagination, .chapter-nav, .modal, .popup, .toast';
                function isSkipped(el) {
                    if (!el || el.offsetParent === null) return true;
                    return !!el.closest(skipSel);
                }

                // Pick reading container (or full body on infinite-scroll multi-chapter sites)
                var preferred = ['.chapter-body', '.chapter-content', '#chapter-content', '#chapter', '.reading-content', '.entry-content', '.novel-content', '.chr-c', '#chr-content', 'article', 'main'];
                var root = null;
                var bestLen = 0;
                for (var s = 0; s < preferred.length; s++) {
                    var list = document.querySelectorAll(preferred[s]);
                    if (list.length >= 2) { root = document.body; break; }
                    if (list.length === 1) {
                        var tLen = (list[0].innerText || '').trim().length;
                        if (tLen > 200 && tLen > bestLen) { bestLen = tLen; root = list[0]; }
                    }
                }
                if (!root) root = document.body;

                var nodes = Array.from(root.querySelectorAll('div[data-line]')).filter(function(n) { return !isSkipped(n); });
                if (nodes.length < 3) {
                    nodes = Array.from(root.querySelectorAll('h1, h2, h3, p')).filter(function(n) {
                        if (isSkipped(n)) return false;
                        if (n.querySelector('p')) return false;
                        var t = (n.getAttribute('data-ane-orig') || n.innerText || '').replace(/\s+/g, ' ').trim();
                        return t.length >= 2 && /[A-Za-z0-9\u0900-\u097F\u4E00-\u9FFF\u3040-\u30FF\uAC00-\uD7AF]/.test(t);
                    });
                }

                var paragraphs = [];
                for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    var orig = el.getAttribute('data-ane-orig');
                    if (!orig) {
                        orig = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                        if (orig.length < 2) continue;
                        el.setAttribute('data-ane-orig', orig);
                    }
                    var idx = paragraphs.length;
                    el.setAttribute('data-ane-idx', String(idx));
                    (function(targetIdx) {
                        el.onclick = function() {
                            if (window.AneBridge && window.AneBridge.onParagraphTap) {
                                window.AneBridge.onParagraphTap(targetIdx);
                            }
                        };
                    })(idx);
                    paragraphs.push(orig);
                }

                // Detect next chapter link if present
                var nextUrl = '';
                var relNext = document.querySelector('link[rel="next"], a[rel="next"], #next_chap, #next-chapter, .next-chapter a, a.next_page, a.btn-next, a.next');
                if (relNext && relNext.href && relNext.href.indexOf('javascript:') !== 0 && relNext.href !== window.location.href) {
                    nextUrl = relNext.href;
                }
                if (!nextUrl) {
                    var links = document.querySelectorAll('a[href]');
                    for (var j = 0; j < links.length; j++) {
                        var href = links[j].href || '';
                        if (!href || href.indexOf('javascript:') === 0 || href.indexOf('#') === 0 || href === window.location.href) continue;
                        var raw = (links[j].innerText || links[j].textContent || '').replace(/\s+/g, ' ').trim();
                        var low = raw.toLowerCase();
                        if (low === 'next' || low === 'next chapter' || low === 'next >' || low.indexOf('next chap') !== -1 ||
                            raw.indexOf('下一章') !== -1 || raw.indexOf('下一页') !== -1 || raw.indexOf('下章') !== -1) {
                            nextUrl = href;
                            break;
                        }
                    }
                }

                return JSON.stringify({
                    title: document.title || 'Web Chapter',
                    paragraphs: paragraphs,
                    nextUrl: nextUrl
                });
            } catch (e) {
                return JSON.stringify({ title: document.title || 'Web', paragraphs: [], nextUrl: '' });
            }
        })();
    """.trimIndent()

    fun parseTagResult(rawResult: String?): LiveWebPage? {
        if (rawResult.isNullOrBlank() || rawResult == "null") return null
        return try {
            val unescaped = JSONObject("{\"v\":$rawResult}").getString("v")
            val obj = JSONObject(unescaped)
            val title = ContentExtractor.cleanTitle(obj.optString("title", "Web Chapter"))
            val arr = obj.optJSONArray("paragraphs") ?: return null
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val p = arr.optString(i).trim()
                if (p.isNotEmpty()) list.add(p)
            }
            val nextUrl = obj.optString("nextUrl", "").ifBlank { null }
            if (list.isEmpty()) null else LiveWebPage(title, list, nextUrl)
        } catch (_: Throwable) {
            null
        }
    }

    fun highlightJs(index: Int): String = """
        (function() {
            try {
                document.querySelectorAll('.ane-speaking').forEach(function(e) { e.classList.remove('ane-speaking'); });
                var el = document.querySelector('[data-ane-idx="$index"]');
                if (el) {
                    el.classList.add('ane-speaking');
                    el.scrollIntoView({ behavior: 'smooth', block: 'center' });
                }
            } catch (e) {}
        })();
    """.trimIndent()

    fun applyTranslationsJs(translated: List<String>): String {
        val jsonArr = JSONArray(translated).toString()
        return """
            (function() {
                try {
                    var arr = $jsonArr;
                    for (var i = 0; i < arr.length; i++) {
                        var el = document.querySelector('[data-ane-idx="' + i + '"]');
                        if (el && arr[i]) el.innerText = arr[i];
                    }
                } catch (e) {}
            })();
        """.trimIndent()
    }

    val RESTORE_ORIGINAL_JS = """
        (function() {
            try {
                document.querySelectorAll('[data-ane-orig]').forEach(function(el) {
                    el.innerText = el.getAttribute('data-ane-orig');
                });
            } catch (e) {}
        })();
    """.trimIndent()

    val SCROLL_BOTTOM_JS = """
        (function() {
            try {
                window.scrollTo({ top: document.body.scrollHeight, behavior: 'smooth' });
                document.querySelectorAll('div, main, section').forEach(function(el) {
                    if (el.scrollHeight > el.clientHeight + 200) {
                        el.scrollTop = el.scrollHeight;
                    }
                });
            } catch (e) {}
        })();
    """.trimIndent()
}
