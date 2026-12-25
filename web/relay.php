<?php
/**
 * Camera Famille Zakia — RELAIS LIVE
 *
 * Le téléphone (app Android) pousse les images du flux P2P ici :
 *   POST relay.php?action=push&key=...&cam=<nom>   (corps = JPEG)
 * Le site les rediffuse :
 *   GET  relay.php?action=still&cam=<nom>          (dernière image, connecté requis)
 *   GET  relay.php?action=stream&cam=<nom>         (flux MJPEG continu, connecté requis)
 * La demande :
 *   GET  relay.php?action=need&key=...             (le téléphone demande s'il doit envoyer)
 *   GET  relay.php?action=watch&cam=<nom>          (le site signale qu'un viewer regarde)
 *
 * Les images sont stockées dans /dev/shm (RAM) : rien n'est écrit sur le disque.
 */
require __DIR__ . '/config.php';

$RELAY_KEY = $RELAY_KEY ?? '';
$DIR = '/dev/shm/zakia-live';
if (!is_dir($DIR)) @mkdir($DIR, 0775, true);

function live_safe(string $cam): string {
    /* « salle TV », « salle  TV » et « salle__TV » doivent désigner la MÊME
       caméra : sans cette normalisation, le site cherchait salle__TV alors que
       le téléphone poussait salle_TV → image toujours introuvable. */
    return trim(preg_replace('/[^A-Za-z0-9]+/', '_', $cam), '_');
}
function live_jpg(string $dir, string $cam): string {
    return $dir . '/' . live_safe($cam) . '.jpg';
}
function live_seq(string $dir, string $cam): string {
    return $dir . '/' . live_safe($cam) . '.seq';
}
function live_watch(string $dir, string $cam): string {
    return $dir . '/' . live_safe($cam) . '.watch';
}
function live_age(string $dir, string $cam): float {
    $seq = @file_get_contents(live_seq($dir, $cam));
    if ($seq === false || $seq === '') return 99999;
    return microtime(true) - (float)$seq;
}
function live_touch(string $dir, string $cam): void {
    @file_put_contents(live_watch($dir, $cam), sprintf('%.6f', microtime(true)));
}
function live_cmds(string $dir, string $cam): string {
    return $dir . '/' . live_safe($cam) . '.cmds';
}
function live_wav(string $dir, string $cam): string {
    return $dir . '/' . live_safe($cam) . '.wav';
}
function live_talkseq(string $dir, string $cam): string {
    return $dir . '/' . live_safe($cam) . '.talkseq';
}
function live_wake(string $dir, string $cam): string {
    return $dir . '/' . live_safe($cam) . '.wake';
}
/** Image figée alors qu'un viewer regarde : demander au téléphone de reconnecter le P2P. */
function live_request_reconnect(string $dir, string $cam, float $age): void {
    // On laisse d'abord au téléphone le temps de répondre à « quelqu'un regarde »
    // (1 à 5 s selon la version de l'app) avant de forcer une reconnexion P2P.
    if ($age <= 20 || !live_phone_online($dir, $cam)) return;
    $wf = live_wake($dir, $cam);
    $last = (float)@file_get_contents($wf);
    $now = microtime(true);
    if ($now - $last < 8.0) return;       // pas plus d'une demande toutes les 8 s
    @file_put_contents($wf, sprintf('%.6f', $now));
    live_enqueue($dir, $cam, 'reconnect');
}
/** Ajoute une commande horodatée à la file de la caméra (max 100 en attente). */
function live_enqueue(string $dir, string $cam, string $cmd): void {
    $f = live_cmds($dir, $cam);
    $h = @fopen($f, 'c+');
    if (!$h) return;
    flock($h, LOCK_EX);
    $data = stream_get_contents($h);
    $lines = $data === false || trim($data) === '' ? [] : explode("\n", trim($data));
    if (count($lines) < 100) $lines[] = sprintf('%.6f', microtime(true)) . "\t" . $cmd;
    ftruncate($h, 0);
    rewind($h);
    fwrite($h, implode("\n", $lines));
    fflush($h);
    flock($h, LOCK_UN);
    fclose($h);
}
/** Le téléphone a-t-il interrogé les commandes récemment ? */
function live_phone_online(string $dir, string $cam, float $maxAge = 12.0): bool {
    $p = @file_get_contents($dir . '/' . live_safe($cam) . '.poll');
    if ($p === false || $p === '') return false;
    return (microtime(true) - (float)$p) < $maxAge;
}
function live_key_ok(string $expected): bool {
    $key = (string)($_GET['key'] ?? '');
    return $expected !== '' && hash_equals($expected, $key);
}
function live_svg(string $text): void {
    header('Content-Type: image/svg+xml');
    header('Cache-Control: no-store');
    echo '<svg xmlns="http://www.w3.org/2000/svg" width="640" height="360">'
       . '<rect width="100%" height="100%" fill="#0E1420"/>'
       . '<text x="50%" y="50%" fill="#9aa2b8" text-anchor="middle" font-family="Arial" font-size="16">'
       . htmlspecialchars($text, ENT_XML1, 'UTF-8') . '</text></svg>';
    exit;
}
/** Vérifie la session (15 min max) SANS bloquer les autres requêtes. */
function relay_authed(): bool {
    if (session_status() === PHP_SESSION_NONE) {
        // Paramètres de cookie définis dans config.php (15 minutes).
        session_start();
    }
    $ok = zakia_session_valid();  // expire aussi côté serveur après 15 min
    $GLOBALS['zakia_restant'] = $ok ? zakia_session_restant() : 0;
    session_write_close();
    return $ok;
}

