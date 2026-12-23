package app.familychat.server.http

import app.familychat.protocol.AppRelease
import app.familychat.server.repo.Invites

/** The languages the pages are written in. Anything else is answered in English. */
private val PAGE_LANGUAGES = setOf("en", "de", "pt")

/**
 * Which of the pages' languages a browser asks for: the one it wants most among those there are ("Accept-Language",
 * e.g. "pt-BR,pt;q=0.9,en;q=0.8"). Only so much of the header is read as a browser would ever send.
 */
fun pageLanguage(acceptLanguage: String?): String =
    acceptLanguage.orEmpty().take(400).split(',').take(20).mapIndexedNotNull { i, part ->
        val pieces = part.trim().split(';')
        val lang = pieces[0].trim().lowercase().substringBefore('-')
        val weight = pieces.drop(1).firstNotNullOfOrNull { it.trim().removePrefix("q=").takeIf { q -> q != it.trim() } }?.toDoubleOrNull() ?: 1.0
        if (lang in PAGE_LANGUAGES && weight > 0.0) Triple(lang, weight, i) else null
    }.sortedWith(compareByDescending<Triple<String, Double, Int>> { it.second }.thenBy { it.third }).firstOrNull()?.first ?: "en"

/** Everything the pages say, in one language. Fixed words only: none of it comes from a request. */
private class Words(
    /** As the page names its language to the browser. */
    val tag: String,
    val tagline: String, val open: String,
    val inviteTitle: String, val inviteHead: String, val yourCode: String, val askForApp: String,
    val stepGet: String, val alreadyThere: String, val stepJoin: String, val comeBack: String, val notInAStore: String,
    val groupTitle: String, val groupHead: String, val group: String, val incomplete: String, val youNeed: String, val noAppYet: String,
    val callTitle: String, val callHead: String, val call: String, val videoCall: String, val voiceCall: String, val nobodyRung: String,
    val download: String, val version: String, val steps: List<String>,
    val getTitle: String, val needInvitation: String,
)

private val ENGLISH = Words("en",
    tagline = "A private messenger for family and friends.", open = "Open in Family Chat",
    inviteTitle = "Family Chat invitation", inviteHead = "You are invited to Family Chat", yourCode = "Your invitation code:",
    askForApp = "If the app is not installed yet, ask the person who invited you for it, then type the code above.",
    stepGet = "1 · Get the app", alreadyThere = "Already installed? Go straight to step 2.", stepJoin = "2 · Join",
    comeBack = "Come back to this page and tap the button — or open Family Chat and type the code above.",
    notInAStore = "Family Chat is not in an app store: it comes from the private server of the person who invited you, and it updates itself from there.",
    groupTitle = "Family Chat group invitation", groupHead = "You are invited to a Family Chat group", group = "Group",
    incomplete = "This link is not complete. Ask for it again.", youNeed = "You need the Family Chat app and an account on this server to join.",
    noAppYet = "No app yet? Get it here, then ask a member for an invitation to Family Chat, and come back to this page.",
    callTitle = "Family Chat call", callHead = "You are invited to a Family Chat call", call = "Call", videoCall = "Video call", voiceCall = "Voice call",
    nobodyRung = "Nobody is rung: you come into the call, and whoever else has the link can come too.",
    download = "Download Family Chat for Android", version = "Version", steps = listOf(
        "Tap <b>Download</b>. If the browser warns about this kind of file, choose <b>Download anyway</b>.",
        "Open the file when it has arrived (tap <b>Open</b>, or the notification).",
        "The first time, Android says the browser may not install apps: tap <b>Settings</b>, switch on <b>Allow from this source</b>, and go back.",
        "Tap <b>Install</b>. If the phone asks whether to scan or to install anyway, choose <b>Install anyway</b>. On a Samsung phone that refuses, switch off <b>Auto Blocker</b> for a moment (Settings › Security and privacy › Auto Blocker)."),
    getTitle = "Get Family Chat", needInvitation = "To join you need an invitation from a member. The app updates itself from this server.")

