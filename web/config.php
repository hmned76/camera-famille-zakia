<?php
// --- Sessions : 15 minutes d'accès, puis le code d'entrée est redemandé ---
// (demande de la famille : le portail ne reste pas ouvert indéfiniment)
if (!defined('ZAKIA_SESSION_TTL')) define('ZAKIA_SESSION_TTL', 900); // 15 minutes

// 1) Dossier PRIVÉ hors du dossier public : le nettoyage Debian (phpsessionclean)
//    supprime /var/lib/php/sessions au bout de 24 min → source des déconnexions.
$zakiaSessions = '/home/mned/.cache/zakia-sessions';
if (!is_dir($zakiaSessions)) { @mkdir($zakiaSessions, 0700, true); }
@chmod($zakiaSessions, 0700);
ini_set('session.save_path', $zakiaSessions);
// 2) Cookie + GC alignés sur les 15 minutes.
ini_set('session.gc_maxlifetime', (string)ZAKIA_SESSION_TTL);
ini_set('session.cookie_lifetime', (string)ZAKIA_SESSION_TTL);
ini_set('session.use_strict_mode', '1');

// Paramètres du cookie communs à TOUTES les pages (index, live, admin, relay).
// Doit être appelé avant session_start().
session_set_cookie_params([
    'lifetime' => ZAKIA_SESSION_TTL,
    'path' => '/',
    'httponly' => true,
    'samesite' => 'Lax',
    'secure' => !empty($_SERVER['HTTPS']),
]);

/**
 * La session est-elle encore valide (moins de 15 minutes depuis la connexion) ?
 * Si elle a expiré, on retire l'authentification : le code sera redemandé.
 */
function zakia_session_valid(): bool {
    if (empty($_SESSION['auth'])) return false;
    $at = (int)($_SESSION['auth_at'] ?? 0);
    if ($at <= 0 || (time() - $at) >= ZAKIA_SESSION_TTL) {
        unset($_SESSION['auth'], $_SESSION['admin_auth'], $_SESSION['auth_at']);
        return false;
    }
    return true;
}

/** Secondes restantes avant de redemander le code. */
function zakia_session_restant(): int {
    $at = (int)($_SESSION['auth_at'] ?? 0);
    if ($at <= 0) return 0;
    return max(0, ZAKIA_SESSION_TTL - (time() - $at));
}

/** Ouvre une session de 15 minutes après un code correct. */
function zakia_session_marquer(string $email): void {
    if (session_status() === PHP_SESSION_ACTIVE) {
        session_regenerate_id(true); // anti fixation de session
    }
    $_SESSION['auth'] = $email;
    $_SESSION['auth_at'] = time();
}

/** Déconnexion complète. */
function zakia_session_detruire(): void {
    $_SESSION = [];
    if (ini_get('session.use_cookies')) {
        $p = session_get_cookie_params();
        setcookie(session_name(), '', time() - 42000, $p['path'], $p['domain'], $p['secure'], $p['httponly']);
    }
    if (session_status() === PHP_SESSION_ACTIVE) session_destroy();
}
/**
 * Camera Famille Zakia — configuration du portail web.
 * À modifier sur le serveur Linux (.199).
 */

// --- Accès : emails autorisés (les frères) ---
// Remplissez avec les adresses email autorisées à recevoir le code.
$ALLOWED_EMAILS = [
    'frere1@example.com',
    'frere2@example.com',
];

// --- Envoi des codes par email (SMTP) ---
$SMTP = [
    'host' => 'smtp.gmail.com',
    'port' => 587,
    'secure' => 'tls',          // 'tls' ou 'ssl'
    'user' => 'votre-adresse@gmail.com',
    'pass' => 'mot-de-passe-application',
    'from' => 'votre-adresse@gmail.com',
    'from_name' => 'Camera Famille Zakia',
];

// --- Durée de validité du code (secondes) ---
$CODE_TTL = 600; // 10 minutes

// --- Nextcloud (enregistrements des caméras) ---
$NEXTCLOUD = [
    // Nextcloud est sur CETTE machine : 127.0.0.1 évite les changements d'IP DHCP.
    'base' => 'http://127.0.0.1/nextcloud/remote.php/dav/files/serveur-mned/Camera/',
    'user' => 'serveur-mned',
    'pass' => '', // mot de passe d'application
];

// --- Réseau ---
$LAN_PREFIX = '192.168.100.';   // plage du routeur (192.168.100.1)
$CAMERA_PORTS = [80, 554, 8080, 8899]; // ports testés pour le statut "en ligne"

// --- Surcharge locale (récels réels, NON versionnée sur GitHub) ---
// Créez web/config.local.php pour renseigner les vrais emails/SMTP/mot de passe
// sans jamais les pousser sur GitHub (config.local.php est ignoré par git).
if (is_file(__DIR__ . '/config.local.php')) {
    require __DIR__ . '/config.local.php';
}