$action = $_GET['action'] ?? '';
$cam = trim((string)($_GET['cam'] ?? ''));

/* ------------------------- TRACE DES ÉTAPES APK --------------------------- */
/* Trace légère envoyée avant chaque appel SDK risqué (diagnostic plantage natif). */
if ($action === 'trace') {
    if ($RELAY_KEY === '' || !live_key_ok($RELAY_KEY)) {
        http_response_code(403); echo 'forbidden'; exit;
    }
    $s = trim((string)($_GET['s'] ?? ''));
    $s = substr(preg_replace('/[^A-Za-z0-9 _.:-]/', '', $s), 0, 120);
    if ($s === '') { http_response_code(400); echo 'empty'; exit; }
    $log = __DIR__ . '/logs/android-trace.log';
    if (!is_dir(dirname($log))) @mkdir(dirname($log), 0775, true);
    @file_put_contents($log, '[' . date('c') . '] ' . $s . "\n", FILE_APPEND);
    if (is_file($log) && filesize($log) > 100000) {
        $keep = substr(file_get_contents($log), -80000);
        $start = strpos($keep, "\n");
        if ($start !== false) $keep = substr($keep, $start + 1);
        @file_put_contents($log, $keep);
    }
    echo 'ok'; exit;
}

/* ------------------------- RAPPORT DE CRASH APK -------------------------- */
/* Le téléphone envoie la stack trace si l'app plante (diagnostic uniquement). */
if ($action === 'crash') {
    if ($RELAY_KEY === '' || !live_key_ok($RELAY_KEY)) {
        http_response_code(403); echo 'forbidden'; exit;
    }
    $body = file_get_contents('php://input');
    if ($body === false || trim($body) === '') { http_response_code(400); echo 'empty'; exit; }
    $body = substr($body, 0, 20000);
    $log = __DIR__ . '/logs/android-crash.log';
    if (!is_dir(dirname($log))) @mkdir(dirname($log), 0775, true);
    @file_put_contents($log, '[' . date('c') . '] ' . trim($body) . "\n", FILE_APPEND);
    // garder au maximum 200 Ko de journaux
    if (is_file($log) && filesize($log) > 200000) {
        $keep = substr(file_get_contents($log), -150000);
        $start = strpos($keep, "\n");
        if ($start !== false) $keep = substr($keep, $start + 1);
        @file_put_contents($log, $keep);
    }
    echo 'ok'; exit;
}

/* ---------------- PHOTO DE MAMAN (import à distance) --------------------- */
/* La famille dépose la photo ici : POST relay.php?action=photo_put&key=...
   L'app la télécharge (photo_get) au démarrage si aucune référence de visage
   n'existe encore. L'image est gardée en RAM, remplacée à chaque envoi. */