private val GERMAN = Words("de",
    tagline = "Ein privater Messenger für Familie und Freunde.", open = "In Family Chat öffnen",
    inviteTitle = "Einladung zu Family Chat", inviteHead = "Du bist zu Family Chat eingeladen", yourCode = "Dein Einladungscode:",
    askForApp = "Wenn die App noch nicht installiert ist, bitte die Person, die dich eingeladen hat, darum und gib dann den Code oben ein.",
    stepGet = "1 · App holen", alreadyThere = "Schon installiert? Dann gleich weiter zu Schritt 2.", stepJoin = "2 · Beitreten",
    comeBack = "Komm auf diese Seite zurück und tippe auf die Schaltfläche – oder öffne Family Chat und gib den Code oben ein.",
    notInAStore = "Family Chat gibt es in keinem App-Store: Die App kommt vom privaten Server der Person, die dich eingeladen hat, und aktualisiert sich von dort selbst.",
    groupTitle = "Einladung in eine Family-Chat-Gruppe", groupHead = "Du bist in eine Family-Chat-Gruppe eingeladen", group = "Gruppe",
    incomplete = "Dieser Link ist nicht vollständig. Bitte noch einmal darum.", youNeed = "Zum Beitreten brauchst du die Family-Chat-App und ein Konto auf diesem Server.",
    noAppYet = "Noch keine App? Hol sie dir hier, bitte dann ein Mitglied um eine Einladung zu Family Chat und komm auf diese Seite zurück.",
    callTitle = "Family-Chat-Anruf", callHead = "Du bist zu einem Family-Chat-Anruf eingeladen", call = "Anruf", videoCall = "Videoanruf", voiceCall = "Sprachanruf",
    nobodyRung = "Es klingelt bei niemandem: Du kommst in den Anruf, und wer den Link sonst noch hat, kann auch dazukommen.",
    download = "Family Chat für Android herunterladen", version = "Version", steps = listOf(
        "Tippe auf <b>Herunterladen</b>. Wenn der Browser vor dieser Art von Datei warnt, wähle <b>Trotzdem herunterladen</b>.",
        "Öffne die Datei, sobald sie da ist (tippe auf <b>Öffnen</b> oder auf die Benachrichtigung).",
        "Beim ersten Mal sagt Android, dass der Browser keine Apps installieren darf: Tippe auf <b>Einstellungen</b>, schalte <b>Von dieser Quelle zulassen</b> ein und geh zurück.",
        "Tippe auf <b>Installieren</b>. Wenn das Handy fragt, ob es prüfen oder trotzdem installieren soll, wähle <b>Trotzdem installieren</b>. Weigert sich ein Samsung-Handy, schalte <b>Auto Blocker</b> kurz aus (Einstellungen › Sicherheit und Datenschutz › Auto Blocker)."),
    getTitle = "Family Chat holen", needInvitation = "Zum Beitreten brauchst du eine Einladung von einem Mitglied. Die App aktualisiert sich von diesem Server selbst.")

private val PORTUGUESE = Words("pt-BR",
    tagline = "Um mensageiro privado para a família e os amigos.", open = "Abrir no Family Chat",
    inviteTitle = "Convite para o Family Chat", inviteHead = "Você recebeu um convite para o Family Chat", yourCode = "Seu código de convite:",
    askForApp = "Se o app ainda não estiver instalado, peça-o a quem convidou você e depois digite o código acima.",
    stepGet = "1 · Baixe o app", alreadyThere = "Já instalou? Vá direto para o passo 2.", stepJoin = "2 · Entre",
    comeBack = "Volte a esta página e toque no botão — ou abra o Family Chat e digite o código acima.",
    notInAStore = "O Family Chat não está em nenhuma loja de apps: ele vem do servidor privado de quem convidou você e se atualiza por lá.",
    groupTitle = "Convite para um grupo do Family Chat", groupHead = "Você recebeu um convite para um grupo do Family Chat", group = "Grupo",
    incomplete = "Este link não está completo. Peça-o de novo.", youNeed = "Para entrar, você precisa do app Family Chat e de uma conta neste servidor.",
    noAppYet = "Ainda não tem o app? Baixe aqui, depois peça a um participante um convite para o Family Chat e volte a esta página.",
    callTitle = "Ligação do Family Chat", callHead = "Você recebeu um convite para uma ligação do Family Chat", call = "Ligação", videoCall = "Chamada de vídeo", voiceCall = "Ligação de voz",
    nobodyRung = "Ninguém é chamado: você entra na ligação, e quem mais tiver o link também pode entrar.",
    download = "Baixar o Family Chat para Android", version = "Versão", steps = listOf(
        "Toque em <b>Baixar</b>. Se o navegador avisar sobre este tipo de arquivo, escolha <b>Baixar mesmo assim</b>.",
        "Abra o arquivo quando ele chegar (toque em <b>Abrir</b> ou na notificação).",
        "Na primeira vez, o Android diz que o navegador não pode instalar apps: toque em <b>Configurações</b>, ative <b>Permitir desta fonte</b> e volte.",
        "Toque em <b>Instalar</b>. Se o celular perguntar se deve verificar ou instalar mesmo assim, escolha <b>Instalar mesmo assim</b>. Em um celular Samsung que recusar, desative o <b>Bloqueador automático</b> por um momento (Configurações › Segurança e privacidade › Bloqueador automático)."),
    getTitle = "Baixe o Family Chat", needInvitation = "Para entrar, você precisa de um convite de um participante. O app se atualiza por este servidor.")

private fun words(lang: String) = when (lang) { "de" -> GERMAN; "pt" -> PORTUGUESE; else -> ENGLISH }

/** As a page names its language to the browser and to whoever keeps a copy of it ("de", "pt-BR", "en"). */
fun pageLanguageTag(lang: String): String = words(lang).tag

