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
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Direct — <?= htmlspecialchars($cam !== '' ? $cam : 'Cameras') ?> — Camera Famille Zakia</title>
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
  .frame img { display:block; width:100%; height:auto; min-height:240px; }
  .overlay { position:absolute; top:10px; left:10px; display:flex; align-items:center; gap:8px;
             background:rgba(0,0,0,.55); padding:6px 10px; border-radius:999px; font-size:12px; }
  .muted { color:#8b96ad; font-size:13px; }
  .empty { padding:40px 20px; text-align:center; color:#9aa2b8; }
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
  <p class="muted" style="margin-top:10px" id="hint">
    Le direct vient du téléphone qui surveille la maison. Si l'image se fige,
    la page se reconnecte automatiquement.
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
</script>
</body>
</html>