if ($action === 'photo_put') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo 'forbidden'; exit; }
    $body = file_get_contents('php://input');
    if ($body === false || strlen($body) < 1000 || strlen($body) > 8000000) {
        http_response_code(400); echo 'photo'; exit;
    }
    $f = $DIR . '/mother_photo.jpg';
    $tmp = $f . '.' . getmypid() . '.tmp';
    if (@file_put_contents($tmp, $body) !== strlen($body)) { @unlink($tmp); http_response_code(500); echo 'write'; exit; }
    @rename($tmp, $f);
    header('Content-Type: text/plain');
    echo 'ok'; exit;
}
if ($action === 'photo_get') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo 'forbidden'; exit; }
    $f = $DIR . '/mother_photo.jpg';
    if (!is_file($f) || filesize($f) < 1000) { http_response_code(404); echo 'absent'; exit; }
    header('Content-Type: image/jpeg');
    header('Cache-Control: no-store');
    header('Content-Length: ' . filesize($f));
    readfile($f);
    exit;
}

/* ------------- LIVE RELAYÉ POUR LES OBSERVATEURS (clé) ------------------- */
/* Les téléphones « observateurs » (passerelle désactivée) affichent le direct
   SANS ouvrir un 2ᵉ flux vers la caméra : ils tirent la dernière image poussée
   (still_key) et signalent leur présence (watch_key) pour que la passerelle
   pousse à cadence rapide. Les commandes PTZ passent par cmd_key → passerelle. */
if ($action === 'watch_key') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo 'forbidden'; exit; }
    if ($cam !== '') { live_touch($DIR, $cam); echo 'ok'; }
    exit;
}
if ($action === 'still_key') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo 'forbidden'; exit; }
    if ($cam === '') live_svg('Caméra inconnue');
    live_touch($DIR, $cam);
    $age = live_age($DIR, $cam);
    live_request_reconnect($DIR, $cam, $age);
    $f = live_jpg($DIR, $cam);
    if (is_file($f) && filesize($f) > 200) {
        header('Content-Type: image/jpeg');
        header('Cache-Control: no-store, no-cache, must-revalidate');
        header('X-Zakia-Age: ' . (int)$age);
        header('Content-Length: ' . filesize($f));
        readfile($f);
        exit;
    }
    live_svg('En attente du direct…');
}
if ($action === 'cmd_key') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo 'forbidden'; exit; }
    if ($cam === '') { http_response_code(400); echo 'cam'; exit; }
    $c = trim((string)($_GET['cmd'] ?? ''));
    if (!preg_match('/^(ptz:\d{1,3}:\d{1,3}:\d{1,3}|lamp:[01]|ir:[01]|speaker:[01]|center|reconnect)$/', $c)) {
        http_response_code(400); echo 'bad'; exit;
    }
    live_touch($DIR, $cam);
    live_enqueue($DIR, $cam, $c);
    header('Content-Type: text/plain');
    echo 'ok'; exit;
}

/* ------------------------------- PUSH ---------------------------------- */
if ($action === 'push') {
    $key = (string)($_GET['key'] ?? '');
    if ($RELAY_KEY === '' || !hash_equals($RELAY_KEY, $key)) {
        http_response_code(403); echo 'forbidden'; exit;
    }
    if ($cam === '' || strlen($cam) > 64) {
        http_response_code(400); echo 'cam'; exit;
    }
    $body = file_get_contents('php://input');
    if ($body === false || strlen($body) < 300) {
        http_response_code(400); echo 'empty'; exit;
    }
    $f = live_jpg($DIR, $cam);
    $tmp = $f . '.' . getmypid() . '.tmp';
    if (@file_put_contents($tmp, $body) !== strlen($body)) {
        @unlink($tmp);
        http_response_code(500); echo 'write'; exit;
    }
    @rename($tmp, $f);                       // image d'abord...
    @file_put_contents(live_seq($DIR, $cam), sprintf('%.6f', microtime(true))); // ...puis l'horodatage
    header('Content-Type: text/plain');
    echo 'ok'; exit;
}

/* ---------------------- AUDIO caméra → site ----------------------------- */
/* Liste les écoutes explicitement demandées par les sessions web actives. */
if ($action === 'audio_need') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo '[]'; exit; }
    $active = [];
    foreach (glob($DIR . '/*.audiowatch') ?: [] as $wf) {
        $at = (float)@file_get_contents($wf);
        if ($at > 0 && microtime(true) - $at <= 12) {
            $active[] = basename($wf, '.audiowatch');
        } else {
            @unlink($wf);
        }
    }
    header('Content-Type: application/json');
    header('Cache-Control: no-store');
    echo json_encode(array_values(array_unique($active))); exit;
}

