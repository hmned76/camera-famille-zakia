<?php
/**
 * Camera Famille Zakia — fonctions réseau partagées
 * (découverte ONVIF, scan LAN, statut caméra, dossiers Nextcloud).
 * Utilisées par index.php ET admin.php.
 */

/* -------------------------- Découverte ONVIF --------------------------- */
/* Résultat mis en cache 60 s (dans /dev/shm, partagé entre requêtes). */
function scan_cache_get(string $k, int $ttl): ?array {
    $f = '/dev/shm/zakia-scan-' . md5($k) . '.json';
    if (!is_file($f) || time() - filemtime($f) > $ttl) return null;
    $d = json_decode((string)@file_get_contents($f), true);
    return is_array($d) ? $d : null;
}
function scan_cache_put(string $k, array $v): void {
    $f = '/dev/shm/zakia-scan-' . md5($k) . '.json';
    @file_put_contents($f, json_encode($v));
}

function onvif_discover(): array {
    $c = scan_cache_get('onvif', 60);
    if ($c !== null) return $c;
    $ips = onvif_probe();
    scan_cache_put('onvif', $ips);
    return array_values(array_filter($ips, fn($ip) => str_starts_with($ip, $GLOBALS['LAN_PREFIX'] ?? '192.168.100.')));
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
    if (!$sock) return [];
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
    return array_values(array_filter(array_keys($ips), fn($ip) => str_starts_with($ip, $GLOBALS['LAN_PREFIX'] ?? '192.168.100.')));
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
    $cacheKey = 'lan|' . $prefix . '|' . implode(',', $ports);
    $c = scan_cache_get($cacheKey, 120);
    if ($c !== null) return $c;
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
    $ips = array_keys($found);
    scan_cache_put($cacheKey, $ips);
    return array_values(array_filter($ips, fn($ip) => str_starts_with($ip, $GLOBALS['LAN_PREFIX'] ?? '192.168.100.')));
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
    $seen = [];
    if (preg_match_all('#<[a-zA-Z]+:href>([^<]+)</[a-zA-Z]+:href>#', $res, $m)) {
        foreach ($m[1] as $href) {
            $href = rtrim($href, '/');
            $name = urldecode(basename($href));
            if ($name === 'Camera' || $name === '') continue;
            // Un seul dossier par caméra : « salle TV » et « salle  TV » (2 espaces)
            // sont le même dossier (ancien doublon Nextcloud) → on garde le premier
            // renvoyé par WebDAV, soit le nom canonique « salle  TV » de l'APK.
            $key = strtolower(preg_replace('/\s+/', ' ', trim($name)));
            if (isset($seen[$key])) continue;
            $seen[$key] = true;
            $out[] = $name;
        }
    }
    return $out;
}
