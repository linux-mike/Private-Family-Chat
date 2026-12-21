package app.familychat.server.http

import app.familychat.protocol.AppRelease
import app.familychat.server.repo.Invites

/** The pages a person sees in a browser: the invitation, and where to get the app. Plain HTML, no scripts. */
object InvitePage {
    private const val STYLE = """
body{font-family:system-ui,sans-serif;background:#f4f6fc;color:#1b1f2a;margin:0;display:flex;min-height:100vh;align-items:center;justify-content:center}
main{background:#fff;border-radius:20px;padding:32px 28px;max-width:440px;margin:16px;box-shadow:0 6px 24px rgba(34,81,204,.15);text-align:center}
h1{color:#2251CC;font-size:1.5rem;margin:0 0 12px}
h2{color:#2251CC;font-size:1.05rem;margin:28px 0 4px;text-align:left}
.code{font:600 1.6rem ui-monospace,monospace;letter-spacing:.08em;background:#eef2ff;border-radius:12px;padding:14px;margin:16px 0}
a.btn{display:block;background:#FF8A00;color:#fff;text-decoration:none;font-weight:600;border-radius:999px;padding:14px;margin-top:8px}
a.btn.blue{background:#2251CC}
p{line-height:1.5}
ol{text-align:left;line-height:1.5;padding-left:1.3em;margin:12px 0}
li{margin-bottom:8px}
.small{color:#5a6072;font-size:.9rem}
hr{border:0;border-top:1px solid #e3e7f3;margin:24px 0 0}
"""

    private fun page(title: String, body: String) = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>$title</title>
<style>$STYLE</style></head><body><main>
$body
</main></body></html>"""

    private fun megabytes(bytes: Long) = "%.0f MB".format(java.util.Locale.ROOT, bytes / 1_048_576.0).let { if (it == "0 MB") "1 MB" else it }

    /** The button and the steps to get the app onto an Android phone. [release] was checked by [AppFiles]. */
    private fun getTheApp(release: AppRelease) = """<a class="btn blue" href="/app/familychat.apk">Download Family Chat for Android</a>
<p class="small">Version ${release.versionName} · ${megabytes(release.size)}</p>
<ol>
<li>Tap <b>Download</b>. If the browser warns about this kind of file, choose <b>Download anyway</b>.</li>
<li>Open the file when it has arrived (tap <b>Open</b>, or the notification).</li>
<li>The first time, Android says the browser may not install apps: tap <b>Settings</b>, switch on
<b>Allow from this source</b>, and go back.</li>
<li>Tap <b>Install</b>. If the phone asks whether to scan or to install anyway, choose <b>Install anyway</b>.
On a Samsung phone that refuses, switch off <b>Auto Blocker</b> for a moment
(Settings › Security and privacy › Auto Blocker).</li>
</ol>"""

    /** The code is reduced to the invite alphabet before it is echoed, so nothing from the URL reaches the page as markup. */
    fun render(rawCode: String, release: AppRelease? = null): String {
        val code = Invites.display(rawCode.take(64))
        val open = """<a class="btn" href="familychat://invite/$code">Open in Family Chat</a>"""
        return page("Family Chat invitation", """<h1>You are invited to Family Chat</h1>
<p>A private messenger for family and friends. Your invitation code:</p>
<div class="code">$code</div>
""" + if (release == null) """$open
<p>If the app is not installed yet, ask the person who invited you for it, then type the code above.</p>"""
        else """<h2>1 · Get the app</h2>
<p class="small" style="text-align:left">Already installed? Go straight to step 2.</p>
${getTheApp(release)}
<h2>2 · Join</h2>
<p style="text-align:left">Come back to this page and tap the button — or open Family Chat and type the code above.</p>
$open
<hr><p class="small">Family Chat is not in an app store: it comes from the private server of the person who invited you,
and it updates itself from there.</p>""")
    }

    /** Where to get the app, without an invitation. */
    fun download(release: AppRelease): String = page("Get Family Chat", """<h1>Get Family Chat</h1>
<p>A private messenger for family and friends.</p>
${getTheApp(release)}
<hr><p class="small">To join you need an invitation from a member. The app updates itself from this server.</p>""")
}