/* Audio G.711 en paquets courts, gardé uniquement en RAM (10 s max). */
if ($action === 'audio_push') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo 'forbidden'; exit; }
    if ($cam === '' || strlen($cam) > 64) { http_response_code(400); echo 'cam'; exit; }
    // N'accepter de l'audio que lorsqu'un visiteur a explicitement activé
    // « Écouter » pour cette caméra (marqueur renouvelé pendant l'écoute).
    $watchFile = $DIR . '/' . live_safe($cam) . '.audiowatch';
    $watchAt = (float)@file_get_contents($watchFile);
    if ($watchAt <= 0 || microtime(true) - $watchAt > 12) { http_response_code(204); exit; }
    $body = file_get_contents('php://input');
    if ($body === false || strlen($body) < 80 || strlen($body) > 16000) {
        http_response_code(400); echo 'audio'; exit;
    }
    $audioDir = $DIR . '/audio';
    if (!is_dir($audioDir)) @mkdir($audioDir, 0775, true);
    $safe = live_safe($cam);
    $seq = (int)floor(microtime(true) * 1000000);
    $file = $audioDir . '/' . $safe . '-' . $seq . '.bin';
    $tmp = $file . '.' . getmypid() . '.tmp';
    if (@file_put_contents($tmp, $body, LOCK_EX) !== strlen($body) || !@rename($tmp, $file)) {
        @unlink($tmp); http_response_code(500); echo 'write'; exit;
    }
    foreach (glob($audioDir . '/' . $safe . '-*.bin') ?: [] as $old) {
        if (time() - (int)@filemtime($old) > 10) @unlink($old);
    }
    header('Cache-Control: no-store');
    echo 'ok'; exit;
}

/* Arrêt explicite de l'écoute ; si la page disparaît brutalement, le marqueur expire en 12 s. */
if ($action === 'audio_stop') {
    if (!relay_authed()) { http_response_code(403); exit; }
    if ($cam !== '') @unlink($DIR . '/' . live_safe($cam) . '.audiowatch');
    header('Cache-Control: no-store');
    echo 'ok'; exit;
}

/* Le navigateur récupère les dernières trames seulement après un clic explicite. */
if ($action === 'audio') {
    if (!relay_authed()) { http_response_code(403); exit; }
    if ($cam === '') { http_response_code(400); exit; }
    @file_put_contents($DIR . '/' . live_safe($cam) . '.audiowatch', sprintf('%.6f', microtime(true)), LOCK_EX);
    $audioDir = $DIR . '/audio';
    $safe = live_safe($cam);
    $files = glob($audioDir . '/' . $safe . '-*.bin') ?: [];
    sort($files, SORT_STRING);
    $latestOnly = ($_GET['latest'] ?? '') === '1';
    $after = max(0, (int)($_GET['after'] ?? 0));
    $items = [];
    $maxSeq = $after;
    foreach ($files as $f) {
        if (time() - (int)@filemtime($f) > 10) { @unlink($f); continue; }
        if (!preg_match('/-(\d+)\.bin$/', $f, $m)) continue;
        $seq = (int)$m[1];
        if (!$latestOnly && $seq <= $after) continue;
        $bytes = @file_get_contents($f);
        if ($bytes === false || $bytes === '') continue;
        $items[] = ['seq' => $seq, 'data' => base64_encode($bytes)];
        $maxSeq = max($maxSeq, $seq);
    }
    if ($latestOnly && count($items) > 1) $items = [end($items)];
    if (count($items) > 50) $items = array_slice($items, -50);
    header('Content-Type: application/json');
    header('Cache-Control: no-store');
    echo json_encode(['items' => $items, 'cursor' => $maxSeq]); exit;
}

/* -------------------- NEED : le téléphone doit-il envoyer ? ------------ */
if ($action === 'need') {
    $key = (string)($_GET['key'] ?? '');
    if ($RELAY_KEY === '' || !hash_equals($RELAY_KEY, $key)) {
        http_response_code(403); echo '0'; exit;
    }
    // "1" si quelqu'un regarde au moins une caméra depuis 20 s
    $want = '0';
    foreach (glob($DIR . '/*.watch') ?: [] as $wf) {
        $v = @file_get_contents($wf);
        if ($v !== false && (microtime(true) - (float)$v) < 20) { $want = '1'; break; }
    }
    header('Content-Type: text/plain');
    echo $want; exit;
}

/* -------------------- COMMANDES : site → téléphone --------------------- */
/* Le téléphone récupère les commandes en attente pour chaque caméra.
   Les commandes de plus de 20 s sont jetées : sinon un pavé directionnel
   laissé appuyé ferait tourner la caméra sans fin à la reconnexion. */
