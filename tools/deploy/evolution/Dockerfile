# Evolution API 2.3.8 + correção do pareamento por QR Code (Baileys PR #3020).
# Sem ela o celular lê o QR e diz que ele pode ter expirado: a 2.3.8 ainda usa o Baileys 7.0.0-rc.9.
# A Evolution 2.4.0 já traz a correção, mas exige ativar uma licença. Quando migrar, apagar esta pasta.
FROM evoapicloud/evolution-api:v2.3.8
COPY corrigir-qr.mjs /tmp/corrigir-qr.mjs
RUN node /tmp/corrigir-qr.mjs /evolution/node_modules/baileys/lib/Socket/socket.js
