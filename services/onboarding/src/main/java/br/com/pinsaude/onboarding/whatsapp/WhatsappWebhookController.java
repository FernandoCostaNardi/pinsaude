package br.com.pinsaude.onboarding.whatsapp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Webhook CONNECTION_UPDATE da Evolution API. Rota pública (/api/onboarding/webhooks/**),
 * protegida pelo segredo que a Evolution manda no header configurado na instância.
 */
@RestController
@RequestMapping("/api/onboarding/webhooks/whatsapp")
public class WhatsappWebhookController {

    public static final String HEADER_TOKEN = "x-pinsaude-webhook-token";
    private static final Logger log = LoggerFactory.getLogger(WhatsappWebhookController.class);

    private final WhatsappAdminService service;
    private final WhatsappProperties props;

    public WhatsappWebhookController(WhatsappAdminService service, WhatsappProperties props) {
        this.service = service;
        this.props = props;
    }

    @PostMapping
    public ResponseEntity<Void> receber(
            @RequestHeader(value = HEADER_TOKEN, required = false) String token,
            @RequestBody Map<String, Object> payload) {
        String esperado = props.getWebhookToken();
        if (esperado == null || esperado.isBlank() || token == null
                || !MessageDigest.isEqual(esperado.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            log.warn("Webhook do WhatsApp recusado: token ausente ou inválido");
            return ResponseEntity.status(401).build();
        }
        try {
            service.tratarWebhook(payload);
        } catch (Exception e) {
            log.error("Falha ao tratar webhook do WhatsApp", e);
        }
        return ResponseEntity.ok().build();
    }
}