if ($action === 'commands') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); echo '[]'; exit; }
    if ($cam === '') { header('Content-Type: application/json'); echo '[]'; exit; }
    @file_put_contents($DIR . '/' . live_safe($cam) . '.poll', sprintf('%.6f', microtime(true)));
    $out = [];
    $f = live_cmds($DIR, $cam);
    $h = @fopen($f, 'c+');
    if ($h) {
        flock($h, LOCK_EX);
        $data = stream_get_contents($h);
        if ($data !== false && trim($data) !== '') {
            ftruncate($h, 0);
            rewind($h);
            $now = microtime(true);
            foreach (explode("\n", trim($data)) as $line) {
                $line = trim($line);
                if ($line === '') continue;
                if (strpos($line, "\t") !== false) {
                    [$ts, $c] = explode("\t", $line, 2);
                    if ($now - (float)$ts > 20.0) continue; // trop vieille
                    $line = trim($c);
                }
                if ($line !== '') $out[] = $line; // format nu : l'app v2.2 attend « lamp:1 », pas d'horodatage
            }
        }
        flock($h, LOCK_UN);
        fclose($h);
    }
    header('Content-Type: application/json');
    echo json_encode($out); exit;
}

/* État de la liaison avec le téléphone (app v2.2+ qui interroge les commandes). */
if ($action === 'phone') {
    if (!relay_authed()) { http_response_code(403); exit; }
    header('Content-Type: application/json');
    echo json_encode(['online' => $cam !== '' && live_phone_online($DIR, $cam)]);
    exit;
}

/* Le site envoie une commande (lampe, position, micro…). */
if ($action === 'cmd') {
    if (!relay_authed()) { http_response_code(403); exit; }
    if ($cam === '') { http_response_code(400); exit; }
    $c = trim((string)($_GET['cmd'] ?? ''));
    if (!preg_match('/^(ptz:\d{1,3}:\d{1,3}:\d{1,3}|lamp:[01]|ir:[01]|mic:[01]|speaker:[01]|center|talk|reconnect)$/', $c)) {
        http_response_code(400); echo 'bad'; exit;
    }
    live_touch($DIR, $cam);                  // garde le téléphone éveillé
    live_enqueue($DIR, $cam, $c);
    header('Content-Type: text/plain');
    echo 'ok'; exit;
}

/* Message vocal du site : le téléphone le joue vers le haut-parleur caméra. */
if ($action === 'talk') {
    if (!relay_authed()) { http_response_code(403); exit; }
    if ($cam === '') { http_response_code(400); exit; }
    $body = file_get_contents('php://input');
    $len = $body === false ? 0 : strlen($body);
    if ($len < 200 || $len > 2000000 || substr((string)$body, 0, 4) !== 'RIFF') {
        http_response_code(400); echo 'audio'; exit;
    }
    $f = live_wav($DIR, $cam);
    $tmp = $f . '.' . getmypid() . '.tmp';
    if (@file_put_contents($tmp, $body) !== $len) {
        @unlink($tmp);
        http_response_code(500); echo 'write'; exit;
    }
    @rename($tmp, $f);
    @file_put_contents(live_talkseq($DIR, $cam), sprintf('%.6f', microtime(true)));
    live_touch($DIR, $cam);
    live_enqueue($DIR, $cam, 'talk');
    header('Content-Type: text/plain');
    echo 'ok'; exit;
}

/* Téléchargement du message vocal par le téléphone. */
if ($action === 'talkaudio') {
    if (!live_key_ok($RELAY_KEY)) { http_response_code(403); exit; }
    if ($cam === '') { http_response_code(400); exit; }
    $f = live_wav($DIR, $cam);
    if (!is_file($f) || filesize($f) < 200) { http_response_code(404); exit; }
    $ts = @file_get_contents(live_talkseq($DIR, $cam));
    if ($ts === false || (microtime(true) - (float)$ts) > 120) { http_response_code(404); exit; }
    header('Content-Type: audio/wav');
    header('Cache-Control: no-store');
    header('Content-Length: ' . filesize($f));
    readfile($f);
    exit;
}

