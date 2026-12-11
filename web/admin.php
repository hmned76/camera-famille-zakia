<?php
/**
 * Camera Famille Zakia — PANNEAU D'ADMINISTRATION
 * - accès réservé à l'ADMIN (hmned76@gmail.com) : connexion par code email
 * - ajouter / supprimer les emails autorisés (les frères)
 * - la liste est écrite dans config.local.php (hors GitHub)
 */
require __DIR__ . '/config.php';
require __DIR__ . '/lib_cameras.php';

session_start();

$ADMIN_EMAILS = ['hmned76@gmail.com']; // l'administrateur — uniquement toi

// Session de 15 minutes : le code admin est redemandé après expiration.
$zakiaAuth = zakia_session_valid();
if (!$zakiaAuth) unset($_SESSION['admin_auth']);

// SI tu es déjà connecté sur la page des caméras en tant qu'administrateur,
// l'accès admin est AUTOMATIQUE (pas de deuxième code à demander)
if ($zakiaAuth && in_array(strtolower($_SESSION['auth']), $ADMIN_EMAILS, true)) {
    $_SESSION['admin_auth'] = true;
}

function smtp_send_code(array $smtp, string $to, string $code): bool {
    $host = $smtp['host']; $port = (int)$smtp['port']; $secure = $smtp['secure'];
    $remote = ($secure === 'ssl' ? 'ssl://' : '') . $host . ':' . $port;
    $fp = @stream_socket_client($remote, $errno, $errstr, 15);
    if (!$fp) return false;
    $read = function() use ($fp) { $out=''; while ($line = fgets($fp, 515)) { $out .= $line; if (isset($line[3]) && $line[3] === ' ') break; } return $out; };
    $cmd = function($c) use ($fp, $read) { fwrite($fp, $c . "\r\n"); return $read(); };
    $read();
    $cmd('EHLO zakia');
    if ($secure === 'tls') {
        $cmd('STARTTLS');
        stream_socket_enable_crypto($fp, true, STREAM_CRYPTO_METHOD_TLS_CLIENT);
        $cmd('EHLO zakia');
    }
    $cmd('AUTH LOGIN');
    $cmd(base64_encode($smtp['user']));
    $r = $cmd(base64_encode($smtp['pass']));
    if (strpos($r, '235') === false) { fclose($fp); return false; }
    $cmd('MAIL FROM:<' . $smtp['from'] . '>');
    $cmd('RCPT TO:<' . $to . '>');
    $cmd('DATA');
    $body = "Votre code ADMIN Camera Famille Zakia : $code\r\n\r\nValable 10 minutes.\r\n";
    fwrite($fp, "Subject: =?UTF-8?B?" . base64_encode("Code ADMIN - Camera Famille Zakia") . "?=\r\nFrom: {$smtp['from_name']} <{$smtp['from']}>\r\nTo: <$to>\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n" . $body . "\r\n.\r\n");
    $r = $read();
    $cmd('QUIT');
    fclose($fp);
    return strpos($r, '250') !== false;
}

if (empty($_SESSION['csrf'])) $_SESSION['csrf'] = bin2hex(random_bytes(16));
$csrf = $_SESSION['csrf'];
function csrf_ok(): bool {
    return isset($_POST['csrf'], $_SESSION['csrf']) && hash_equals($_SESSION['csrf'], $_POST['csrf']);
}

$error = ''; $info = '';
$action = $_POST['action'] ?? '';

// ---- connexion admin : uniquement l'email de l'administrateur ----
if ($action === 'send_code') {
    if (!csrf_ok()) { $error = "Page expirée — rechargez la page et réessayez."; }
    else {
        $email = trim($_POST['email'] ?? '');
        if (!in_array(strtolower($email), $ADMIN_EMAILS, true)) {
            $error = "⛔ Accès réservé à l'administrateur ($ADMIN_EMAILS[0]).";
        } elseif (!empty($_SESSION['admin_otp']) && ($_SESSION['admin_otp']['sent_at'] ?? 0) > time() - 30) {
            $error = "Un code vient d'être envoyé. Attendez 30 secondes.";
        } else {
            $code = random_int(100000, 999999);
            $_SESSION['admin_otp'] = ['hash' => password_hash((string)$code, PASSWORD_DEFAULT),
                                      'exp' => time() + 600, 'sent_at' => time(), 'tries' => 5];
            if (smtp_send_code($SMTP, $email, (string)$code)) {
                $info = "Code envoyé à $email.";
            } else {
                $error = "Envoi email impossible (vérifiez le mot de passe d'application).";
            }
        }
    }
}

