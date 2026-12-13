<?php
/**
 * Camera Famille Zakia — portail web
 * - connexion par code envoyé par email (frères autorisés)
 * - liste des caméras du routeur (découverte ONVIF + scan LAN)
 * - statut en ligne / hors ligne
 * - accès aux enregistrements Nextcloud par caméra
 */

require __DIR__ . '/config.php';

// Cookie protégé (pas lisible en JS, pas envoyé depuis un autre site).
// Les paramètres sont définis dans config.php : session de 15 minutes.
session_start();

// Jeton CSRF : les formulaires doivent le renvoyer, sinon la requête est rejetée
if (empty($_SESSION['csrf'])) $_SESSION['csrf'] = bin2hex(random_bytes(16));
$csrf = $_SESSION['csrf'];
function csrf_ok(): bool {
    return isset($_POST['csrf'], $_SESSION['csrf']) && hash_equals($_SESSION['csrf'], $_POST['csrf']);
}

/* ----------------------------- SMTP minimal ----------------------------- */
function smtp_send_code(array $smtp, string $to, string $code): bool {
    $host = $smtp['host']; $port = (int)$smtp['port']; $secure = $smtp['secure'];
    $remote = ($secure === 'ssl' ? 'ssl://' : '') . $host . ':' . $port;
    $fp = @stream_socket_client($remote, $errno, $errstr, 15);
    if (!$fp) return false;
    $read = function() use ($fp) { $out=''; while ($line = fgets($fp, 515)) { $out .= $line; if (isset($line[3]) && $line[3] === ' ') break; } return $out; };
    $cmd = function($c) use ($fp, $read) { fwrite($fp, $c . "\r\n"); return $read(); };
    $read(); // banner
    $cmd('EHLO zakia');
    if ($secure === 'tls') {
        $cmd('STARTTLS');
        stream_socket_enable_crypto($fp, true, STREAM_CRYPTO_METHOD_TLS_CLIENT);
        $cmd('EHLO zakia');
    }
    $cmd('AUTH LOGIN');
    $cmd(base64_encode($smtp['user']));
    $r = $cmd(base64_encode($smtp['pass']));
    if (strpos($r, '235') === false) return false;
    $cmd('MAIL FROM:<' . $smtp['from'] . '>');
    $cmd('RCPT TO:<' . $to . '>');
    $cmd('DATA');
    $body = "Votre code d'accès Camera Famille Zakia : $code\r\n\r\nValable 10 minutes.";
    fwrite($fp, "Subject: Code d'acces Camera Famille Zakia\r\nFrom: {$smtp['from_name']} <{$smtp['from']}>\r\nTo: <$to>\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n" . $body . "\r\n.\r\n");
    $r = $read();
    $cmd('QUIT');
    fclose($fp);
    return strpos($r, '250') !== false;
}

require __DIR__ . '/lib_cameras.php';

/* ------------------------------ Actions -------------------------------- */
$error = ''; $info = '';
$action = $_POST['action'] ?? '';

if ($action === 'send_code') {
    if (!csrf_ok()) { $error = "Page expirée, réessayez."; }
    else {
    $email = trim($_POST['email'] ?? '');
    if (!in_array(strtolower($email), array_map('strtolower', $ALLOWED_EMAILS), true)) {
        $error = "Cet email n'est pas autorisé.";
    } else {
        // Anti-abus : un nouveau code possible seulement toutes les 30 secondes
        if (!empty($_SESSION['otp']) && ($_SESSION['otp']['sent_at'] ?? 0) > time() - 30) {
            $error = "Un code vient d'être envoyé. Attendez 30 secondes.";
        } else {
            $code = random_int(100000, 999999);
            $_SESSION['otp'] = ['hash' => password_hash((string)$code, PASSWORD_DEFAULT), 'exp' => time() + $CODE_TTL,
                                'email' => $email, 'tries' => 5, 'sent_at' => time()];
            if (smtp_send_code($SMTP, $email, (string)$code)) {
                $info = "Code envoyé à $email.";
            } else {
                $error = "Envoi email impossible (SMTP non configuré). Configurez config.php.";
            }
        }
    }
    }
}

