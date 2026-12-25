<?php
/**
 * Camera Famille Zakia — VUE EN DIRECT
 * Affiche le flux MJPEG relayé par le téléphone (relay.php?action=stream).
 */
require __DIR__ . '/config.php';
require __DIR__ . '/lib_cameras.php';

session_start();

// Session limitée à 15 minutes : au-delà, retour à la demande de code.
if (!zakia_session_valid()) {
    header('Location: index.php?expired=1');
    exit;
}
$restant = zakia_session_restant();

// caméras = dossiers Nextcloud (cuisine, salle TV...)
$cams = nextcloud_list($NEXTCLOUD);
$hidden = $HIDDEN_CAMERAS ?? [];
$cams = array_values(array_filter($cams, fn($c) => !in_array($c, $hidden, true)));

$cam = trim((string)($_GET['cam'] ?? ''));
if ($cam === '' || !in_array($cam, $cams, true)) {
    $cam = $cams[0] ?? '';
}

// Mode d'affichage :
//   still  = mode économe (images successives, très fiable en 4G/5G) → défaut
//   stream = flux MJPEG continu (mieux en Wi-Fi, plus fragile en mobile)
$mode = (($_GET['mode'] ?? '') === 'stream') ? 'stream' : 'still';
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
<p class="muted" id="sessionTimer" data-restant="<?= (int)$restant ?>" style="text-align:right;margin:0 0 10px">
  ⏱️ Session ouverte encore <?= (int)ceil($restant / 60) ?> min
</p>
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
         src="<?= $mode === 'stream' ? 'relay.php?action=stream' : 'relay.php?action=still' ?>&cam=<?= rawurlencode($cam) ?>&t=<?= time() ?>"
         alt="Direct <?= htmlspecialchars($cam) ?>"
         style="transform: scaleX(-1)<?= $mode === 'stream' ? '' : ''; ?>"
         <?= $mode === 'stream' ? 'onerror="scheduleReload()"' : '' ?>>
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
      <button id="btnListen" class="needs-phone">🔊 Écouter le son de la caméra</button>
      <button id="btnRotate">🔄 Rotation 0°</button>
      <button id="btnMode" title="Choisir le mode d'affichage">
        <?= $mode === 'stream' ? '⚡ Mode économe (4G/5G)' : '🎞️ Flux continu (Wi-Fi)' ?>
      </button>
    </div>
  </div>
  <p class="muted" id="phoneState">Vérification du téléphone…</p>
  <p class="muted" id="audioStatus" role="status">Le son est coupé jusqu’à ce que tu appuies sur « Écouter ».</p>
  <p class="muted" id="cmdStatus"></p>

  <p class="muted" style="margin-top:2px" id="hint">
    Le direct vient du téléphone qui surveille la maison. Le <b>mode économe</b>
    (par défaut) est le plus fiable en 4G/5G : chaque image est rechargée
    indépendamment et la page réessaie toute seule en cas de coupure.
    En Wi-Fi, « Flux continu » donne une image un peu plus fluide.
    « Parler » : maintiens le bouton en parlant, relâche pour envoyer (12 s max).
  </p>
<?php endif; ?>
</main>
<footer>Camera Famille Zakia — serveur privé</footer>
<script>
/* Session de 15 minutes : à expiration, on coupe le direct et on redemande le code. */
(function () {
  const st = document.getElementById('sessionTimer');
  if (!st) return;
  let left = parseInt(st.getAttribute('data-restant') || '0', 10);
  setInterval(() => {
    left--;
    if (left <= 0) { location.href = 'index.php?expired=1'; return; }
    const m = Math.floor(left / 60), s = left % 60;
    st.textContent = '⏱️ Session ouverte encore ' + m + ' min ' + (s < 10 ? '0' : '') + s + ' s';
  }, 1000);
})();

const MODE = <?= json_encode($mode) ?>;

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

if (MODE === 'stream') {
  // Le flux MJPEG ne déclenche pas onerror quand il se coupe.
  // On ne recharge QUE si aucune image n'est jamais arrivée (naturalWidth = 0).
  setInterval(() => {
    const img = document.getElementById('live');
    if (!img) return;
    if (img.naturalWidth === 0) scheduleReload();
  }, 8000);
}

/* --------- Mode économe : images successives (fiable en 4G/5G) ---------
   Chaque image est une requête indépendante : une coupure réseau ne fige
   pas la page, elle réessaie toute seule. La cadence s'adapte au débit. */