if ($action === 'verify') {
    if (!csrf_ok()) { $error = "Page expirée, réessayez."; }
    else {
        $code = trim($_POST['code'] ?? '');
        $s = $_SESSION['admin_otp'] ?? null;
        if (!$s || time() > $s['exp']) { $error = "Code expiré. Redemandez-en un."; unset($_SESSION['admin_otp']); }
        elseif (($s['tries'] ?? 0) <= 0) { $error = "Trop d'essais. Redemandez-en un."; unset($_SESSION['admin_otp']); }
        elseif (!password_verify($code, $s['hash'])) {
            $s['tries']--; $_SESSION['admin_otp'] = $s;
            $error = "Code incorrect.";
        } else {
            zakia_session_marquer($ADMIN_EMAILS[0]); // session de 15 minutes
            $zakiaAuth = true;
            $_SESSION['admin_auth'] = true;
            unset($_SESSION['admin_otp']);
        }
    }
}

if ($action === 'logout') {
    if (csrf_ok()) zakia_session_detruire();
    header('Location: admin.php'); exit;
}

// ---- gestion des emails (après connexion admin) ----
$emailsFile = __DIR__ . '/config.local.php';
function readEmails(): array {
    global $emailsFile;
    $src = file_get_contents($emailsFile);
    if (preg_match('/EMAILS DEBUT ---(.*?)EMAILS FIN ---/s', $src, $m)) {
        preg_match_all("/'([^']+)'/", $m[1], $e);
        return $e[1];
    }
    return [];
}
function writeEmails(array $list): bool {
    global $emailsFile;
    $src = file_get_contents($emailsFile);
    $block = "\$ALLOWED_EMAILS = [\n";
    foreach ($list as $e) $block .= "    '" . str_replace("'", '', $e) . "',\n";
    $block .= "];";
    $new = preg_replace('/(\$ALLOWED_EMAILS = \[.*?\];)/s', $block, $src, 1);
    return $new !== null && file_put_contents($emailsFile, $new) !== false;
}
function readHidden(): array {
    global $emailsFile;
    $src = file_get_contents($emailsFile);
    if (preg_match('/CAMERAS DEBUT ---(.*?)CAMERAS FIN ---/s', $src, $m)) {
        preg_match_all("/'([^']+)'/", $m[1], $e);
        return $e[1];
    }
    return [];
}
function writeHidden(array $list): bool {
    global $emailsFile;
    $src = file_get_contents($emailsFile);
    $block = "\$HIDDEN_CAMERAS = [\n";
    foreach ($list as $e) $block .= "    '" . str_replace("'", '', $e) . "',\n";
    $block .= "];";
    $new = preg_replace('/(\$HIDDEN_CAMERAS = \[.*?\];)/s', $block, $src, 1);
    return $new !== null && file_put_contents($emailsFile, $new) !== false;
}

if ($zakiaAuth && !empty($_SESSION['admin_auth'])) {
    if ($action === 'add' && csrf_ok()) {
        $new = strtolower(trim($_POST['email'] ?? ''));
        if (!filter_var($new, FILTER_VALIDATE_EMAIL)) $error = "Email invalide.";
        elseif (in_array($new, readEmails(), true)) $error = "Cet email est déjà dans la liste.";
        else {
            $list = readEmails(); $list[] = $new;
            if (writeEmails($list)) $info = "✅ Email ajouté : $new";
            else $error = "Écriture impossible (permissions du fichier).";
        }
    }
    if ($action === 'remove' && csrf_ok()) {
        $del = strtolower(trim($_POST['email'] ?? ''));
        $list = readEmails();
        $list = array_values(array_filter($list, fn($e) => strtolower($e) !== $del));
        if (in_array($del, $ADMIN_EMAILS, true)) $error = "⛔ Impossible de retirer l'administrateur.";
        elseif (writeEmails($list)) $info = "🗑 Email retiré : $del";
        else $error = "Écriture impossible.";
    }
    if ($action === 'hide_cam' && csrf_ok()) {
        $cam = trim($_POST['cam'] ?? '');
        $hidden = readHidden();
        if ($cam !== '' && !in_array($cam, $hidden, true)) {
            $hidden[] = $cam;
            if (writeHidden($hidden)) $info = "🎥 Caméra masquée : $cam";
            else $error = "Écriture impossible.";
        }
    }
    if ($action === 'show_cam' && csrf_ok()) {
        $cam = trim($_POST['cam'] ?? '');
        $hidden = array_values(array_filter(readHidden(), fn($h) => $h !== $cam));
        if (writeHidden($hidden)) $info = "👁 Caméra restaurée : $cam";
        else $error = "Écriture impossible.";
    }
}