if ($action === 'verify') {
    if (!csrf_ok()) { $error = "Page expirée, réessayez."; }
    else {
    $code = trim($_POST['code'] ?? '');
    $s = $_SESSION['otp'] ?? null;
    if (!$s || time() > $s['exp']) { $error = "Code expiré. Redemandez un code."; unset($_SESSION['otp']); }
    elseif (($s['tries'] ?? 0) <= 0) { $error = "Trop d'essais. Redemandez un code."; unset($_SESSION['otp']); }
    elseif (!password_verify($code, $s['hash'])) {
        // 5 essais maximum : un code à 6 chiffres ne doit pas être devinable par force brute
        $s['tries']--;
        $_SESSION['otp'] = $s;
        $restant = $s['tries'];
        $error = "Code incorrect." . ($restant <= 2 ? " ($restant essai(s) restant(s))" : "");
    } else {
        zakia_session_marquer($s['email']); // nouvelle session de 15 minutes
        unset($_SESSION['otp']);
    }
    }
}

if ($action === 'logout') {
    if (csrf_ok()) zakia_session_detruire();
    header('Location: index.php'); exit;
}

// Session expirée au bout de 15 minutes : reconnexion par code obligatoire.
$expired = !empty($_GET['expired']);
if (!$expired && !empty($_SESSION['auth']) && !zakia_session_valid()) $expired = true;
$authed = zakia_session_valid();
$restant = $authed ? zakia_session_restant() : 0;
/* Lien vers l'app Fichiers Nextcloud, déduit de l'URL WebDAV de config.php */
$nc_open = '';
if (preg_match('#^(https?://[^/]+)(.*?)/remote\.php#', $NEXTCLOUD['base'], $m)) {
    $nc_open = $m[1] . $m[2] . '/index.php/apps/files/?dir=/Camera/';
}

/* --------------- Aperçu live : dernière image poussée par le téléphone --------------- */
function liveimg(string $cam): void {
    global $NEXTCLOUD;
    // n'accepter que les noms de dossiers réellement présents dans Nextcloud
    $known = nextcloud_list($NEXTCLOUD);
    if (!in_array($cam, $known, true)) {
        header('Content-Type: image/svg+xml');
        echo '<svg xmlns="http://www.w3.org/2000/svg" width="640" height="360"><rect width="100%" height="100%" fill="#0E1420"/><text x="50%" y="50%" fill="#9aa2b8" text-anchor="middle" font-family="Arial" font-size="16">Aperçu indisponible — ouvre l\'app pour l\'activer</text></svg>';
        exit;
    }
    // base se termine déjà par .../Camera/ → ne PAS la raccourcir (sinon 404 !)
    // « apercu.jpg » remplace « live.jpg », resté verrouillé dans Nextcloud (HTTP 423).
    $data = null;
    foreach (['apercu.jpg', 'apercu-accueil.jpg', 'live.jpg'] as $nom) {
        $url = $NEXTCLOUD['base'] . rawurlencode($cam) . '/' . $nom;
        $ch = curl_init($url);
        curl_setopt_array($ch, [
            CURLOPT_RETURNTRANSFER => true,
            CURLOPT_USERPWD => $NEXTCLOUD['user'] . ':' . $NEXTCLOUD['pass'],
            CURLOPT_TIMEOUT => 8,
        ]);
        $out = curl_exec($ch);
        $code = curl_getinfo($ch, CURLINFO_HTTP_CODE);
        curl_close($ch);
        if ($code === 200 && $out) { $data = $out; break; }
    }
    if ($data !== null) {
        header('Content-Type: image/jpeg');
        header('Cache-Control: no-cache');
        echo $data;
    } else {
        header('Content-Type: image/svg+xml');
        echo '<svg xmlns="http://www.w3.org/2000/svg" width="640" height="360"><rect width="100%" height="100%" fill="#0E1420"/><text x="50%" y="50%" fill="#9aa2b8" text-anchor="middle" font-family="Arial" font-size="16">Aperçu indisponible — ouvre l\'app pour l\'activer</text></svg>';
    }
    exit;
}

if ($authed && ($_GET['action'] ?? '') === 'liveimg') {
    liveimg(trim($_GET['cam'] ?? ''));
}