function startStillMode() {
  const img = document.getElementById('live');
  if (!img || !CAM) return;
  // Signaler IMMÉDIATEMENT au téléphone qu'une personne regarde : sans ce
  // « watch », le relais considère que personne ne regarde et n'envoie rien.
  const watch = () => fetch('relay.php?action=watch&cam=' + encodeURIComponent(CAM),
                            { cache: 'no-store' }).catch(() => {});
  watch();
  setInterval(watch, 5000);
  const base = 'relay.php?action=still&cam=' + encodeURIComponent(CAM);
  const conn = navigator.connection || navigator.mozConnection || navigator.webkitConnection || {};
  const slowNet = conn.saveData === true || /(^|-)2g$|(^|-)3g$/.test(String(conn.effectiveType || ''));
  let delay = slowNet ? 1200 : 650;
  let failures = 0, busy = false, lastUrl = '', stopped = false;
  const hintEl = document.getElementById('hint');
  const defaultHint = hintEl ? hintEl.textContent : '';

  function setHint(txt) {
    if (hintEl) hintEl.textContent = txt;
  }

  async function tick() {
    if (stopped) return;
    if (document.hidden) { setTimeout(tick, 1000); return; }
    if (busy) return;
    busy = true;
    const t0 = performance.now();
    const ctrl = new AbortController();
    const to = setTimeout(() => ctrl.abort(), 8000);
    try {
      const r = await fetch(base + '&t=' + Date.now(), { cache: 'no-store', signal: ctrl.signal });
      clearTimeout(to);
      if (!r.ok) throw new Error('HTTP ' + r.status);
      const ageSec = parseInt(r.headers.get('X-Zakia-Age') || '0', 10);
      const blob = await r.blob();
      if (!blob || blob.size < 200) throw new Error('image vide');
      const url = URL.createObjectURL(blob);
      const old = lastUrl;
      img.onload = () => { if (old) URL.revokeObjectURL(old); };
      img.src = url;
      lastUrl = url;
      if (r.headers.get('X-Zakia-Stale') === '1') {
        const min = Math.round(ageSec / 60);
        setHint('⚠️ Image ancienne (' + (min >= 1 ? min + ' min' : ageSec + ' s')
          + ') : cette caméra n’envoie plus de flux. Vérifie son Wi-Fi/Internet ou redémarre-la.');
      } else if (failures > 0) setHint(defaultHint);
      failures = 0;
      const ms = performance.now() - t0;
      // Adaptation : réseau lent → cadence plus douce, réseau rapide → plus fluide.
      if (ms > 1500 || slowNet) delay = 1200;
      else if (ms > 700) delay = 850;
      else delay = 520;
    } catch (e) {
      clearTimeout(to);
      failures++;
      delay = Math.min(4000, 700 * failures);
      setHint('Réseau instable — reconnexion automatique (' + failures + ')…');
    } finally {
      busy = false;
      if (!stopped) setTimeout(tick, delay);
    }
  }

  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) { failures = 0; delay = slowNet ? 1200 : 650; }
  });
  tick();
}

