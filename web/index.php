<?php
/**
 * Camera Famille Zakia — portail web
 * - connexion par code envoyé par email (frères autorisés)
 * - liste des caméras du routeur (découverte ONVIF + scan LAN)
 * - statut en ligne / hors ligne
 * - accès aux enregistrements Nextcloud par caméra
 */

require __DIR__ . '/config.php';

// Cookie de session protégé (pas lisible en JS, pas envoyé depuis un autre site)
session_set_cookie_params([
    'lifetime' => 0,
    'path' => '/',
    'httponly' => true,
    'samesite' => 'Lax',
    'secure' => !empty($_SERVER['HTTPS']),
]);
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

/* -------------------------- Découverte ONVIF --------------------------- */
/* Résultat mis en cache 30 s : sinon la page attend ~3 s à chaque chargement. */
function onvif_discover(): array {
    static $cache = null;
    if ($cache !== null && ($cache['t'] ?? 0) > time() - 30) return $cache['ips'];
    $ips = onvif_probe();
    $cache = ['t' => time(), 'ips' => $ips];
    return $ips;
}

function onvif_probe(): array {
    $probe = '<?xml version="1.0" encoding="UTF-8"?>'
        . '<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"'
        . ' xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"'
        . ' xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"'
        . ' xmlns:dn="http://www.onvif.org/ver10/network/wsdl">'
        . '<e:Header><w:MessageID>uuid:zakia-web</w:MessageID>'
        . '<w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>'
        . '<w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>'
        . '</e:Header><e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>';
    $ips = [];
    $sock = @socket_create(AF_INET, SOCK_DGRAM, SOL_UDP);
    if (!$sock) return $ips;
    socket_set_option($sock, SOL_SOCKET, SO_RCVTIMEO, ['sec' => 1, 'usec' => 200000]);
    @socket_sendto($sock, $probe, strlen($probe), 0, '239.255.255.250', 3702);
    $end = microtime(true) + 3;
    while (microtime(true) < $end) {
        $buf = ''; $from = ''; $port = 0;
        if (@socket_recvfrom($sock, $buf, 8192, 0, $from, $port) > 0 && $from) {
            $ips[$from] = true;
        }
    }
    socket_close($sock);
    return array_keys($ips);
}

/* ------------------ Scan LAN : caméras du routeur (.1) ----------------- */
/* Détecte N'IMPORTE QUELLE caméra branchée sur le routeur 192.168.100.1 :
   teste la plage sur les ports caméra en parallèle, puis filtre les
   appareils qui ne sont PAS des caméras (Pi-hole, routeur, NAS...). */
function looks_like_camera(string $ip): bool {
    // RTSP (554) ou ONVIF (8899) ouvert → quasi certain que c'est une caméra
    foreach ([554, 8899] as $p) {
        $fp = @fsockopen($ip, $p, $e, $s, 0.6);
        if ($fp) { fclose($fp); return true; }
    }
    // Sinon on regarde la page HTTP : le HTML d'une caméra contient un mot-clé
    foreach ([80, 8080] as $p) {
        $ch = curl_init("http://$ip:$p/");
        curl_setopt_array($ch, [
            CURLOPT_CONNECTTIMEOUT_MS => 800, CURLOPT_TIMEOUT_MS => 1500,
            CURLOPT_RETURNTRANSFER => true, CURLOPT_FOLLOWLOCATION => true,
        ]);
        $html = (string)curl_exec($ch);
        curl_close($ch);
        if ($html === '') continue;
        $low = strtolower($html);
        // Faux positifs typiques du réseau maison
        if (str_contains($low, 'pi-hole') || str_contains($low, 'openwrt')
            || str_contains($low, 'router') || str_contains($low, 'fritz')
            || str_contains($low, 'synology') || str_contains($low, 'nas')) return false;
        if (preg_match('/camera|caméra|ipcam|onvif|hikvision|dahua|ptz|webcam|surveillance|cctv|\bipc\b/', $low)) return true;
    }
    return false;
}

function lan_scan(string $prefix, array $ports): array {
    $found = [];
    $handles = [];
    $mh = curl_multi_init();
    foreach ($ports as $p) {
        for ($i = 2; $i <= 254; $i++) {
            $ip = $prefix . $i;
            $ch = curl_init("http://" . $ip . ":" . $p . "/");
            curl_setopt_array($ch, [
                CURLOPT_CONNECTTIMEOUT_MS => 400,
                CURLOPT_TIMEOUT_MS => 500,
                CURLOPT_RETURNTRANSFER => true,
                CURLOPT_NOBODY => true,
            ]);
            curl_multi_add_handle($mh, $ch);
            $handles[(int)$ch] = ['ch' => $ch, 'ip' => $ip];
        }
    }
    do {
        curl_multi_exec($mh, $running);
        curl_multi_select($mh, 0.1);
    } while ($running > 0);
    foreach ($handles as $h) {
        // connexion TCP établie = un service écoute sur ce port → probable caméra
        if (curl_getinfo($h['ch'], CURLINFO_CONNECT_TIME) > 0) {
            $found[$h['ip']] = true;
        }
        curl_multi_remove_handle($mh, $h['ch']);
        curl_close($h['ch']);
    }
    curl_multi_close($mh);
    return array_keys($found);
}

