<?php
/**
 * Camera Famille Zakia — VUE EN DIRECT
 * Affiche le flux MJPEG relayé par le téléphone (relay.php?action=stream).
 */
require __DIR__ . '/config.php';
require __DIR__ . '/lib_cameras.php';

session_set_cookie_params([
    'lifetime' => 2592000, 'path' => '/', 'httponly' => true,
    'samesite' => 'Lax', 'secure' => !empty($_SERVER['HTTPS']),
]);
session_start();

if (empty($_SESSION['auth'])) {
    header('Location: index.php');
    exit;
}

// caméras = dossiers Nextcloud (cuisine, salle TV...)
$cams = nextcloud_list($NEXTCLOUD);
$hidden = $HIDDEN_CAMERAS ?? [];
$cams = array_values(array_filter($cams, fn($c) => !in_array($c, $hidden, true)));

$cam = trim((string)($_GET['cam'] ?? ''));
if ($cam === '' || !in_array($cam, $cams, true)) {
    $cam = $cams[0] ?? '';
}
?>
<!DOCTYPE html>
<html lang="fr">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>Direct — <?= htmlspecialchars($cam !== '' ? $cam : 'Cameras') ?> — Camera Famille Zakia</title>
<link rel="manifest" href="manifest.json">
<meta name="theme-color" content="#0b0f17">
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="Cameras Zakia">
<style>
  :root { --blue:#3F51B5; --blue2:#3F74F6; }
  * { box-sizing:border-box; }
  body { margin:0; font-family:system-ui,-apple-system,Segoe UI,Roboto,Arial,sans-serif;
         background:#0b0f17; color:#e8ecf5; }
  header { background:linear-gradient(135deg,#1a237e,#3949ab); padding:14px 18px;
           display:flex; align-items:center; gap:14px; flex-wrap:wrap; }
  header h1 { font-size:17px; margin:0; font-weight:600; }
  header a { color:#c7d2ff; text-decoration:none; font-size:14px; }
  .live-dot { width:10px; height:10px; border-radius:50%; background:#43A047;
              box-shadow:0 0 0 0 rgba(67,160,71,.8); animation:pulse 1.4s infinite; }
  @keyframes pulse { 0%{box-shadow:0 0 0 0 rgba(67,160,71,.7)} 70%{box-shadow:0 0 0 10px rgba(67,160,71,0)} 100%{box-shadow:0 0 0 0 rgba(67,160,71,0)} }
  main { max-width:1100px; margin:16px auto; padding:0 12px; }
  .tabs { display:flex; gap:10px; flex-wrap:wrap; margin-bottom:12px; }
  .tabs a { padding:10px 16px; border-radius:999px; background:#161d2b; color:#cdd6ea;
            text-decoration:none; font-size:14px; border:1px solid #243049; }
  .tabs a.active { background:var(--blue); color:#fff; border-color:var(--blue); }
  .frame { position:relative; background:#000; border-radius:14px; overflow:hidden;
           box-shadow:0 8px 30px rgba(0,0,0,.45); }
  .frame img { display:block; width:100%; height:auto; min-height:240px;
               transform-origin:center center; transition:transform .2s ease; }
  .overlay { position:absolute; top:10px; left:10px; display:flex; align-items:center; gap:8px;
             background:rgba(0,0,0,.55); padding:6px 10px; border-radius:999px; font-size:12px; }
  .muted { color:#8b96ad; font-size:13px; }
  .empty { padding:40px 20px; text-align:center; color:#9aa2b8; }
  .ctrls { margin-top:16px; display:flex; gap:22px; flex-wrap:wrap; align-items:center; justify-content:center; }
  .dpad { display:grid; grid-template-columns:repeat(3,58px); grid-template-rows:repeat(3,58px); gap:6px; }
  .dpad button { border:1px solid #2b3a57; background:#161d2b; color:#dbe3f3; border-radius:12px;
                 font-size:21px; cursor:pointer; touch-action:none; user-select:none; -webkit-user-select:none; }
  .dpad button:active { background:var(--blue); }
  .dpad .up { grid-area:1/2; } .dpad .left { grid-area:2/1; }
  .dpad .center { grid-area:2/2; font-size:15px; }
  .dpad .right { grid-area:2/3; } .dpad .down { grid-area:3/2; }
  .ctrlrow { display:flex; flex-direction:column; gap:8px; }
  .ctrlrow button { border:1px solid #2b3a57; background:#161d2b; color:#e8ecf5; border-radius:12px;
                    padding:13px 18px; font-size:15px; cursor:pointer; min-width:210px;
                    touch-action:none; user-select:none; -webkit-user-select:none; }
  .ctrlrow button:hover { border-color:#3F74F6; }
  .ctrlrow button.on { background:#43A047; border-color:#43A047; color:#fff; }
  .ctrlrow button.recording { background:#E53935; border-color:#E53935; color:#fff; }
  .needs-phone.off { opacity:.4; pointer-events:none; }
  #phoneState { text-align:center; margin:12px 0 0; font-size:14px; min-height:22px; }
  #phoneState.online { color:#6ee7a0; }
  #phoneState.offline { color:#ffb4a2; }
  #cmdStatus { min-height:20px; text-align:center; margin:10px 0 0; }
  @media (max-width:640px) { .ctrls { flex-direction:column; } .ctrlrow { width:100%; } .ctrlrow button { width:100%; } }
  footer { text-align:center; color:#5e6b85; font-size:12px; padding:18px; }
</style>
</head>
<body>
<header>
  <div class="live-dot"></div>
  <h1>Camera Famille Zakia — Direct</h1>
  <a href="index.php" style="margin-left:auto">← Retour</a>
</header>
<main>
<?php if (!$cams): ?>
  <div class="frame"><div class="empty">Aucune caméra configurée pour le moment.</div></div>
<?php else: ?>
  <div class="tabs">
    <?php foreach ($cams as $c): ?>
      <a href="live.php?cam=<?= rawurlencode($c) ?>" class="<?= $c === $cam ? 'active' : '' ?>">
        <?= htmlspecialchars($c) ?>
      </a>
    <?php endforeach; ?>
  </div>
  <div class="frame">
    <div class="overlay"><span class="live-dot"></span> DIRECT — <?= htmlspecialchars($cam) ?></div>
    <img id="live"
         src="relay.php?action=stream&cam=<?= rawurlencode($cam) ?>&t=<?= time() ?>"
         alt="Direct <?= htmlspecialchars($cam) ?>"
         onerror="scheduleReload()">
  </div>

  <div class="ctrls">
    <div class="dpad needs-phone" aria-label="Position de la caméra">
      <button class="up" data-dir="1" title="Haut">▲</button>
      <button class="left" data-dir="3" title="Gauche">◀</button>
      <button class="center" id="btnCenter" title="Recentrer">●</button>
      <button class="right" data-dir="2" title="Droite">▶</button>
      <button class="down" data-dir="0" title="Bas">▼</button>
    </div>
    <div class="ctrlrow">
      <button id="btnLamp" class="needs-phone">💡 Lampe (flash)</button>
      <button id="btnIr" class="needs-phone">🌙 Vision nuit</button>
      <button id="btnTalk" class="needs-phone">🎤 Parler</button>
      <button id="btnRotate">🔄 Rotation 0°</button>
    </div>
  </div>
  <p class="muted" id="phoneState">Vérification du téléphone…</p>
  <p class="muted" id="cmdStatus"></p>

  <p class="muted" style="margin-top:2px" id="hint">
    Le direct vient du téléphone qui surveille la maison. Si l'image se fige,
    la page se reconnecte automatiquement. « Parler » : maintiens le bouton en parlant,
    relâche pour envoyer (12 s max). Les boutons Lampe / Position / Parler nécessitent
    l'app v2.2 sur le téléphone (lien de téléchargement sur l'accueil).
  </p>
<?php endif; ?>
</main>
<footer>Camera Famille Zakia — serveur privé</footer>
<script>
let tries = 0;
function scheduleReload() {
  tries++;
  const img = document.getElementById('live');
  if (!img) return;
  const t = document.getElementById('hint');
  if (t) t.textContent = 'Reconnexion au direct… (essai ' + tries + ')';
  setTimeout(() => {
    const base = img.src.split('&t=')[0];
    img.src = base + '&t=' + Date.now();
  }, Math.min(1000 * tries, 5000));
}
// Le flux MJPEG ne déclenche pas onerror quand il se coupe.
// On ne recharge QUE si aucune image n'est jamais arrivée (naturalWidth = 0).
// (Avant, « !img.complete » relançait le flux toutes les 8 s pour rien.)
setInterval(() => {
  const img = document.getElementById('live');
  if (!img) return;
  if (img.naturalWidth === 0) scheduleReload();
}, 8000);

/* ------------------------- Commandes caméra ------------------------- */
const CAM = <?= json_encode($cam, JSON_UNESCAPED_UNICODE | JSON_HEX_TAG | JSON_HEX_APOS | JSON_HEX_QUOT | JSON_HEX_AMP) ?>;

function cmdStatus(msg) {
  const el = document.getElementById('cmdStatus');
  if (el) el.textContent = msg || '';
}

/* ------------------- État du téléphone (app v2.2+) ------------------- */
let phoneOnline = null;
function setPhoneState(online) {
  phoneOnline = online;
  const el = document.getElementById('phoneState');
  if (el) {
    el.classList.toggle('online', online === true);
    el.classList.toggle('offline', online === false);
    el.textContent = online === true
      ? '✅ Téléphone connecté — les commandes sont actives.'
      : '⚠️ App non à jour sur le téléphone : installe l’APK v2.4 (lien sur l’accueil). '
        + 'Les boutons Lampe / Position / Parler sont désactivés tant que l’app n’est pas ouverte.';
  }
  document.querySelectorAll('.needs-phone').forEach(b => b.classList.toggle('off', online === false));
}

function checkPhone() {
  if (!CAM) return;
  fetch('relay.php?action=phone&cam=' + encodeURIComponent(CAM) + '&t=' + Date.now(),
        { cache: 'no-store' })
    .then(r => r.ok ? r.json() : { online: false })
    .then(j => setPhoneState(!!j.online))
    .catch(() => setPhoneState(false));
}
checkPhone();
setInterval(checkPhone, 4000);

function sendCmd(c) {
  if (!CAM) return;
  if (phoneOnline === false) {
    cmdStatus('⚠️ Impossible : l’app du téléphone n’est pas à jour (installe l’APK v2.4).');
    return;
  }
  const url = 'relay.php?action=cmd&cam=' + encodeURIComponent(CAM)
            + '&cmd=' + encodeURIComponent(c) + '&t=' + Date.now();
  fetch(url, { cache: 'no-store' })
    .then(r => { if (!r.ok) throw new Error('HTTP ' + r.status); })
    .catch(() => cmdStatus('⚠️ Commande non reçue — vérifie que l’app est ouverte sur le téléphone.'));
}

/* Pavé directionnel : maintien = déplacement continu, relâchement = stop. */
document.querySelectorAll('.dpad button[data-dir]').forEach(btn => {
  let timer = null;
  const dir = btn.dataset.dir;
  const stop = () => {
    if (!timer) return;
    clearInterval(timer);
    timer = null;
    sendCmd('ptz:0:12:0');
  };
  btn.addEventListener('pointerdown', e => {
    e.preventDefault();
    try { btn.setPointerCapture(e.pointerId); } catch (_) {}
    if (timer) return;
    sendCmd('ptz:0:' + dir + ':0');
    timer = setInterval(() => sendCmd('ptz:0:' + dir + ':0'), 450);
  });
  btn.addEventListener('pointerup', e => { e.preventDefault(); stop(); });
  btn.addEventListener('pointercancel', stop);
  btn.addEventListener('lostpointercapture', stop);
  btn.addEventListener('contextmenu', e => e.preventDefault());
});

const centerBtn = document.getElementById('btnCenter');
if (centerBtn) centerBtn.addEventListener('click', () => {
  sendCmd('ptz:0:10:0');
  cmdStatus('🎯 Recentrage envoyé');
});

/* Lampe (flash) et vision nuit. */
let lampOn = false, irOn = false;
const lampBtn = document.getElementById('btnLamp');
if (lampBtn) lampBtn.addEventListener('click', () => {
  lampOn = !lampOn;
  sendCmd('lamp:' + (lampOn ? 1 : 0));
  lampBtn.classList.toggle('on', lampOn);
  cmdStatus(lampOn ? '💡 Lampe allumée' : '💡 Lampe éteinte');
});

const irBtn = document.getElementById('btnIr');
if (irBtn) irBtn.addEventListener('click', () => {
  irOn = !irOn;
  sendCmd('ir:' + (irOn ? 1 : 0));
  irBtn.classList.toggle('on', irOn);
  cmdStatus(irOn ? '🌙 Vision nuit activée' : '☀️ Vision nuit désactivée');
});

/* --------- Rotation de l'image : 0° / 90° / 180° / 270° (comme l'app) -------
   Si la caméra est fixée à l'envers ou sur le côté, on tourne l'image.
   Réglage mémorisé par caméra dans le navigateur. */
let rotDeg = 0;
try { rotDeg = parseInt(localStorage.getItem('rot_' + CAM) || '0', 10) || 0; } catch (_) { rotDeg = 0; }

function applyRotation() {
  const img = document.getElementById('live');
  if (!img) return;
  const frame = img.parentElement;
  if (!frame) return;
  if (rotDeg % 180 === 0) {
    img.style.transform = rotDeg === 180 ? 'rotate(180deg)' : '';
  } else {
    img.style.width = '100%';
    img.style.height = 'auto';
    const cw = frame.clientWidth || img.clientWidth;
    const ch = img.clientHeight || frame.clientHeight;
    // 90°/270° : on échange largeur et hauteur pour que l'image tienne dans le cadre
    const scale = Math.min(cw / ch, ch / cw) || 1;
    img.style.transform = 'rotate(' + rotDeg + 'deg) scale(' + scale.toFixed(4) + ')';
  }
  const b = document.getElementById('btnRotate');
  if (b) b.textContent = '🔄 Rotation ' + rotDeg + '°';
}

const rotBtn = document.getElementById('btnRotate');
if (rotBtn) rotBtn.addEventListener('click', () => {
  rotDeg = (rotDeg + 90) % 360;
  try { localStorage.setItem('rot_' + CAM, String(rotDeg)); } catch (_) {}
  applyRotation();
  cmdStatus('🔄 Image tournée à ' + rotDeg + '°');
});

// l'image arrive en continu : on réapplique la rotation dès qu'une nouvelle
// taille est connue, et au redimensionnement de la fenêtre.
const liveImg = document.getElementById('live');
if (liveImg) {
  liveImg.addEventListener('load', applyRotation);
  setTimeout(applyRotation, 300);
}
window.addEventListener('resize', applyRotation);

/* ---------------------- Parler (message vocal) ---------------------- */
let talkRec = null, talkTimer = null, talkStart = 0;

function encodeWav(samples, rate) {
  const target = 16000;
  const ratio = rate / target;
  const len = Math.max(1, Math.floor(samples.length / ratio));
  const buf = new ArrayBuffer(44 + len * 2);
  const v = new DataView(buf);
  const ws = (o, s) => { for (let i = 0; i < s.length; i++) v.setUint8(o + i, s.charCodeAt(i)); };
  ws(0, 'RIFF'); v.setUint32(4, 36 + len * 2, true); ws(8, 'WAVE');
  ws(12, 'fmt '); v.setUint32(16, 16, true); v.setUint16(20, 1, true); v.setUint16(22, 1, true);
  v.setUint32(24, target, true); v.setUint32(28, target * 2, true);
  v.setUint16(32, 2, true); v.setUint16(34, 16, true);
  ws(36, 'data'); v.setUint32(40, len * 2, true);
  let o = 44;
  for (let i = 0; i < len; i++) {
    const a = Math.floor(i * ratio);
    const b = Math.min(samples.length, Math.floor((i + 1) * ratio));
    let sum = 0, n = 0;
    for (let j = a; j < b; j++) { sum += samples[j]; n++; }
    let s = n ? sum / n : 0;
    s = Math.max(-1, Math.min(1, s));
    v.setInt16(o, s < 0 ? s * 0x8000 : s * 0x7FFF, true);
    o += 2;
  }
  return new Blob([v], { type: 'audio/wav' });
}

async function startTalk(ev) {
  if (ev) ev.preventDefault();
  if (talkRec) return;
  if (phoneOnline === false) {
    cmdStatus('⚠️ Installe l’APK v2.4 sur le téléphone pour pouvoir parler.');
    return;
  }
  const btn = document.getElementById('btnTalk');
  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
    cmdStatus('Ce navigateur ne permet pas le micro.');
    return;
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({
      audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true }
    });
    const AC = window.AudioContext || window.webkitAudioContext;
    const ctx = new AC();
    const src = ctx.createMediaStreamSource(stream);
    const proc = ctx.createScriptProcessor(4096, 1, 1);
    const mute = ctx.createGain();
    mute.gain.value = 0;
    const chunks = [];
    proc.onaudioprocess = e => {
      if (talkRec) chunks.push(new Float32Array(e.inputBuffer.getChannelData(0)));
    };
    src.connect(proc);
    proc.connect(mute);
    mute.connect(ctx.destination);
    talkRec = { stream, ctx, src, proc, mute, chunks, rate: ctx.sampleRate };
    talkStart = Date.now();
    btn.classList.add('recording');
    btn.textContent = '🔴 Parlez… (relâchez pour envoyer)';
    cmdStatus('🎙️ Enregistrement… parlez maintenant.');
    talkTimer = setTimeout(stopTalk, 12000);
  } catch (err) {
    cmdStatus('Micro refusé : ' + (err && err.name ? err.name : 'erreur'));
  }
}

function stopTalk() {
  if (!talkRec) return;
  const r = talkRec;
  talkRec = null;
  clearTimeout(talkTimer);
  const btn = document.getElementById('btnTalk');
  if (btn) {
    btn.classList.remove('recording');
    btn.textContent = '🎤 Parler';
  }
  try {
    r.proc.disconnect(); r.src.disconnect(); r.mute.disconnect();
    r.stream.getTracks().forEach(t => t.stop());
    r.ctx.close();
  } catch (_) {}

  const total = r.chunks.reduce((n, c) => n + c.length, 0);
  if (total < r.rate * 0.2 || Date.now() - talkStart < 300) {
    cmdStatus('Message trop court — maintiens le bouton en parlant.');
    return;
  }
  const all = new Float32Array(total);
  let off = 0;
  for (const c of r.chunks) { all.set(c, off); off += c.length; }
  const blob = encodeWav(all, r.rate);
  cmdStatus('📤 Envoi du message…');
  fetch('relay.php?action=talk&cam=' + encodeURIComponent(CAM), {
    method: 'POST', headers: { 'Content-Type': 'audio/wav' }, body: blob
  }).then(r2 => {
    if (!r2.ok) throw new Error('HTTP ' + r2.status);
    cmdStatus('✅ Message envoyé — il va sortir par le haut-parleur de la caméra.');
  }).catch(err => cmdStatus('Échec de l’envoi (' + err.message + ')'));
}

const talkBtn = document.getElementById('btnTalk');
if (talkBtn) {
  talkBtn.addEventListener('pointerdown', e => {
    try { talkBtn.setPointerCapture(e.pointerId); } catch (_) {}
    startTalk(e);
  });
  talkBtn.addEventListener('pointerup', e => { e.preventDefault(); stopTalk(); });
  talkBtn.addEventListener('pointercancel', () => stopTalk());
  talkBtn.addEventListener('lostpointercapture', () => stopTalk());
  talkBtn.addEventListener('contextmenu', e => e.preventDefault());
}
</script>
</body>
</html>
