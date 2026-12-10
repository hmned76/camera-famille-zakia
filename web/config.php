<?php
// Sessions longue durée : ne plus redemander le code toutes les 20 minutes.
// 1) Dossier PRIVÉ hors du dossier public : le nettoyage Debian (phpsessionclean)
//    supprime /var/lib/php/sessions au bout de 24 min → source des déconnexions.
$zakiaSessions = '/home/mned/.cache/zakia-sessions';
if (!is_dir($zakiaSessions)) { @mkdir($zakiaSessions, 0700, true); }
@chmod($zakiaSessions, 0700);
ini_set('session.save_path', $zakiaSessions);
// 2) Conservation 30 jours (cookie + GC PHP).
ini_set('session.gc_maxlifetime', '2592000'); // 30 jours
ini_set('session.cookie_lifetime', '2592000');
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
    'base' => 'http://192.168.100.199/nextcloud/remote.php/dav/files/serveur-mned/Camera/',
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
