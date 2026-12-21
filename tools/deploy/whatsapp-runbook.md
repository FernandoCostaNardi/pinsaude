# WhatsApp da Pin Saúde — runbook

Plano completo: `docs/plano-whatsapp-pin-saude.md` (cópia local do Fernando). Solução não oficial
(Evolution API sobre o WhatsApp Web, Baileys): **viola os Termos do WhatsApp e o número pode ser banido.**
Por isso: chip dedicado, aquecido, opt-in do médico, envio individual por clique, nunca em massa.

## Peças

| Peça | Onde |
|---|---|
| Evolution API v2.3.8 com correção do QR (`tools/deploy/evolution`) + Postgres próprio | `tools/deploy/docker-compose.whatsapp.yml` (prod) · perfil `whatsapp` no `docker-compose.yml` (local) |
| Porta | `127.0.0.1:8095` (nunca exposta à internet) |
| Backend | serviço Onboarding, pacote `whatsapp` (migration V26) |
| Tela de administração | `/whatsapp` (só perfil gestão) |
| Botão de envio | perfil do médico → aba **WhatsApp** |
| Log de envios | `onboarding.whatsapp_envios` |
| Alerta de queda | e-mail para os endereços da tela: na hora (webhook `CONNECTION_UPDATE`) e às 8h se continuar fora |
| Backup | `tools/backup/backup-db-drive.py` gera `whatsapp_<data>.tar.gz` (sessão + banco da Evolution) quando o container existe |

## Primeira instalação na VPS

1. Acrescentar ao `/home/pinsaude/infra/.env` (modelo em `tools/deploy/env-prod.example`):
   ```
   WHATSAPP_ENABLED=true
   WHATSAPP_EVOLUTION_URL=http://127.0.0.1:8095
   WHATSAPP_EVOLUTION_API_KEY=<openssl rand -hex 32>
   WHATSAPP_DB_PASSWORD=<senha forte>
   WHATSAPP_WEBHOOK_TOKEN=<openssl rand -hex 24>
   WHATSAPP_WEBHOOK_URL=http://host.docker.internal:8185/api/onboarding/webhooks/whatsapp
   ```
   Deixe `WHATSAPP_ENABLED=false` enquanto o chip estiver aquecendo (1–2 semanas de uso manual).
2. Copiar `tools/deploy/docker-compose.whatsapp.yml` e a pasta `tools/deploy/evolution` para `/home/pinsaude/infra/` e subir:
   ```
   cd /home/pinsaude/infra && docker compose -f docker-compose.whatsapp.yml up -d --build
   docker logs -f pinsaude-evolution     # esperar "HTTP - ON: 8080"
   curl -s http://127.0.0.1:8095/ | head  # responde com a versão
   ```
   Memória: limite de 512 MB (Evolution) + 192 MB (Postgres). No pingestao (3,9 GB) conferir `free -m` antes.
3. Deploy do Onboarding (migration V26) + front, e `systemctl restart pinsaude-onboarding`.
4. Firewall: confirmar que a 8095 não aparece de fora (`ss -ltnp | grep 8095` deve mostrar `127.0.0.1`).
   O webhook chega no Onboarding pela 8185 via `host.docker.internal`; se o ufw bloquear o tráfego
   da rede do Docker, liberar só a sub-rede do bridge (`ufw allow from 172.16.0.0/12 to any port 8185`).
5. Entrar em `/whatsapp` com um usuário gestão, cadastrar número oficial e e-mails, clicar
   **Enviar e-mail de teste**, depois **Gerar QR Code** e escanear com o celular do chip.
6. No perfil de um médico de teste: aba WhatsApp → **Registrar aceite** → **Enviar pelo WhatsApp**.

## Ambiente local (Windows)

```
docker compose --profile whatsapp up -d        # sobe evolution-db + evolution-api
```
No serviço "Pin - Onboarging" do service manager, variáveis:
`WHATSAPP_ENABLED=true`, `WHATSAPP_EVOLUTION_API_KEY=pinsaude-dev-whatsapp`,
`WHATSAPP_WEBHOOK_TOKEN=dev-token`,
`WHATSAPP_WEBHOOK_URL=http://host.docker.internal:8085/api/onboarding/webhooks/whatsapp`.
E-mails de alerta caem no Mailhog (http://localhost:8025).

## Reparear (WhatsApp caiu)

1. Abrir `/whatsapp`. Tarja vermelha = desconectado.
2. **Gerar QR Code**, escanear (WhatsApp → Aparelhos conectados → Conectar um aparelho).
   O código se atualiza sozinho na tela; se o celular recusar, espere ele mudar e leia de novo.
3. Se a tarja amarela "número conectado não é o oficial" aparecer, foi pareado o celular errado:
   **Desconectar** e escanear com o chip certo.
4. Tarja "Serviço de WhatsApp fora do ar": `docker ps | grep evolution`; `docker compose -f docker-compose.whatsapp.yml up -d`;
   `docker logs --tail 100 pinsaude-evolution`.

## Trocar de chip

**Desconectar** → **Gerar QR Code** → escanear com o chip novo → aceitar "Atualizar o número oficial".

## Número banido

1. `WHATSAPP_ENABLED=false` no `.env` e reiniciar o Onboarding (as telas passam a mostrar "não configurado").
2. Avaliar o plano B (Cloud API oficial, seção 7 do plano): troca só o corpo de
   `EvolutionApiClient.enviarWhatsApp(telefone, texto)`.
3. Novo chip só depois de entender a causa (volume, mensagens sem resposta, opt-in).

## Atualizar a Evolution

Protocolo do WhatsApp muda algumas vezes por ano. Trocar a tag no `FROM` de `evolution/Dockerfile` e em
`docker-compose.whatsapp.yml` (nunca `latest`), `docker compose ... up -d --build`, conferir QR Code e um envio de teste.
Os nomes das rotas usadas estão em `EvolutionApiClient` e no teste `EvolutionApiClientTest`.

## Cuidados que não são opcionais

- Celular do chip ligado na tomada e no Wi-Fi: ~14 dias offline e o WhatsApp derruba os aparelhos pareados.
- Sem dado de paciente no texto. Modelos em `WhatsappModelo`.
- Ritmo: um envio por vez, 3–8 s aleatórios entre envios, no máximo 6 por minuto (`whatsapp.*` no application.yml).
- Envio automático (nota emitida, repasse) deve continuar individual e só para quem deu aceite.
