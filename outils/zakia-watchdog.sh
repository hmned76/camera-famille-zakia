#!/bin/bash
# Watchdog famille-zakia : garde la machine Tailscale ET le portail web en vie.
# Lancé toutes les 2 minutes par zakia-watchdog.timer.
SOCK=/home/mned/famille-zakia.sock
TS=/usr/bin/tailscale

log() { logger -t zakia-watchdog "$*"; }

# 1) Le démon tailscaled tourne-t-il ?
if ! systemctl --user is-active -q tailscale-famille-zakia.service; then
    log "tailscaled arrete -> redemarrage"
    systemctl --user restart tailscale-famille-zakia.service
    sleep 6
fi

# 2) La machine est-elle connectée au tailnet ?
state=$($TS --socket="$SOCK" status --json 2>/dev/null \
    | python3 -c 'import json,sys; print(json.load(sys.stdin).get("BackendState",""))' 2>/dev/null)
if [ "$state" != "Running" ]; then
    log "backend=$state -> tentative de reconnexion"
    $TS --socket="$SOCK" up --timeout=45s >/dev/null 2>&1 || true
fi

# 3) L'accès public (Funnel) est-il toujours actif vers le portail ?
#    (on vérifie "Funnel on" ET le proxy 8088 ; sinon on le réapplique)
if ! $TS --socket="$SOCK" funnel status 2>/dev/null | grep -q 'Funnel on'; then
    log "Funnel inactif -> reapplication"
    $TS --socket="$SOCK" funnel --bg 8088 >/dev/null 2>&1 || true
fi
if ! $TS --socket="$SOCK" funnel status 2>/dev/null | grep -q '8088'; then
    log "proxy Funnel perdu -> reapplication"
    $TS --socket="$SOCK" funnel --bg 8088 >/dev/null 2>&1 || true
fi

# 4) Le portail PHP local répond-il ?
if ! curl -s -o /dev/null --max-time 6 http://127.0.0.1:8088/; then
    log "portail 8088 muet -> redemarrage"
    systemctl --user restart camera-zakia-web.service
fi

# 5) Redémarrer aussi le portail s'il est inactif (ceinture + bretelles)
if ! systemctl --user is-active -q camera-zakia-web.service; then
    log "service portail inactif -> redemarrage"
    systemctl --user restart camera-zakia-web.service
fi
