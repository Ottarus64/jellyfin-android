package org.jellyfin.mobile.romeserver.net

import org.jellyfin.mobile.romeserver.RomeserverTheme

/**
 * Romeserver: ruhige Offline-Seite, wenn weder Heimnetz noch Tailscale den Server erreichen.
 * Sie fragt alle zwei Sekunden nach und lädt die echte Seite von selbst, sobald ein Weg da ist.
 * Unter „Adressen“ lassen sich die beiden Adressen auch hier ändern (falls sich eine geändert hat).
 */
object RsOfflinePage {
    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")

    fun html(): String {
        val accent = hex(RomeserverTheme.accent())
        val local = esc(RsConnection.localAddress.orEmpty())
        val tailscale = esc(RsConnection.tailscaleAddress.orEmpty())
        return """<!DOCTYPE html>
<html lang="de"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="theme-color" content="#18191C">
<title>Offline</title>
<style>
:root{--a:$accent;color-scheme:dark}
*{box-sizing:border-box}
html,body{margin:0;height:100%;background:#18191C;color:#ECEDF1;font:15px/1.45 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;-webkit-tap-highlight-color:transparent}
body{display:flex;align-items:center;justify-content:center;padding:32px 24px calc(32px + env(safe-area-inset-bottom))}
main{width:100%;max-width:360px;text-align:center;animation:in .5s ease-out both}
@keyframes in{from{opacity:0;transform:translateY(8px)}}
svg{width:64px;height:64px;margin:0 auto 22px;display:block}
.ring{fill:#5C5E66}.tri{fill:var(--a);animation:p 2.4s ease-in-out infinite;transform-origin:256px 330px}
@keyframes p{50%{opacity:.55;transform:scale(.94)}}
h1{font-size:21px;font-weight:650;margin:0 0 8px;letter-spacing:-.01em}
p{margin:0 0 22px;color:#A9ABB4}
.st{display:inline-flex;align-items:center;gap:8px;font-size:13px;color:#8A8C96;margin-bottom:26px}
.st i{width:8px;height:8px;border-radius:50%;background:#E5484D;box-shadow:0 0 0 4px rgba(229,72,77,.16)}
.st.busy i{background:var(--a);box-shadow:0 0 0 4px rgba(255,255,255,.06);animation:b 1s ease-in-out infinite alternate}
@keyframes b{to{opacity:.35}}
button{font:inherit;border:0;cursor:pointer}
.go{display:block;width:100%;height:48px;border-radius:24px;background:var(--a);color:#fff;font-weight:600;font-size:15.5px}
.go:active{filter:brightness(.92)}
.ln{margin-top:14px;background:none;color:#A9ABB4;font-size:14px;padding:8px}
form{display:none;text-align:left;margin-top:18px;padding:16px;border-radius:18px;background:rgba(255,255,255,.045);box-shadow:inset 0 0 0 1px rgba(255,255,255,.06)}
form.on{display:block}
label{display:block;font-size:12.5px;color:#A9ABB4;margin:0 0 6px}
input{width:100%;height:44px;border-radius:12px;border:0;background:#24252A;color:#ECEDF1;font:inherit;padding:0 14px;margin-bottom:14px;box-shadow:inset 0 0 0 1px #34363D;outline:none}
input:focus{box-shadow:inset 0 0 0 2px var(--a)}
.sv{width:100%;height:44px;border-radius:22px;background:#34363D;color:#ECEDF1;font-weight:600}
</style></head><body><main>
<svg viewBox="10 10 492 492" aria-hidden="true"><path class="ring" fill-rule="evenodd" d="M256,23.3C194.44,23.3-3.82,382.73,26.41,443.43s429.34,60,459.24,0S317.62,23.3,256,23.3ZM406.51,390.76c-19.59,39.33-281.08,39.77-300.89,0S215.71,115.48,256.06,115.48,426.1,351.42,406.51,390.76Z"/><path class="tri" d="M256,201.62c-20.44,0-86.23,119.29-76.2,139.43s142.48,19.92,152.4,0S276.47,201.63,256,201.62Z"/></svg>
<h1>Server nicht erreichbar</h1>
<p>Weder im Heimnetz noch über Tailscale gibt es gerade eine Verbindung. Sobald der Server wieder da ist, geht es von selbst weiter.</p>
<div class="st" id="st"><i></i><span id="sx">Offline</span></div>
<button class="go" id="go" type="button">Erneut versuchen</button>
<button class="ln" id="ln" type="button">Adressen</button>
<form id="f"><label for="l">Zu Hause (lokal)</label><input id="l" inputmode="url" autocapitalize="off" spellcheck="false" placeholder="http://192.168.1.10:8096" value="$local">
<label for="t">Unterwegs (Tailscale)</label><input id="t" inputmode="url" autocapitalize="off" spellcheck="false" placeholder="http://100.64.0.1:8096" value="$tailscale">
<button class="sv" type="submit">Speichern und verbinden</button></form>
</main><script>
(function(){
var N=window.NativeInterface,st=document.getElementById('st'),sx=document.getElementById('sx');
try{N&&N.romeserverOfflinePage&&N.romeserverOfflinePage();}catch(e){}
// (rs-1.0.50) wie die echte Seite unter der Statusleiste – beim Zurück auf die echte Seite springt dann nichts
try{if(N&&N.romeserverEdge){var sat=parseFloat(N.romeserverEdge(true))||0;document.body.style.paddingTop=(32+sat)+'px';}}catch(e){}
var gone=false;
function back(){if(gone)return;gone=true;try{N&&N.romeserverEdge&&N.romeserverEdge(true);}catch(e){}try{document.querySelector('main').animate([{opacity:1,transform:'none'},{opacity:0,transform:'translateY(-6px)'}],{duration:220,easing:'ease-in',fill:'forwards'});}catch(e){}setTimeout(function(){location.reload();},230);}
function busy(on){st.classList.toggle('busy',on);sx.textContent=on?'Suche Verbindung …':'Offline';}
function poll(){fetch('/__romeserver/status',{cache:'no-store'}).then(function(r){return r.json();}).then(function(s){
if(s.state==='online'){back();return;}busy(s.state==='probing');}).catch(function(){});}
setInterval(poll,2000);
document.getElementById('go').onclick=function(){busy(true);try{N.romeserverConnRetry();}catch(e){}setTimeout(poll,600);};
document.getElementById('ln').onclick=function(){document.getElementById('f').classList.toggle('on');};
document.getElementById('f').onsubmit=function(e){e.preventDefault();busy(true);
try{N.romeserverConnSave(JSON.stringify({local:document.getElementById('l').value,tailscale:document.getElementById('t').value,enabled:true}),location.origin,'');}catch(x){}
setTimeout(poll,800);};
})();
</script></body></html>"""
    }
}