/**
 * The pages a person sees in a browser: the invitation, and where to get the app. Plain HTML, no scripts — but for
 * the pages of a group's link and of a call link, whose few lines are allowed by their fingerprint and nothing else.
 * Each page is there in every one of the pages' languages ([pageLanguage]); the few lines are the same in all.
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


    /**
     * A call link carries its room after "#" in the same way: these lines hand it to the app, and pick which of the
     * two kinds of call the page names — the words for both wait in the page, in its language.
     */
    const val CALL_SCRIPT = """(function(){var c=location.hash.slice(1).toLowerCase();var b=document.getElementById('open');
if(!/^[0-9a-f]{32}[va]$/.test(c)){document.getElementById('none').hidden=false;b.hidden=true;return}
b.href='familychat://call/'+c;
var k=document.getElementById('kind');k.textContent=k.getAttribute(c.slice(-1)==='v'?'data-v':'data-a')})();"""

    val CALL_SCRIPT_HASH: String = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(CALL_SCRIPT.toByteArray()))

    /** The page behind a call link. The same for every call: which one it is stays in the browser. */
    fun call(release: AppRelease? = null, lang: String = "en"): String = words(lang).let { w -> page(w, w.callTitle, """<h1>${w.callHead}</h1>
<div class="code" id="kind" data-v="${w.videoCall}" data-a="${w.voiceCall}" style="font-family:inherit;letter-spacing:0">${w.call}</div>
<p id="none" hidden>${w.incomplete}</p>
<a class="btn" id="open" href="familychat://call/">${w.open}</a>
""" + (if (release == null) "<p>${w.youNeed} ${w.nobodyRung}</p>"
        else """<p class="small">${w.youNeed} ${w.nobodyRung} ${w.noAppYet}</p>
${getTheApp(w, release)}""") + """
<script>$CALL_SCRIPT</script>""") }

    /** The fingerprint of [GROUP_SCRIPT], as the browser's rule for the page names it. */
    val GROUP_SCRIPT_HASH: String = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(GROUP_SCRIPT.toByteArray()))

    /** The page behind a group's invitation link. The same for every group: what the link says stays in the browser. */
    fun group(release: AppRelease? = null, lang: String = "en"): String = words(lang).let { w -> page(w, w.groupTitle, """<h1>${w.groupHead}</h1>
<div class="code" id="name" style="font-family:inherit;letter-spacing:0">${w.group}</div>
<p id="none" hidden>${w.incomplete}</p>
<a class="btn" id="open" href="familychat://group/">${w.open}</a>
""" + (if (release == null) "<p>${w.youNeed}</p>"
        else """<p class="small">${w.youNeed} ${w.noAppYet}</p>
${getTheApp(w, release)}""") + """
<script>$GROUP_SCRIPT</script>""") }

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

    private fun page(w: Words, title: String, body: String) = """<!doctype html>
<html lang="${w.tag}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>$title</title>
<style>$STYLE</style></head><body><main>
$body
</main></body></html>"""

    private fun megabytes(bytes: Long) = "%.0f MB".format(java.util.Locale.ROOT, bytes / 1_048_576.0).let { if (it == "0 MB") "1 MB" else it }

    /** The button and the steps to get the app onto an Android phone. [release] was checked by [AppFiles]. */
    private fun getTheApp(w: Words, release: AppRelease) = """<a class="btn blue" href="/app/familychat.apk">${w.download}</a>
<p class="small">${w.version} ${release.versionName} · ${megabytes(release.size)}</p>
<ol>
${w.steps.joinToString("\n") { "<li>$it</li>" }}
</ol>"""

    /** The code is reduced to the invite alphabet before it is echoed, so nothing from the URL reaches the page as markup. */
    fun render(rawCode: String, release: AppRelease? = null, lang: String = "en"): String {
        val w = words(lang)
        val code = Invites.display(rawCode.take(64))
        val open = """<a class="btn" href="familychat://invite/$code">${w.open}</a>"""
        return page(w, w.inviteTitle, """<h1>${w.inviteHead}</h1>
<p>${w.tagline} ${w.yourCode}</p>
<div class="code">$code</div>
""" + if (release == null) """$open
<p>${w.askForApp}</p>"""
        else """<h2>${w.stepGet}</h2>
<p class="small" style="text-align:left">${w.alreadyThere}</p>
${getTheApp(w, release)}
<h2>${w.stepJoin}</h2>
<p style="text-align:left">${w.comeBack}</p>
$open
<hr><p class="small">${w.notInAStore}</p>""")
    }

    /** Where to get the app, without an invitation. */
    fun download(release: AppRelease, lang: String = "en"): String = words(lang).let { w -> page(w, w.getTitle, """<h1>${w.getTitle}</h1>
<p>${w.tagline}</p>
${getTheApp(w, release)}
<hr><p class="small">${w.needInvitation}</p>""") }
}
