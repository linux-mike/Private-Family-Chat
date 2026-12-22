package app.familychat.server.http

import app.familychat.protocol.AppRelease
import app.familychat.server.repo.Invites

/**
 * The pages a person sees in a browser: the invitation, and where to get the app. Plain HTML, no scripts — but for
 * the page of a group's link, whose few lines ([GROUP_SCRIPT]) are allowed by their fingerprint and nothing else.
 */
object InvitePage {
    /**
     * A group's link carries everything after "#", which a browser keeps to itself: the server never sees which
     * group it is. These lines hand that part to the app, and show the group's name — as words, never as markup.
     */
    const val GROUP_SCRIPT = """(function(){var c=location.hash.slice(1).replace(/[^A-Za-z0-9_-]/g,'');var b=document.getElementById('open');
if(!c){document.getElementById('none').hidden=false;b.hidden=true;return}
b.href='familychat://group/'+c;
try{var s=atob(c.replace(/-/g,'+').replace(/_/g,'/'));var u=decodeURIComponent(Array.prototype.map.call(s,function(x){return'%'+('00'+x.charCodeAt(0).toString(16)).slice(-2)}).join(''));
var n=JSON.parse(u).n;if(typeof n==='string'&&n){document.getElementById('name').textContent=n.slice(0,100)}}catch(e){}})();"""

    /** A call link carries its room after "#" in the same way: these lines hand it to the app. */
    const val CALL_SCRIPT = """(function(){var c=location.hash.slice(1).toLowerCase();var b=document.getElementById('open');
if(!/^[0-9a-f]{32}[va]$/.test(c)){document.getElementById('none').hidden=false;b.hidden=true;return}
b.href='familychat://call/'+c;
document.getElementById('kind').textContent=c.slice(-1)==='v'?'Video call':'Voice call'})();"""

    val CALL_SCRIPT_HASH: String = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(CALL_SCRIPT.toByteArray()))

    /** The page behind a call link. The same for every call: which one it is stays in the browser. */
    fun call(release: AppRelease? = null): String = page("Family Chat call", """<h1>You are invited to a Family Chat call</h1>
<div class="code" id="kind" style="font-family:inherit;letter-spacing:0">Call</div>
<p id="none" hidden>This link is not complete. Ask for it again.</p>
""" + (if (release == null) """<a class="btn" id="open" href="familychat://call/">Open in Family Chat</a>
<p>You need the Family Chat app and an account on this server to join. Nobody is rung: you come into the call, and
whoever else has the link can come too.</p>"""
        else """<a class="btn" id="open" href="familychat://call/">Open in Family Chat</a>
<p class="small">You need the Family Chat app and an account on this server to join. Nobody is rung: you come into the
call, and whoever else has the link can come too. No app yet? Get it here, then ask a member for an invitation to
Family Chat, and come back to this page.</p>
${getTheApp(release)}""") + """
<script>$CALL_SCRIPT</script>""")

    /** The fingerprint of [GROUP_SCRIPT], as the browser's rule for the page names it. */
    val GROUP_SCRIPT_HASH: String = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(GROUP_SCRIPT.toByteArray()))

    /** The page behind a group's invitation link. The same for every group: what the link says stays in the browser. */
    fun group(release: AppRelease? = null): String = page("Family Chat group invitation", """<h1>You are invited to a Family Chat group</h1>
<div class="code" id="name" style="font-family:inherit;letter-spacing:0">Group</div>
<p id="none" hidden>This link is not complete. Ask for it again.</p>
""" + (if (release == null) """<a class="btn" id="open" href="familychat://group/">Open in Family Chat</a>
<p>You need the Family Chat app and an account on this server to join.</p>"""
        else """<a class="btn" id="open" href="familychat://group/">Open in Family Chat</a>
<p class="small">You need the Family Chat app and an account on this server to join. No app yet? Get it here, then ask a
member for an invitation to Family Chat, and come back to this page.</p>
${getTheApp(release)}""") + """
<script>$GROUP_SCRIPT</script>""")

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
[hidden]{display:none!important}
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
