<?php
/**
 * Camera Famille Zakia — portail web
 * - connexion par code envoyé par email (frères autorisés)
 * - liste des caméras du routeur (découverte ONVIF + scan LAN)
 * - statut en ligne / hors ligne
 * - accès aux enregistrements Nextcloud par caméra
 */

require __DIR__ . '/config.php';
session_start();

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
function onvif_discover(): array {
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
    $email = trim($_POST['email'] ?? '');
    if (!in_array(strtolower($email), array_map('strtolower', $ALLOWED_EMAILS), true)) {
        $error = "Cet email n'est pas autorisé.";
    } else {
        $code = random_int(100000, 999999);
        $_SESSION['otp'] = ['hash' => password_hash((string)$code, PASSWORD_DEFAULT), 'exp' => time() + $CODE_TTL, 'email' => $email];
        if (smtp_send_code($SMTP, $email, (string)$code)) {
            $info = "Code envoyé à $email.";
        } else {
            $error = "Envoi email impossible (SMTP non configuré). Configurez config.php.";
        }
    }
}

if ($action === 'verify') {
    $code = trim($_POST['code'] ?? '');
    $s = $_SESSION['otp'] ?? null;
    if (!$s || time() > $s['exp']) $error = "Code expiré. Redemandez un code.";
    elseif (!password_verify($code, $s['hash'])) $error = "Code incorrect.";
    else { $_SESSION['auth'] = $s['email']; unset($_SESSION['otp']); }
}

if ($action === 'logout') { session_destroy(); header('Location: index.php'); exit; }

$authed = !empty($_SESSION['auth']);

/* ------------------------------- Rendu --------------------------------- */
$cameras = [];
if ($authed) {
    $ips = onvif_discover();
    foreach ($ips as $ip) {
        $cameras[] = ['ip' => $ip, 'online' => camera_online($ip, $CAMERA_PORTS)];
    }
    $folders = nextcloud_list($NEXTCLOUD);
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
      <div class="row">
        <input type="email" name="email" placeholder="Votre email" required>
        <button type="submit" style="flex:0 0 auto">Envoyer le code</button>
      </div>
    </form>
    <form method="post">
      <input type="hidden" name="action" value="verify">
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
      <form method="post"><input type="hidden" name="action" value="logout"><button class="btn-secondary">Déconnexion</button></form>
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
          <span class="tag">ONVIF</span>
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
          <div style="flex:1"><b><?= htmlspecialchars($f) ?></b></div>
          <a class="tag" href="http://192.168.100.199/nextcloud/index.php/apps/files/?dir=/Camera/<?= rawurlencode($f) ?>" target="_blank">Ouvrir</a>
        </div>
      <?php endforeach; ?>
    <?php endif; ?>
  </div>
<?php endif; ?>
</main>
<footer>Camera Famille Zakia — serveur privé</footer>
</body>
</html>