/* ------------------------ Statut : caméra en ligne ---------------------- */
function camera_online(string $ip, array $ports): bool {
    foreach ($ports as $p) {
        $fp = @fsockopen($ip, $p, $errno, $errstr, 0.6);
        if ($fp) { fclose($fp); return true; }
    }
    return false;
}

/* ------------------ Enregistrements Nextcloud (WebDAV) ------------------- */
function nextcloud_list(array $nc): array {
    if (empty($nc['pass'])) return [];
    $ch = curl_init($nc['base']);
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_CUSTOMREQUEST => 'PROPFIND',
        CURLOPT_HTTPHEADER => ['Depth: 1', 'Content-Type: application/xml'],
        CURLOPT_USERPWD => $nc['user'] . ':' . $nc['pass'],
        CURLOPT_TIMEOUT => 10,
        CURLOPT_POSTFIELDS => '<?xml version="1.0"?><d:propfind xmlns:d="DAV:"><d:prop><d:displayname/></d:prop></d:propfind>',
    ]);
    $res = curl_exec($ch);
    $code = curl_getinfo($ch, CURLINFO_HTTP_CODE);
    curl_close($ch);
    if ($code !== 207 || !$res) return [];
    $out = [];
    if (preg_match_all('#<[a-zA-Z]+:href>([^<]+)</[a-zA-Z]+:href>#', $res, $m)) {
        foreach ($m[1] as $href) {
            $href = rtrim($href, '/');
            $name = urldecode(basename($href));
            if ($name === 'Camera' || $name === '') continue;
            $out[] = $name;
        }
    }
    return $out;
}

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
        session_regenerate_id(true); // nouvelle session après connexion (anti fixation)
        $_SESSION['auth'] = $s['email'];
        unset($_SESSION['otp']);
    }
    }
}

if ($action === 'logout') {
    if (csrf_ok()) {
        $_SESSION = [];
        if (ini_get('session.use_cookies')) {
            $p = session_get_cookie_params();
            setcookie(session_name(), '', time() - 42000, $p['path'], $p['domain'], $p['secure'], $p['httponly']);
        }
        session_destroy();
    }
    header('Location: index.php'); exit;
}

$authed = !empty($_SESSION['auth']);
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
    $url = preg_replace('#/Camera/$#', '/', $NEXTCLOUD['base']) . rawurlencode($cam) . '/live.jpg';
    $ch = curl_init($url);
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_USERPWD => $NEXTCLOUD['user'] . ':' . $NEXTCLOUD['pass'],
        CURLOPT_TIMEOUT => 8,
    ]);
    $data = curl_exec($ch);
    $code = curl_getinfo($ch, CURLINFO_HTTP_CODE);
    curl_close($ch);
    if ($code === 200 && $data) {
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
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Camera Famille Zakia</title>
<style>
  :root { --blue:#3F51B5; --blue2:#3F74F6; --bg:#F5F6FA; }
  * { box-sizing:border-box; }
  body { margin:0; font-family:system-ui,Segoe UI,Roboto,Arial,sans-serif; background:var(--bg); color:#212121; }
  header { background:linear-gradient(135deg,var(--blue),var(--blue2)); color:#fff; padding:20px 22px; }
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
    <p class="muted">Le code est envoyé à votre adresse email autorisée.</p>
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
    <?php if (strtolower($_SESSION['auth']) === 'hmned76@gmail.com'): ?>
    <p style="margin:10px 0 0"><a href="admin.php">⚙️ Administration (emails autorisés, connexion admin)</a></p>
    <?php endif; ?>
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
    <h2 style="margin-top:0">Enregistrements (Nextcloud)</h2>
    <?php if (!$folders): ?>
      <p class="muted">Aucun dossier de caméra ou Nextcloud non configuré.</p>
    <?php else: ?>
      <?php foreach ($folders as $f): ?>
        <div class="cam">
          <div style="flex:1">
            <b><?= htmlspecialchars($f) ?></b><br>
            <img src="index.php?action=liveimg&cam=<?= rawurlencode($f) ?>&t=<?= time() ?>"
                 style="width:100%;max-width:420px;border-radius:10px;margin-top:6px"
                 alt="aperçu <?= htmlspecialchars($f) ?>">
          </div>
          <?php if ($nc_open): ?>
          <a class="tag" href="<?= htmlspecialchars($nc_open . rawurlencode($f)) ?>" target="_blank">Ouvrir</a>
          <?php endif; ?>
        </div>
      <?php endforeach; ?>
    <?php endif; ?>
  </div>
<?php endif; ?>
</main>
<footer>Camera Famille Zakia — serveur privé</footer>
</body>
</html>