const modeBtn = document.getElementById('btnMode');
if (modeBtn) modeBtn.addEventListener('click', () => {
  const next = MODE === 'stream' ? 'still' : 'stream';
  location.href = 'live.php?cam=' + encodeURIComponent(CAM) + '&mode=' + next;
});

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
      : '⚠️ App non à jour sur le téléphone : installe l’APK v6.12.7 (lien sur l’accueil). '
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
    cmdStatus('⚠️ Impossible : l’app du téléphone n’est pas à jour (installe l’APK v6.12.7).');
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
  // Plusieurs variantes : les firmware PTZD ne répondent pas tous à la même.
  sendCmd('ptz:0:10:10');
  setTimeout(() => sendCmd('ptz:0:10:0'), 200);
  setTimeout(() => sendCmd('ptz:0:0:0'), 450);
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
    img.style.transform = rotDeg === 180 ? 'scaleX(-1) rotate(180deg)' : 'scaleX(-1)';
  } else {
    img.style.width = '100%';
    img.style.height = 'auto';
    const cw = frame.clientWidth || img.clientWidth;
    const ch = img.clientHeight || frame.clientHeight;
    // 90°/270° : on échange largeur et hauteur pour que l'image tienne dans le cadre
    const scale = Math.min(cw / ch, ch / cw) || 1;
    img.style.transform = 'scaleX(-1) rotate(' + rotDeg + 'deg) scale(' + scale.toFixed(4) + ')';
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

/* ---------------------- Écoute caméra (G.711 A-law → navigateur) -------- */
let camAudioCtx = null, camAudioTimer = null, camAudioCursor = 0;
let camAudioNextTime = 0, camAudioBusy = false, camAudioLastAt = 0, camAudioLatest = true;
const listenBtn = document.getElementById('btnListen');
const audioStatus = document.getElementById('audioStatus');

function decodeAlawByte(value) {
  let a = value ^ 0x55;
  let sample = (a & 0x0f) << 4;
  const segment = (a & 0x70) >> 4;
  if (segment === 0) sample += 8;
  else sample += 0x108;
  sample <<= segment;
  return ((a & 0x80) ? sample : -sample) / 32768;
}

function playCameraAudio(base64) {
  const raw = atob(base64);
  if (!raw.length || !camAudioCtx) return;
  const pcm = camAudioCtx.createBuffer(1, raw.length, 8000);
  const samples = pcm.getChannelData(0);
  for (let i = 0; i < raw.length; i++) samples[i] = decodeAlawByte(raw.charCodeAt(i));
  const source = camAudioCtx.createBufferSource();
  source.buffer = pcm;
  source.connect(camAudioCtx.destination);
  const now = camAudioCtx.currentTime;
  if (camAudioNextTime < now) camAudioNextTime = now + 0.035;
  source.start(camAudioNextTime);
  camAudioNextTime += pcm.duration;
}

async function pollCameraAudio() {
  if (!camAudioCtx || camAudioBusy) return;
  if (document.hidden) { camAudioTimer = setTimeout(pollCameraAudio, 300); return; }
  camAudioBusy = true;
  try {
    const url = 'relay.php?action=audio&cam=' + encodeURIComponent(CAM)
      + '&after=' + camAudioCursor + (camAudioLatest ? '&latest=1' : '')
      + '&t=' + Date.now();
    const response = await fetch(url, { cache: 'no-store' });
    if (!response.ok) throw new Error('HTTP ' + response.status);
    const result = await response.json();
    camAudioLatest = false;
    for (const item of (result.items || [])) {
      if (item.seq > camAudioCursor) camAudioCursor = item.seq;
      playCameraAudio(item.data);
      camAudioLastAt = Date.now();
    }
    if (audioStatus && Date.now() - camAudioLastAt > 2500)
      audioStatus.textContent = 'En attente du son : vérifie que l’app passerelle est ouverte sur cette caméra.';
    else if (audioStatus && camAudioLastAt)
      audioStatus.textContent = '🔊 Son reçu en direct.';
  } catch (err) {
    if (audioStatus) audioStatus.textContent = 'Écoute interrompue (' + err.message + '). Réessaie.';
    stopCameraAudio();
  } finally {
    camAudioBusy = false;
    if (camAudioCtx) camAudioTimer = setTimeout(pollCameraAudio, 100);
  }
}

async function toggleCameraAudio() {
  if (camAudioCtx) { stopCameraAudio(); return; }
  const AC = window.AudioContext || window.webkitAudioContext;
  if (!AC) { if (audioStatus) audioStatus.textContent = 'Ce navigateur ne prend pas en charge l’audio.'; return; }
  try {
    camAudioCtx = new AC();
    await camAudioCtx.resume();
    camAudioCursor = 0;
    camAudioNextTime = camAudioCtx.currentTime;
    camAudioLastAt = 0;
    camAudioLatest = true;
    if (listenBtn) listenBtn.textContent = '⏹ Arrêter le son';
    if (audioStatus) audioStatus.textContent = 'Connexion au son de la caméra…';
    pollCameraAudio();
  } catch (err) {
    if (audioStatus) audioStatus.textContent = 'Impossible de démarrer le son : ' + err.message;
    stopCameraAudio();
  }
}

function stopCameraAudio() {
  const wasListening = !!camAudioCtx;
  if (camAudioTimer) clearTimeout(camAudioTimer);
  camAudioTimer = null;
  camAudioBusy = false;
  if (camAudioCtx) { try { camAudioCtx.close(); } catch (_) {} }
  camAudioCtx = null;
  if (wasListening && CAM) {
    fetch('relay.php?action=audio_stop&cam=' + encodeURIComponent(CAM),
          { cache: 'no-store', keepalive: true }).catch(() => {});
  }
  if (listenBtn) listenBtn.textContent = '🔊 Écouter le son de la caméra';
  if (audioStatus) audioStatus.textContent = 'Le son est coupé.';
}
if (listenBtn) listenBtn.addEventListener('click', toggleCameraAudio);
window.addEventListener('beforeunload', stopCameraAudio);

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
    cmdStatus('⚠️ Installe l’APK v6.12.7 sur le téléphone pour pouvoir parler.');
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

// Démarrage du mode économe (après le chargement de l'image et des réglages).
if (MODE === 'still') startStillMode();
</script>
</body>
</html>
