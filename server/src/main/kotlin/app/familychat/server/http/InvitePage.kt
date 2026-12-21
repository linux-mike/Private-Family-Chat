package app.familychat.server.http

import app.familychat.server.repo.Invites

object InvitePage {
    /** The code is reduced to the invite alphabet before it is echoed, so nothing from the URL reaches the page as markup. */
    fun render(rawCode: String): String {
        val code = Invites.display(rawCode.take(64))
        return """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Family Chat invitation</title>
<style>
body{font-family:system-ui,sans-serif;background:#f4f6fc;color:#1b1f2a;margin:0;display:flex;min-height:100vh;align-items:center;justify-content:center}
main{background:#fff;border-radius:20px;padding:32px 28px;max-width:420px;margin:16px;box-shadow:0 6px 24px rgba(34,81,204,.15);text-align:center}
h1{color:#2251CC;font-size:1.5rem;margin:0 0 12px}
.code{font:600 1.6rem ui-monospace,monospace;letter-spacing:.08em;background:#eef2ff;border-radius:12px;padding:14px;margin:20px 0}
a.btn{display:block;background:#FF8A00;color:#fff;text-decoration:none;font-weight:600;border-radius:999px;padding:14px;margin-top:8px}
p{line-height:1.5}
</style></head><body><main>
<h1>You are invited to Family Chat</h1>
<p>A private messenger for family and friends. Your invitation code:</p>
<div class="code">$code</div>
<a class="btn" href="familychat://invite/$code">Open in Family Chat</a>
<p>If the app is not installed yet, ask the person who invited you for it, then type the code above.</p>
</main></body></html>"""
    }
}