/* ------------------------------- STILL --------------------------------- */
if ($action === 'still') {
    if (!relay_authed()) { http_response_code(403); exit; }
    if ($cam === '') live_svg('Caméra inconnue');
    live_touch($DIR, $cam);                  // un viewer regarde → le téléphone enverra

    $age = live_age($DIR, $cam);
    live_request_reconnect($DIR, $cam, $age);
    $f = live_jpg($DIR, $cam);
    // On sert TOUT DE SUITE la dernière image locale, même très ancienne :
    // en 4G/5G le repli Nextcloud (3 tentatives x 3 s) faisait attendre
    // plusieurs secondes avant d'afficher quoi que ce soit. Le site affiche
    // l'âge pour que l'utilisateur voie si l'image est fraèche.
    if (is_file($f) && filesize($f) > 200) {
        header('Content-Type: image/jpeg');
        header('Cache-Control: no-store, no-cache, must-revalidate');
        header('X-Zakia-Age: ' . (int)$age);
        if ($age > 12) header('X-Zakia-Stale: 1');
        header('Content-Length: ' . filesize($f));
        readfile($f);
        exit;
    }
    // Repli seulement s'il n'y a AUCUNE image locale (caméra jamais poussée).
    if (!empty($NEXTCLOUD['pass'])) {
        foreach (['apercu.jpg', 'apercu-accueil.jpg', 'live.jpg'] as $nom) {
            $url = $NEXTCLOUD['base'] . rawurlencode($cam) . '/' . $nom;
            $ch = curl_init($url);
            curl_setopt_array($ch, [
                CURLOPT_RETURNTRANSFER => true,
                CURLOPT_USERPWD => $NEXTCLOUD['user'] . ':' . $NEXTCLOUD['pass'],
                CURLOPT_TIMEOUT => 2,
                CURLOPT_CONNECTTIMEOUT => 2,
            ]);
            $data = curl_exec($ch);
            $code = curl_getinfo($ch, CURLINFO_HTTP_CODE);
            curl_close($ch);
            if ($code === 200 && $data) {
                header('Content-Type: image/jpeg');
                header('Cache-Control: no-store');
                echo $data; exit;
            }
        }
    }
    live_svg("Aperçu indisponible — ouvre l'app pour l'activer");
}

/* ------------------------------- WATCH --------------------------------- */
if ($action === 'watch') {
    if (!relay_authed()) { http_response_code(403); exit; }
    if ($cam !== '') live_touch($DIR, $cam);
    header('Content-Type: text/plain');
    echo 'ok'; exit;
}

/* ------------------------------- STREAM -------------------------------- */
if ($action === 'stream') {
    if (!relay_authed()) { http_response_code(403); exit; }
    if ($cam === '') { http_response_code(400); exit; }

    @set_time_limit(0);
    while (ob_get_level() > 0) { @ob_end_clean(); }
    header('Content-Type: multipart/x-mixed-replace; boundary=zakiaframe');
    header('Cache-Control: no-store, no-cache, must-revalidate');
    header('Pragma: no-cache');
    header('X-Accel-Buffering: no');

    $f = live_jpg($DIR, $cam);
    $wait = microtime(true) + 8;             // attendre la 1re image (le téléphone doit se réveiller)
    while (!is_file($f) && microtime(true) < $wait) {
        live_touch($DIR, $cam);
        usleep(200000);
    }

    $lastSeq = '';
    $start = time();
    $idle = 0;
    $lastTouch = 0;
    // Le flux ne peut pas dépasser les 15 minutes de la session (max 30 min par sécurité).
    $maxStream = min(1800, max(1, (int)($GLOBALS['zakia_restant'] ?? ZAKIA_SESSION_TTL)));
    while (!connection_aborted() && (time() - $start) < $maxStream) {
        if (time() - $lastTouch >= 5) { live_touch($DIR, $cam); $lastTouch = time(); }
        clearstatcache(true, live_seq($DIR, $cam));
        $seq = @file_get_contents(live_seq($DIR, $cam));
        if ($seq !== false && $seq !== '' && $seq !== $lastSeq) {
            $data = @file_get_contents($f);
            if ($data !== false && $data !== '') {
                $lastSeq = $seq;
                $idle = 0;
                echo "--zakiaframe\r\nContent-Type: image/jpeg\r\nContent-Length: " . strlen($data) . "\r\n\r\n";
                echo $data . "\r\n";
                flush();
            }
        } else {
            $idle++;
            if ($idle % 40 === 0) {
                live_request_reconnect($DIR, $cam, live_age($DIR, $cam)); // image figée ?
                echo " \r\n"; flush(); // garde la connexion vivante
            }
        }
        usleep(100000); // jusqu'à ~10 images/s
    }
    exit;
}

http_response_code(404);
echo 'unknown action';
