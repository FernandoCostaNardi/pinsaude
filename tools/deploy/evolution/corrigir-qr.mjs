// Porta para o Baileys 7.0.0-rc.9 a correção https://github.com/WhiskeySockets/Baileys/pull/3020:
// depois que o celular lê o QR, o servidor manda companion_reg_refresh; é preciso trocar o adv secret
// e mostrar um QR novo. Também usa o formato atual do QR (link wa.me + tipo do cliente).
// Se o arquivo da imagem mudar, o build falha aqui em vez de gerar uma imagem sem a correção.
import { readFileSync, writeFileSync } from 'node:fs'

const arquivo = process.argv[2]
let codigo = readFileSync(arquivo, 'utf8')

function trocar(de, para) {
  if (codigo.split(de).length !== 2) throw new Error(`Trecho não encontrado (ou repetido) em ${arquivo}: ${de}`)
  codigo = codigo.replace(de, () => para)
}

trocar(
  `    ws.on('CB:iq,type:set,pair-device', async (stanza) => {`,
  `    let refreshPairingQR;
    ws.on('CB:notification,type:companion_reg_refresh', (node) => {
        if (!getBinaryNodeChild(node, 'companion_reg_refresh') && !getBinaryNodeChild(node, 'pair-device-rotate-qr')) return;
        if (creds.me) return; // já pareado
        creds.advSecretKey = randomBytes(32).toString('base64');
        ev.emit('creds.update', { advSecretKey: creds.advSecretKey });
        logger.info('rotated adv secret on companion_reg_refresh');
        refreshPairingQR?.();
    });
    ws.on('CB:iq,type:set,pair-device', async (stanza) => {`,
)
trocar(
  `        const advB64 = creds.advSecretKey;\n`,
  `        const clientType = { Chrome: 1, Edge: 2, Firefox: 3, IE: 4, Opera: 5, Safari: 6 }[browser[1]] ?? 9;
        let currentRef;
        const renderQR = () => ev.emit('connection.update', {
            qr: 'https://wa.me/settings/linked_devices#' + [currentRef, noiseKeyB64, identityKeyB64, creds.advSecretKey, clientType].join(',')
        });
        refreshPairingQR = () => { if (currentRef && ws.isOpen) renderQR(); };\n`,
)
trocar(
  `            const ref = refNode.content.toString('utf-8');
            const qr = [ref, noiseKeyB64, identityKeyB64, advB64].join(',');
            ev.emit('connection.update', { qr });`,
  `            currentRef = refNode.content.toString('utf-8');
            renderQR();`,
)

writeFileSync(arquivo, codigo)
