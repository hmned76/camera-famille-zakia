<?php
/**
 * Camera Famille Zakia — LECTEUR DE CLIPS INTÉGRÉ
 *
 * play.php?cam=<nom>&date=AAAA-MM-JJ&f=<fichier>
 *  - sans « f » : liste les clips du dossier du jour (ou du jour demandé)
 *  - avec « f » : diffuse le clip (MP4) avec gestion des plages (Range)
 *    pour que <video> puisse avancer/reculer.
 *
 * L'authentification passe par la session du portail (15 min) : la famille
 * n'a jamais besoin de se connecter à Nextcloud.
 */
require __DIR__ . '/config.php';

if (session_status() === PHP_SESSION_NONE) session_start();
$authed = zakia_session_valid();
$restant = $authed ? zakia_session_restant() : 0;
if (!$authed) {
    header('Location: index.php?expired=1'); exit;
}

$cam = trim($_GET['cam'] ?? '');
$date = trim($_GET['date'] ?? date('Y-m-d'));
$file = trim($_GET['f'] ?? '');
/* Noms de dossiers Nextcloud réellement présents (liste authentifiée) */
$known = function_exists('nextcloud_list') ? nextcloud_list($NEXTCLOUD) : [];
if ($cam === '' || !in_array($cam, $known, true)) {
    http_response_code(400); echo 'Caméra inconnue'; exit;
}
if (!preg_match('/^\d{4}-\d{2}-\d{2}$/', $date)) $date = date('Y-m-d');

$davBase = $NEXTCLOUD['base'] . rawurlencode($cam) . '/' . rawurlencode($date) . '/';

/** Liste les fichiers du dossier du jour via WebDAV. */
function play_list_files(array $NEXTCLOUD, string $davBase): array {
    $ch = curl_init($davBase);
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_CUSTOMREQUEST => 'PROPFIND',
        CURLOPT_HTTPHEADER => ['Depth: 1'],
        CURLOPT_USERPWD => $NEXTCLOUD['user'] . ':' . $NEXTCLOUD['pass'],
        CURLOPT_TIMEOUT => 15,
    ]);
    $xml = curl_exec($ch);
    curl_close($ch);
    if (!is_string($xml) || $xml === '') return [];
    preg_match_all('#<d:href>([^<]+)</d:href>#i', $xml, $m);
    $out = [];
    foreach ($m[1] as $href) {
        $name = rawurldecode(basename(rtrim($href, '/')));
        if ($name === '' || $name === rtrim(basename(rtrim($davBase, '/')), '/')) continue;
        if (preg_match('/\.(mp4|avi)$/i', $name)) $out[] = $name;
    }
    sort($out, SORT_STRING);
    return $out;
}

/** Diffuse un fichier WebDAV avec support Range (lecture vidéo navigateur). */
function play_stream(array $NEXTCLOUD, string $url): void {
    $ch = curl_init($url);
    $h = getallheaders();
    if (isset($h['Range'])) curl_setopt($ch, CURLOPT_HTTPHEADER, ['Range: ' . $h['Range']]);
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => false,
        CURLOPT_USERPWD => $NEXTCLOUD['user'] . ':' . $NEXTCLOUD['pass'],
        CURLOPT_TIMEOUT => 0,          // stream long
        CURLOPT_BUFFERSIZE => 65536,
        CURLOPT_HEADERFUNCTION => function ($ch, $line) {
            foreach (['Content-Type', 'Content-Length', 'Content-Range'] as $keep) {
                if (stripos($line, $keep . ':') === 0) header(trim($line));
            }
            $code = curl_getinfo($ch, CURLINFO_HTTP_CODE);
            if (!headers_sent() && http_response_code() !== $code) http_response_code($code);
            return strlen($line);
        },
    ]);
    curl_exec($ch);
    curl_close($ch);
    exit;
}

if ($file !== '') {
    /* Sécurité : nom de fichier simple uniquement (pas de traversée de dossier). */
    if (!preg_match('/^[A-Za-z0-9._\- ]+$/', $file) || str_contains($file, '..')) {
        http_response_code(400); echo 'fichier'; exit;
    }
    play_stream($NEXTCLOUD, $davBase . rawurlencode($file));
}

$files = play_list_files($NEXTCLOUD, $davBase);
?>
<!DOCTYPE html>
<html lang="fr">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>Clips — <?= htmlspecialchars($cam) ?> (<?= htmlspecialchars($date) ?>)</title>
<style>
  body { background:#0E1420; color:#E6EBF5; font-family:Arial, sans-serif; margin:0; padding:16px; }
  h1 { font-size:18px; margin:0 0 4px; }
  .sub { color:#9aa2b8; font-size:12px; margin-bottom:12px; }
  video { width:100%; max-width:640px; border-radius:12px; background:#000; margin:10px 0 18px; }
  a.back { color:#7FC7FF; text-decoration:none; }
  .clip { margin:14px 0; }
  .clip b { display:block; margin-bottom:4px; }
  .none { color:#9aa2b8; }
</style>
</head>
<body>
<h1>🎬 Clips — <?= htmlspecialchars($cam) ?></h1>
<div class="sub">
  <?= htmlspecialchars($date) ?> — <a class="back" href="play.php?cam=<?= rawurlencode($cam) ?>">Aujourd’hui</a>
  — <a class="back" href="index.php">← Accueil</a>
  <?php if ($restant > 0): ?> — session : <?= (int)ceil($restant / 60) ?> min<?php endif; ?>
</div>
<?php if (empty($files)): ?>
  <p class="none">Aucun clip pour cette date (un clip se crée à chaque détection de mouvement).</p>
<?php else: foreach (array_reverse($files) as $f): ?>
  <div class="clip">
    <b><?= htmlspecialchars($f) ?></b>
    <?php if (preg_match('/\.mp4$/i', $f)): ?>
      <video controls preload="metadata"
             src="play.php?cam=<?= rawurlencode($cam) ?>&amp;date=<?= rawurlencode($date) ?>&amp;f=<?= rawurlencode($f) ?>"></video>
    <?php else: ?>
      <span class="none">Format .avi ancien — non lisible dans le navigateur (télécharge-le depuis l’app Fichiers).</span>
    <?php endif; ?>
  </div>
<?php endforeach; endif; ?>
</body>
</html>