$admined = $zakiaAuth && !empty($_SESSION['admin_auth']);
$list = $admined ? readEmails() : [];
$hiddenList = $admined ? readHidden() : [];

// inventaire pour la carte caméras : découverte + dossiers Nextcloud
$allCams = [];
if ($admined) {
    foreach (onvif_discover() as $ip) $allCams[$ip] = 'ONVIF';
    foreach (lan_scan($GLOBALS['LAN_PREFIX'] ?? '192.168.100.', $GLOBALS['CAMERA_PORTS'] ?? [80, 554, 8080, 8899]) as $ip) {
        if (!isset($allCams[$ip])) $allCams[$ip] = 'LAN';
    }
    foreach (nextcloud_list($GLOBALS['NEXTCLOUD'] ?? []) as $f) {
        if (!isset($allCams[$f])) $allCams[$f] = 'dossier';
    }
}
?>
<!DOCTYPE html>
<html lang="fr">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Admin — Camera Famille Zakia</title>
<style>
  :root { --blue:#3F51B5; --blue2:#3F74F6; }
  * { box-sizing:border-box; }
  body { margin:0; font-family:system-ui,Segoe UI,Roboto,Arial,sans-serif; background:#F5F6FA; color:#212121; }
  header { background:linear-gradient(135deg,var(--blue),var(--blue2)); color:#fff; padding:20px 22px; }
  header h1 { margin:0; font-size:22px; }
  main { max-width:700px; margin:22px auto; padding:0 16px; }
  .card { background:#fff; border-radius:14px; box-shadow:0 2px 10px rgba(20,30,60,.08); padding:18px; margin-bottom:16px; }
  input { width:100%; padding:11px; border:1px solid #ccd2e3; border-radius:10px; font-size:15px; }
  button { background:var(--blue); color:#fff; border:0; border-radius:10px; padding:11px 15px; font-size:15px; cursor:pointer; }
  button:hover { background:var(--blue2); }
  .btn-secondary { background:#eceffd; color:var(--blue); }
  .err { background:#ffebee; color:#b71c1c; padding:10px 12px; border-radius:10px; margin-bottom:12px; }
  .ok { background:#e8f5e9; color:#1b5e20; padding:10px 12px; border-radius:10px; margin-bottom:12px; }
  .row { display:flex; gap:10px; }
  .email { display:flex; align-items:center; justify-content:space-between; padding:9px 6px; border-bottom:1px solid #eef1f8; }
  .email:last-child { border-bottom:0; }
  .muted { color:#757575; font-size:12px; }
  a { color:var(--blue); }
</style>
</head>
<body>
<header><h1>⚙️ Administration — Camera Famille Zakia</h1></header>
<main>
<?php if (!$admined): ?>
  <div class="card">
    <h2 style="margin-top:0">Connexion administrateur</h2>
    <p class="muted">Un code est envoyé par email à l'administrateur uniquement.</p>
    <?php if ($error): ?><div class="err"><?= htmlspecialchars($error) ?></div><?php endif; ?>
    <?php if ($info): ?><div class="ok"><?= htmlspecialchars($info) ?></div><?php endif; ?>
    <form method="post" style="margin-bottom:12px">
      <input type="hidden" name="action" value="send_code">
      <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
      <div class="row">
        <input type="email" name="email" placeholder="Email administrateur" required>
        <button type="submit">Envoyer le code</button>
      </div>
    </form>
    <form method="post">
      <input type="hidden" name="action" value="verify">
      <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
      <div class="row">
        <input type="text" name="code" placeholder="Code reçu" required>
        <button type="submit">Se connecter</button>
      </div>
    </form>
  </div>
<?php else: ?>
  <div class="card">
    <div style="display:flex;justify-content:space-between;align-items:center">
      <b>👤 Administrateur connecté</b>
      <form method="post"><input type="hidden" name="action" value="logout"><input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>"><button class="btn-secondary">Déconnexion</button></form>
    </div>
  </div>

  <div class="card">
    <h2 style="margin-top:0">📧 Emails autorisés à se connecter</h2>
    <?php if ($error): ?><div class="err"><?= htmlspecialchars($error) ?></div><?php endif; ?>
    <?php if ($info): ?><div class="ok"><?= htmlspecialchars($info) ?></div><?php endif; ?>
    <?php foreach ($list as $e): ?>
      <div class="email">
        <span><?= htmlspecialchars($e) ?></span>
        <?php if (!in_array(strtolower($e), $ADMIN_EMAILS, true)): ?>
        <form method="post" style="display:inline">
          <input type="hidden" name="action" value="remove">
          <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
          <input type="hidden" name="email" value="<?= htmlspecialchars($e) ?>">
          <button class="btn-secondary" style="padding:6px 10px;font-size:13px">🗑 Retirer</button>
        </form>
        <?php else: ?><span class="muted">administrateur</span><?php endif; ?>
      </div>
    <?php endforeach; ?>
    <form method="post" style="margin-top:14px">
      <input type="hidden" name="action" value="add">
      <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
      <div class="row">
        <input type="email" name="email" placeholder="Nouvel email autorisé" required>
        <button type="submit" style="flex:0 0 auto">➕ Ajouter</button>
      </div>
    </form>
    <p class="muted">Chaque email autorisé reçoit son propre code à la connexion sur la page des caméras.</p>
  </div>

  <div class="card">
    <b>🎥 Caméras</b>
    <p class="muted" style="margin:8px 0 0">Les caméras, statuts et enregistrements sont sur la page principale :
      <a href="index.php">ouvrir la page des caméras</a></p>
  </div>

  <div class="card">
    <h2 style="margin-top:0">🎥 Gérer les caméras affichées</h2>
    <p class="muted">Masque les caméras non fonctionnelles de la page principale. Tu pourras les restaurer ici.</p>
    <?php foreach ($allCams as $label => $type): ?>
      <div class="email">
        <span><?= htmlspecialchars($label) ?> <span class="muted">(<?= $type ?>)</span></span>
        <?php if (in_array($label, $hiddenList, true)): ?>
        <form method="post" style="display:inline">
          <input type="hidden" name="action" value="show_cam">
          <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
          <input type="hidden" name="cam" value="<?= htmlspecialchars($label) ?>">
          <button class="btn-secondary" style="padding:6px 10px;font-size:13px">👁 Restaurer</button>
        </form>
        <?php else: ?>
        <form method="post" style="display:inline">
          <input type="hidden" name="action" value="hide_cam">
          <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
          <input type="hidden" name="cam" value="<?= htmlspecialchars($label) ?>">
          <button class="btn-secondary" style="padding:6px 10px;font-size:13px">🚫 Masquer</button>
        </form>
        <?php endif; ?>
      </div>
    <?php endforeach; ?>
    <?php
    $visibleHidden = array_filter($hiddenList, fn($h) => !isset($allCams[$h]));
    if ($visibleHidden): ?>
      <p class="muted" style="margin-top:10px">Masquées et hors ligne actuellement :</p>
      <?php foreach ($visibleHidden as $h): ?>
      <div class="email">
        <span><?= htmlspecialchars($h) ?></span>
        <form method="post" style="display:inline">
          <input type="hidden" name="action" value="show_cam">
          <input type="hidden" name="csrf" value="<?= htmlspecialchars($csrf) ?>">
          <input type="hidden" name="cam" value="<?= htmlspecialchars($h) ?>">
          <button class="btn-secondary" style="padding:6px 10px;font-size:13px">👁 Restaurer</button>
        </form>
      </div>
      <?php endforeach; ?>
    <?php endif; ?>
  </div>
<?php endif; ?>
</main>
</body>
</html>
