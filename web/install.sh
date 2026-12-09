#!/bin/bash
# Installation du portail web "Camera Famille Zakia" sur le serveur Ubuntu (.199)
# À exécuter sur le serveur :  sudo bash install.sh

set -e

SRC_DIR="$(cd "$(dirname "$0")" && pwd)"
WEB_DIR="/srv/camera-web"

echo "== 1) Copie des fichiers vers $WEB_DIR =="
mkdir -p "$WEB_DIR"
cp -f "$SRC_DIR/index.php" "$WEB_DIR/"
cp -f "$SRC_DIR/.htaccess" "$WEB_DIR/"
if [ ! -f "$WEB_DIR/config.php" ]; then
  cp -f "$SRC_DIR/config.php" "$WEB_DIR/"
  echo ">> Éditez maintenant $WEB_DIR/config.php (emails autorisés, SMTP, Nextcloud)"
else
  echo ">> config.php existe déjà, conservé."
fi
chown -R www-data:www-data "$WEB_DIR"

echo "== 2) Activation des extensions PHP nécessaires =="
apt-get update -qq || true
apt-get install -y php php-curl php-xml php-sockets >/dev/null 2>&1 || true

echo "== 3) Configuration Apache =="
cat > /etc/apache2/sites-available/camera-zakia.conf <<'EOF'
<VirtualHost *:8088>
    ServerName camera.zakia.local
    DocumentRoot /srv/camera-web
    <Directory /srv/camera-web>
        AllowOverride All
        Require all granted
    </Directory>
    ErrorLog ${APACHE_LOG_DIR}/camera-zakia-error.log
    CustomLog ${APACHE_LOG_DIR}/camera-zakia-access.log combined
</VirtualHost>
EOF

a2enmod rewrite >/dev/null 2>&1 || true
a2ensite camera-zakia >/dev/null 2>&1 || true
# Ajoute le port 8088 si absent
if ! grep -q "Listen 8088" /etc/apache2/ports.conf; then
  echo "Listen 8088" >> /etc/apache2/ports.conf
fi
apache2ctl configtest
systemctl reload apache2

echo ""
echo "✅ Portail installé."
echo "   Ouvrez : http://192.168.100.199:8088/"
echo "   1) Éditez /srv/camera-web/config.php (emails + SMTP + mot de passe Nextcloud)"
echo "   2) Rechargez la page et demandez le code par email"
echo ""