/* ------------------------------- Rendu --------------------------------- */
$cameras = [];
if ($authed) {
    $seen = [];
    // 1) caméras qui répondent à la découverte ONVIF
    foreach (onvif_discover() as $ip) {
        $cameras[] = ['ip' => $ip, 'online' => camera_online($ip, $CAMERA_PORTS), 'tag' => 'ONVIF'];
        $seen[$ip] = true;
    }
    // 2) toutes les caméras reliées au routeur (ports caméra ouverts),
    //    y compris celles qui ne répondent pas au multicast ONVIF
    foreach (lan_scan($LAN_PREFIX, $CAMERA_PORTS) as $ip) {
        if (isset($seen[$ip]) || !looks_like_camera($ip)) continue;
        $seen[$ip] = true;
        $cameras[] = ['ip' => $ip, 'online' => camera_online($ip, $CAMERA_PORTS), 'tag' => 'LAN'];
    }
    $folders = nextcloud_list($NEXTCLOUD);

    // masquer les caméras non fonctionnelles (liste gérée dans admin.php)
    $HIDDEN = $HIDDEN_CAMERAS ?? [];
    $cameras = array_values(array_filter($cameras, function ($c) use ($HIDDEN) {
        return !in_array($c['ip'], $HIDDEN, true);
    }));
    $folders = array_values(array_filter($folders, function ($f) use ($HIDDEN) {
        return !in_array($f, $HIDDEN, true);
    }));
}
?>
<!DOCTYPE html>
<html lang="fr">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>Camera Famille Zakia</title>
<link rel="manifest" href="manifest.json">
<meta name="theme-color" content="#1a237e">
<link rel="icon" type="image/png" sizes="32x32" href="icons/favicon-32.png">
<link rel="apple-touch-icon" href="icons/icon-180.png">
<meta name="mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-capable" content="yes">
<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent">
<meta name="apple-mobile-web-app-title" content="Cameras Zakia">
<style>
  :root { --blue:#3F51B5; --blue2:#3F74F6; --bg:#F5F6FA; }
  * { box-sizing:border-box; }
  body { margin:0; font-family:system-ui,Segoe UI,Roboto,Arial,sans-serif; background:var(--bg); color:#212121; }
  header { background:linear-gradient(135deg,var(--blue),var(--blue2)); color:#fff;
           padding:20px 22px; padding-top:calc(20px + env(safe-area-inset-top, 0px)); }
  header h1 { margin:0; font-size:22px; }
  header p { margin:4px 0 0; opacity:.85; font-size:13px; }
  main { max-width:920px; margin:22px auto; padding:0 16px; }
  .card { background:#fff; border-radius:14px; box-shadow:0 2px 10px rgba(20,30,60,.08); padding:18px; margin-bottom:16px; }
  .row { display:flex; gap:12px; flex-wrap:wrap; }
  .row > * { flex:1 1 200px; }
  input { width:100%; padding:12px; border:1px solid #ccd2e3; border-radius:10px; font-size:15px; }
  button { background:var(--blue); color:#fff; border:0; border-radius:10px; padding:12px 16px; font-size:15px; cursor:pointer; }
  button:hover { background:var(--blue2); }
  .btn-secondary { background:#eceffd; color:var(--blue); }
  .err { background:#ffebee; color:#b71c1c; padding:10px 12px; border-radius:10px; margin-bottom:12px; }
  .ok { background:#e8f5e9; color:#1b5e20; padding:10px 12px; border-radius:10px; margin-bottom:12px; }
  .cam { display:flex; align-items:center; gap:14px; padding:12px; border-bottom:1px solid #eef1f8; }
  .cam:last-child { border-bottom:0; }
  .led { width:14px; height:14px; border-radius:50%; }
  .led.on { background:#43A047; }
  .led.off { background:#E53935; }
  .cam b { font-size:15px; }
  .muted { color:#757575; font-size:12px; }
  .tag { background:#eceffd; color:var(--blue); border-radius:999px; padding:4px 10px; font-size:12px; }
  footer { text-align:center; color:#9aa2b8; font-size:12px; padding:18px; }
</style>
</head>
<body>
<header>
  <h1>Camera Famille Zakia</h1>
  <p>Surveillance familiale — portail sécurisé</p>
</header>
<main>
<?php if (!$authed): ?>
  <div class="card">
    <h2 style="margin-top:0">Connexion par code</h2>
    <?php if ($expired): ?><div class="err">⏱️ Session terminée (15 minutes). Entrez un nouveau code pour continuer.</div><?php endif; ?>
    <p class="muted">Le code est envoyé à votre adresse email autorisée. Une session reste ouverte <b>15 minutes</b>, puis le code est redemandé.</p>
    <?php if ($error): ?><div class="err"><?= htmlspecialchars($error) ?></div><?php endif; ?>
    <?php if ($info): ?><div class="ok"><?= htmlspecialchars($info) ?></div><?php endif; ?>
    <form method="post" style="margin-bottom:12px">
      <input type="hidden" name="action" value="send_code">
      <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
      <div class="row">
        <input type="email" name="email" placeholder="Votre email" required>
        <button type="submit" style="flex:0 0 auto">Envoyer le code</button>
      </div>
    </form>
    <form method="post">
      <input type="hidden" name="action" value="verify">
      <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
      <div class="row">
        <input type="text" name="code" placeholder="Code reçu par email" required>
        <button type="submit" style="flex:0 0 auto">Se connecter</button>
      </div>
    </form>
  </div>
<?php else: ?>
  <div class="card">
    <div style="display:flex;justify-content:space-between;align-items:center">
      <b>Connecté : <?= htmlspecialchars($_SESSION['auth']) ?></b>
      <form method="post"><input type="hidden" name="action" value="logout"><input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>"><button class="btn-secondary">Déconnexion</button></form>
    </div>
    <p class="muted" id="sessionTimer" data-restant="<?= (int)$restant ?>" style="margin:10px 0 0">
      ⏱️ Session ouverte encore <?= (int)ceil($restant / 60) ?> min — le code sera redemandé ensuite.
    </p>
    <?php if (strtolower($_SESSION['auth']) === 'hmned76@gmail.com'): ?>
    <p style="margin:10px 0 0"><a href="admin.php">⚙️ Administration (emails autorisés, connexion admin)</a></p>
    <?php endif; ?>
  </div>

  <div class="card">
    <b>📲 Application Android (version 3.2 — assistant d’ajout de caméra comme YSxLite, 2 caméras stables, sauvegarde Nextcloud réparée)</b>
    <p class="muted" style="margin:8px 0">Nécessaire pour le direct sur ce site. Code de l'app : <b>zakia2026</b></p>
    <a class="tag" href="apk/camera-zakia-v3.2.apk">⬇ Télécharger l'APK v3.2 (lampe, position, micro, sauvegarde)</a>
    <p class="muted" style="margin:8px 0;font-size:13px">Lampe : appui simple. Vision nuit (IR) : appui long sur le bouton lampe.</p>
    <p class="muted" style="margin:8px 0;font-size:13px">➕ Ajout de caméra : bouton « + Ajouter » → assistant Wi-Fi (Wi-Fi caméra → détection → Wi-Fi maison → nom).</p>
    <p class="muted" style="margin:8px 0;font-size:13px">📱 Un 2e téléphone (frère) peut installer l'APK : dans Réglages, désactive « passerelle principale » pour ne pas perturber le direct de la maison.</p>
  </div>

  <div class="card" id="pwaCard" style="display:none">
    <b>📱 Installer sur iPhone / Android (sans APK)</b>
    <p class="muted" style="margin:8px 0">
      Le portail s'installe comme une application : icône sur l'écran d'accueil,
      ouverture en plein écran, direct et commandes identiques.
    </p>
    <div id="pwaIos" style="display:none">
      <p class="muted" style="margin:6px 0;line-height:1.6">
        1. Ouvre cette page dans <b>Safari</b> (obligatoire sur iPhone).<br>
        2. Touche le bouton <b>Partager</b> (carré avec une flèche vers le haut).<br>
        3. Choisis <b>« Sur l'écran d'accueil »</b>, puis <b>Ajouter</b>.
      </p>
    </div>
    <div id="pwaAndroid" style="display:none">
      <button id="btnInstall" type="button">📲 Installer l'application</button>
      <p class="muted" id="pwaHint" style="margin:8px 0 0">
        Ou menu ⋮ du navigateur → « Installer l'application » / « Ajouter à l'écran d'accueil ».
      </p>
    </div>
    <div id="pwaOther" style="display:none">
      <p class="muted" style="margin:6px 0">
        Ouvre ce site sur ton téléphone, puis utilise « Ajouter à l'écran d'accueil ».
      </p>
    </div>
  </div>

  <div class="card">
    <h2 style="margin-top:0">Caméras sur le routeur</h2>
    <?php if (!$cameras): ?>
      <p class="muted">Aucune caméra ONVIF détectée pour l'instant. (Les caméras P2P n'apparaissent ici que si elles exposent ONVIF.)</p>
    <?php else: ?>
      <?php foreach ($cameras as $c): ?>
        <div class="cam">
          <div class="led <?= $c['online'] ? 'on' : 'off' ?>"></div>
          <div style="flex:1">
            <b>Caméra <?= htmlspecialchars($c['ip']) ?></b><br>
            <span class="muted"><?= $c['online'] ? 'En ligne' : 'Hors ligne' ?></span>
          </div>
          <span class="tag"><?= htmlspecialchars($c['tag']) ?></span>
        </div>
      <?php endforeach; ?>
    <?php endif; ?>
  </div>

  <div class="card">
    <h2 style="margin-top:0">Caméras — aperçu live</h2>
    <?php if (!$folders): ?>
      <p class="muted">Aucun dossier de caméra ou Nextcloud non configuré.</p>
    <?php else: ?>
      <?php foreach ($folders as $f): ?>
        <div class="cam">
          <div style="flex:1">
            <div style="display:flex;align-items:center;gap:8px;margin-bottom:6px;flex-wrap:wrap">
              <span class="led on" style="width:10px;height:10px"></span>
              <b><?= htmlspecialchars($f) ?></b>
              <a class="tag" href="live.php?cam=<?= rawurlencode($f) ?>">▶ Voir en direct</a>
            </div>
            <a href="live.php?cam=<?= rawurlencode($f) ?>">
              <img class="live-thumb" data-cam="<?= htmlspecialchars($f) ?>"
                   src="relay.php?action=still&cam=<?= rawurlencode($f) ?>&t=<?= time() ?>"
                   style="width:100%;max-width:520px;border-radius:10px;margin-top:2px;background:#0E1420"
                   alt="aperçu <?= htmlspecialchars($f) ?>">
            </a>
          </div>
          <?php if ($nc_open): ?>
          <a class="tag" href="<?= htmlspecialchars($nc_open . rawurlencode($f)) ?>" target="_blank">Dossier</a>
          <?php endif; ?>
        </div>
      <?php endforeach; ?>
    <?php endif; ?>
  </div>
<?php endif; ?>
</main>
<footer>Camera Famille Zakia — serveur privé</footer>
<script>
// Aperçus "live" : le téléphone envoie les images en continu au serveur.
// On recharge l'image toutes les 1,5 s pour un rendu quasi temps réel.
setInterval(function () {
  document.querySelectorAll('img.live-thumb').forEach(function (img) {
    var base = img.getAttribute('src').split('&t=')[0];
    img.src = base + '&t=' + Date.now();
  });
}, 1500);

/* ---- PWA : installer le portail comme une application (iPhone / Android) ---- */
(function () {
  var card = document.getElementById('pwaCard');
  if (!card) return; // page de connexion : rien à installer
  var standalone = (window.matchMedia && window.matchMedia('(display-mode: standalone)').matches)
                   || window.navigator.standalone === true;
  if (standalone) return; // déjà installée : on masque l'aide
  card.style.display = '';
  var ua = navigator.userAgent || '';
  var isIos = /iphone|ipad|ipod/i.test(ua)
              || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  var isAndroid = /android/i.test(ua);
  var which = document.getElementById(isIos ? 'pwaIos' : (isAndroid ? 'pwaAndroid' : 'pwaOther'));
  if (which) which.style.display = '';
})();

var pwaPrompt = null;
window.addEventListener('beforeinstallprompt', function (e) {
  e.preventDefault();
  pwaPrompt = e;
  var b = document.getElementById('btnInstall');
  if (b) b.style.display = '';
});
window.addEventListener('appinstalled', function () {
  var card = document.getElementById('pwaCard');
  if (card) card.style.display = 'none';
});
var btnInstall = document.getElementById('btnInstall');
if (btnInstall) btnInstall.addEventListener('click', function () {
  if (!pwaPrompt) {
    var h = document.getElementById('pwaHint');
    if (h) h.textContent = 'Utilise le menu ⋮ du navigateur → « Installer l’application ».';
    return;
  }
  pwaPrompt.prompt();
  pwaPrompt.userChoice.finally(function () { pwaPrompt = null; });
});

if ('serviceWorker' in navigator &&
    (location.protocol === 'https:' || location.hostname === 'localhost' || location.hostname === '127.0.0.1')) {
  navigator.serviceWorker.register('sw.js').catch(function () {});
}

/* Compte à rebours de session : à 0, on redemande le code à toute la famille. */
var st = document.getElementById('sessionTimer');
if (st) {
  var left = parseInt(st.getAttribute('data-restant') || '0', 10);
  setInterval(function () {
    left--;
    if (left <= 0) { location.href = 'index.php?expired=1'; return; }
    var m = Math.floor(left / 60), s = left % 60;
    st.textContent = '⏱️ Session ouverte encore ' + m + ' min ' + (s < 10 ? '0' : '') + s + ' s';
  }, 1000);
}
</script>
</body>
</html>
