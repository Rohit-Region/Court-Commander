package com.courtcommander.app

import android.content.Context
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Serves the scoreboard to any phone or laptop on the same Wi-Fi or on this
 * phone's hotspot: open http://ADDRESS:8080 in a browser, nothing to install.
 * A plain socket server keeps the app free of a web-framework dependency for
 * two tiny routes.
 */
object DisplayServer {
    const val PORT = 8080
    @Volatile private var socket: ServerSocket? = null
    @Volatile private var appContext: Context? = null

    /**
     * The last request from another device and how it went, for the Score tab and the system log.
     * When a viewer cannot connect, this shows whether its request reached this phone at all.
     */
    @Volatile var lastVisit: String? = null
        private set

    /**
     * The page's fonts come from the app's own copies, not the internet: a phone on this
     * phone's hotspot at a court has no internet, and a fallback face would lose the look.
     */
    private val FONTS = mapOf(
        "/f/600.ttf" to R.font.barlow_condensed_semibold,
        "/f/700.ttf" to R.font.barlow_condensed_bold,
        "/f/800.ttf" to R.font.barlow_condensed_extrabold,
        "/f/800i.ttf" to R.font.barlow_condensed_extrabold_italic,
    )

    fun start(context: Context) {
        appContext = context.applicationContext
        if (socket != null) return
        val s = runCatching { ServerSocket(PORT) }.getOrNull() ?: return
        socket = s
        LiveVideo.start()
        thread(name = "DisplayServer", isDaemon = true) {
            while (!s.isClosed) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    val from = client.inetAddress?.hostAddress?.removePrefix("::ffff:") ?: "?"
                    runCatching { client.use(::serve) }.onFailure { note(from, "failed: ${it.javaClass.simpleName} ${it.message.orEmpty()}") }
                }
            }
        }
    }

    fun stop() {
        LiveVideo.stop()
        socket?.close()
        socket = null
    }

    /** Addresses other devices can reach this phone on, best first, e.g. "192.168.43.1:8080". */
    fun addresses(): List<String> = runCatching {
        rankAddresses(
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { nic -> nic.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nic.name to it.hostAddress.orEmpty() } },
        ).map { "$it:$PORT" }
    }.getOrDefault(emptyList())

    private fun serve(client: Socket) {
        client.soTimeout = 5_000
        val from = client.inetAddress?.hostAddress?.removePrefix("::ffff:") ?: "?"
        val input = java.io.PushbackInputStream(client.getInputStream(), 1)
        // The first byte tells a plain request from a browser that insists on a secure (https)
        // connection, which this server cannot speak: such a browser sends a TLS hello (0x16).
        val first = try {
            input.read()
        } catch (e: java.net.SocketTimeoutException) {
            // Browsers open spare connections ahead of time and may never use them.
            note(from, "opened a connection and sent nothing")
            return
        }
        if (first < 0) return
        if (first == 0x16) {
            note(from, "browser asked for a secure https connection; use plain http://")
            return
        }
        input.unread(first)
        val reader = input.bufferedReader()
        val requestLine = reader.readLine() ?: return
        note(from, "asked ${requestLine.substringBeforeLast(' ')}")
        // Read the rest of the request before answering. Closing a socket with request bytes still
        // unread makes the system send a reset, and a browser on a slow hotspot link then drops the
        // page it was receiving and reports the site as unreachable.
        while (true) {
            val header = reader.readLine() ?: break
            if (header.isEmpty()) break
        }
        val path = requestLine.split(" ").getOrNull(1) ?: "/"
        FONTS[path]?.let { id ->
            val bytes = appContext?.resources?.openRawResource(id)?.use { it.readBytes() }
                ?: return respond(client, "404 Not Found", "text/plain", "Not found".toByteArray())
            // Fonts never change while the app runs; the score must never be cached.
            return respond(client, "200 OK", "font/ttf", bytes, cache = "max-age=86400")
        }
        val (type, body) = when (path) {
            "/score.json" -> "application/json" to Scoreboard.json()
            "/" -> "text/html; charset=utf-8" to PAGE
            else -> return respond(client, "404 Not Found", "text/plain", "Not found".toByteArray())
        }
        respond(client, "200 OK", type, body.toByteArray())
    }

    private fun note(from: String, what: String) {
        // The phone's own loopback checks are not viewers.
        if (from == "127.0.0.1") return
        lastVisit = "$from: $what at " + java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        Log.i("DisplayServer", lastVisit!!)
    }

    private fun respond(client: Socket, status: String, type: String, bytes: ByteArray, cache: String = "no-store") {
        val head = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: $cache\r\nConnection: close\r\n\r\n"
        client.getOutputStream().apply {
            write(head.toByteArray())
            write(bytes)
            flush()
        }
        note(client.inetAddress?.hostAddress?.removePrefix("::ffff:") ?: "?", "sent ${status.substringBefore(' ')} (${bytes.size} bytes)")
        // A graceful finish: say we are done sending, then let the browser close its side,
        // so the end of the page is never cut off by a reset.
        runCatching {
            client.shutdownOutput()
            client.soTimeout = 1_000
            val input = client.getInputStream()
            val sink = ByteArray(1024)
            while (input.read(sink) >= 0) Unit
        }
    }

    /**
     * The scoreboard page in the broadcast look: slanted name strips, rolling points
     * and the call banner sliding in when a new call arrives. It polls /score.json
     * once a second. Written without "dollar" signs so it sits in a Kotlin string as is.
     */
    private val PAGE = """
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<title>Court Commander score</title>
<style>
  @font-face{font-family:Barlow;src:url(/f/600.ttf);font-weight:600}
  @font-face{font-family:Barlow;src:url(/f/700.ttf);font-weight:700}
  @font-face{font-family:Barlow;src:url(/f/800.ttf);font-weight:800}
  @font-face{font-family:Barlow;src:url(/f/800i.ttf);font-weight:800;font-style:italic}
  :root{--ground:#04060B;--panel:#0A1220;--raised:#111C2E;--hair:#1C2A40;--outline:#2F4563;--chalk:#F2F7FF;--muted:#A3B4CC;
    --accent:#1FE0FF;--deep:#0B8FB3;--onaccent:#021018;--in:#3FF0B2;--out:#FF4A64;--close:#FFB627;--oncall:#05090F;
    --plate:#F2F8FF;--plateshade:#D5E3F2;--ink:#06101C;--inkmuted:#36506E;--glass:rgba(7,12,22,.92);
    --strip:linear-gradient(90deg,#16C6EA,#0B8FB3);
    --font:Barlow,"Roboto Condensed","Arial Narrow",sans-serif-condensed,system-ui,sans-serif;color-scheme:dark}
  *{box-sizing:border-box}
  html,body{height:100%}
  body{margin:0;background:var(--ground);color:var(--chalk);font-family:var(--font);display:flex;flex-direction:column;gap:10px;
    padding:max(10px,env(safe-area-inset-top)) max(10px,env(safe-area-inset-right)) max(10px,env(safe-area-inset-bottom)) max(10px,env(safe-area-inset-left));overflow:hidden}
  .top{display:flex;align-items:stretch;gap:0;min-height:34px}
  .game{background:var(--strip);color:var(--onaccent);font-weight:800;letter-spacing:.18em;font-size:clamp(13px,2.4vw,18px);
    padding:6px 28px 6px 14px;clip-path:polygon(0 0,100% 0,calc(100% - 14px) 100%,0 100%);display:flex;align-items:center;gap:10px}
  .note{flex:1;display:flex;align-items:center;padding:0 14px;font-weight:700;letter-spacing:.08em;text-transform:uppercase;
    font-size:clamp(13px,2.4vw,18px);color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;min-width:0}
  .note.off{color:var(--out)}
  .dot{width:8px;height:8px;border-radius:50%;background:var(--onaccent);opacity:.35}
  .board{flex:1;display:grid;grid-template-columns:1fr 1fr;gap:10px;min-height:0}
  .team{position:relative;background:var(--panel);border:1px solid var(--hair);border-radius:8px;display:flex;flex-direction:column;overflow:hidden;min-width:0;transition:border-color .3s}
  .team.serving{border:2px solid var(--accent)}
  .team.won{border:2px solid var(--in)}
  .name{align-self:flex-start;max-width:85%;font-weight:800;letter-spacing:.14em;text-transform:uppercase;font-size:clamp(16px,3.4vw,34px);
    background:var(--raised);color:var(--chalk);padding:7px 40px 7px 16px;clip-path:polygon(0 0,100% 0,calc(100% - 22px) 100%,0 100%);
    white-space:nowrap;overflow:hidden;text-overflow:ellipsis;transition:background .3s,color .3s}
  .serving .name{background:var(--strip);color:var(--onaccent)}
  .won .name{background:var(--in);color:var(--onaccent)}
  .pts{flex:1;position:relative;overflow:hidden;min-height:0;container-type:size}
  /* Sized from the box the digits sit in, so they never run into the name or the games pill. */
  .pts span{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;font-weight:800;line-height:1;
    font-size:clamp(96px,min(30vw,40vh),360px);font-size:min(100cqh,62cqw);font-variant-numeric:tabular-nums;letter-spacing:-.02em}
  .won .pts span{color:var(--in)}
  .meta{display:flex;gap:14px;align-items:center;justify-content:center;flex-wrap:wrap;padding:0 10px 14px;font-size:clamp(13px,2.6vw,22px)}
  .games{font-weight:700;letter-spacing:.06em;color:var(--muted);background:var(--raised);border-radius:4px;padding:3px 10px;font-variant-numeric:tabular-nums}
  .serve{display:none;align-items:center;gap:8px;color:var(--close);font-weight:700;letter-spacing:.14em}
  .serving .serve{display:flex}
  .serve i{width:.55em;height:.55em;border-radius:50%;background:var(--close);box-shadow:0 0 10px var(--close);animation:pulse 1.6s ease-in-out infinite}
  .lower{display:flex;min-height:clamp(64px,13vh,104px);filter:drop-shadow(0 8px 18px rgba(0,0,0,.5))}
  .lower[hidden]{display:none}
  .verdict{position:relative;overflow:hidden;display:flex;align-items:center;padding:0 34px 0 18px;font-weight:800;font-style:italic;
    font-size:clamp(30px,6.4vw,64px);line-height:.9;color:var(--oncall);clip-path:polygon(0 0,100% 0,calc(100% - 22px) 100%,0 100%);text-transform:uppercase}
  .verdict.IN{background:var(--in)}.verdict.OUT{background:var(--out)}.verdict.CLOSE{background:var(--close);font-size:clamp(20px,3.6vw,38px)}.verdict.NONE{background:var(--muted)}
  .verdict::after{content:"";position:absolute;inset:0;background:linear-gradient(105deg,transparent 30%,rgba(255,255,255,.55) 50%,transparent 70%);transform:translateX(-120%)}
  .side{flex:1;display:flex;flex-direction:column;min-width:0;margin-left:-14px}
  .tag{display:flex;justify-content:space-between;gap:10px;background:var(--glass);border-top:2px solid var(--accent);padding:5px 14px 4px 26px;
    font-weight:700;letter-spacing:.12em;font-size:clamp(12px,2vw,16px);color:var(--muted);text-transform:uppercase}
  .plate{flex:1;display:flex;align-items:center;justify-content:space-between;gap:12px;background:linear-gradient(180deg,var(--plate),var(--plateshade));
    color:var(--ink);padding:4px 30px 4px 26px;clip-path:polygon(0 0,100% 0,calc(100% - 18px) 100%,0 100%);min-width:0}
  .margin b{font-weight:800;font-size:clamp(24px,4.6vw,46px)}
  .margin small{font-weight:700;font-size:clamp(12px,2vw,17px);letter-spacing:.06em;margin-left:4px}
  .margin div{font-weight:700;font-size:clamp(11px,1.7vw,14px);letter-spacing:.12em;color:var(--inkmuted)}
  .speed{text-align:right;white-space:nowrap}
  .speed b{display:block;font-weight:800;font-size:clamp(20px,4vw,40px)}
  .speed em{font-style:normal;font-weight:800;font-size:clamp(10px,1.5vw,13px);letter-spacing:.14em;background:var(--ink);color:#fff;padding:2px 6px}
  .speed em.rough{background:#8A5A00}
  @keyframes rollInUp{from{transform:translateY(100%);opacity:0}to{transform:none;opacity:1}}
  @keyframes rollOutUp{to{transform:translateY(-100%);opacity:0}}
  @keyframes rollInDown{from{transform:translateY(-100%);opacity:0}to{transform:none;opacity:1}}
  @keyframes rollOutDown{to{transform:translateY(100%);opacity:0}}
  @keyframes slideIn{from{transform:translateX(-108%)}to{transform:none}}
  @keyframes sheen{to{transform:translateX(120%)}}
  @keyframes pulse{50%{opacity:.35}}
  .in-up{animation:rollInUp .45s cubic-bezier(.2,.8,.2,1) both}.out-up{animation:rollOutUp .45s cubic-bezier(.2,.8,.2,1) both}
  .in-down{animation:rollInDown .45s cubic-bezier(.2,.8,.2,1) both}.out-down{animation:rollOutDown .45s cubic-bezier(.2,.8,.2,1) both}
  .lower.enter{animation:slideIn .7s cubic-bezier(.34,1.45,.64,1) both}
  .lower.enter .verdict::after{animation:sheen 1s .55s ease-out both}
  @media (orientation:portrait){
    .board{grid-template-columns:1fr;grid-template-rows:1fr 1fr}
  }
  @media (prefers-reduced-motion:reduce){*{animation:none!important;transition:none!important}}
</style></head><body>
<div class="top"><div class="game"><span id="game">GAME 1</span></div><div class="note" id="note"></div></div>
<div class="board">
  <div class="team" id="ta"><div class="name" id="na">&nbsp;</div><div class="pts" id="pa"><span>0</span></div>
    <div class="meta"><div class="games" id="ga">GAMES 0</div><div class="serve"><i></i><span class="sv"></span></div></div></div>
  <div class="team" id="tb"><div class="name" id="nb">&nbsp;</div><div class="pts" id="pb"><span>0</span></div>
    <div class="meta"><div class="games" id="gb">GAMES 0</div><div class="serve"><i></i><span class="sv"></span></div></div></div>
</div>
<div class="lower" id="lower" hidden>
  <div class="verdict" id="verdict"></div>
  <div class="side">
    <div class="tag"><span>Line call</span><span id="rally"></span></div>
    <div class="plate">
      <div class="margin"><b id="cm"></b><small id="dir"></small><div id="sigma"></div></div>
      <div class="speed" id="speed"><b id="kmh"></b><em id="conf"></em></div>
    </div>
  </div>
</div>
<script>
const byId = id => document.getElementById(id);
const shown = {pa: null, pb: null};
let lastCall = null;

// A new point slides up into place and an undo slides back down, like the app's scoreboard.
function roll(id, value) {
  const box = byId(id), before = shown[id];
  shown[id] = value;
  if (before === null || before === value) { if (before === null) box.firstElementChild.textContent = value; return; }
  const up = value > before;
  const old = box.lastElementChild;
  old.className = up ? 'out-up' : 'out-down';
  old.addEventListener('animationend', () => old.remove(), {once: true});
  const next = document.createElement('span');
  next.textContent = value;
  next.className = up ? 'in-up' : 'in-down';
  box.appendChild(next);
}

const TAGS = {exact: ['MEASURED', ''], approximate: ['APPROX', 'rough'], at_least: ['AT LEAST', 'rough']};

function showCall(c) {
  const lower = byId('lower');
  if (!c) { lower.hidden = true; lastCall = null; return; }
  const key = JSON.stringify(c);
  if (key === lastCall) return;
  lastCall = key;
  const kind = c.label === 'TOO CLOSE' ? 'CLOSE' : (c.label === 'IN' || c.label === 'OUT' ? c.label : 'NONE');
  const v = byId('verdict');
  v.className = 'verdict ' + kind;
  v.innerHTML = c.label === 'TOO CLOSE' ? 'Too<br>close' : c.label;
  byId('rally').textContent = 'R' + c.rally;
  byId('cm').textContent = Math.abs(c.marginCm).toFixed(1);
  byId('dir').textContent = c.label === 'TOO CLOSE' ? 'CM' : (c.marginCm >= 0 ? 'CM IN' : 'CM OUT');
  byId('sigma').textContent = c.sigmaCm != null ? '\u00B1 ' + c.sigmaCm.toFixed(1) + ' CM' : '';
  byId('speed').hidden = !c.speedText;
  byId('kmh').textContent = c.speedText || '';
  const tag = TAGS[c.speedLabel] || TAGS.approximate;
  byId('conf').textContent = tag[0];
  byId('conf').className = tag[1];
  // Restart the entrance even when the banner was already up: a new call is news.
  lower.hidden = false;
  lower.classList.remove('enter');
  void lower.offsetWidth;
  lower.classList.add('enter');
}

async function tick() {
  try {
    const s = await (await fetch('/score.json', {cache: 'no-store'})).json();
    byId('na').textContent = s.a.name; byId('nb').textContent = s.b.name;
    roll('pa', s.a.points); roll('pb', s.b.points);
    byId('ga').textContent = 'GAMES ' + s.a.games; byId('gb').textContent = 'GAMES ' + s.b.games;
    const side = s.serveFromRight ? 'RIGHT' : 'LEFT';
    document.querySelectorAll('.sv').forEach(e => e.textContent = 'SERVING \u00B7 ' + side);
    byId('ta').classList.toggle('serving', s.server === 'A' && !s.winner);
    byId('tb').classList.toggle('serving', s.server === 'B' && !s.winner);
    byId('ta').classList.toggle('won', s.winner === s.a.name);
    byId('tb').classList.toggle('won', s.winner === s.b.name);
    byId('game').textContent = 'GAME ' + (s.games.length + 1);
    const note = byId('note');
    note.classList.remove('off');
    note.textContent = s.winner ? s.winner + ' win the match' : (s.note || (s.games.length ? 'Games ' + s.games.join(', ') : ''));
    showCall(s.call);
  } catch (e) {
    // The last score stays up: a blank board mid-rally is worse than a stale one.
    const note = byId('note');
    note.classList.add('off');
    note.textContent = 'Lost the scoring phone, retrying';
  }
}
tick(); setInterval(tick, 1000);
</script></body></html>
""".trimIndent()
}

/**
 * Orders (interface, IPv4) pairs so the QR code points where a nearby phone can
 * actually connect. Mobile-data addresses are dropped: the carrier's network
 * never routes a phone on the hotspot back to them, yet they often come first
 * in the system's list. Hotspot and Wi-Fi interfaces lead, then other private
 * addresses; anything unknown is kept last rather than hidden.
 */
internal fun rankAddresses(found: List<Pair<String, String>>): List<String> {
    val cellular = listOf("rmnet", "r_rmnet", "ccmni", "clat", "v4-", "pdp", "ppp", "seth", "dummy", "tun", "ip6tnl", "ims")
    val local = listOf("ap", "swlan", "softap", "wlan", "wigig", "eth", "rndis", "usb", "bt-pan")
    fun private(ip: String): Boolean {
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
    }
    return found
        .filter { (name, ip) -> ip.isNotEmpty() && cellular.none { name.startsWith(it) } }
        .sortedBy { (name, ip) ->
            when {
                local.any { name.startsWith(it) } && private(ip) -> 0
                private(ip) -> 1
                else -> 2
            }
        }
        .map { it.second }
        .distinct()
}
