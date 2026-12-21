package br.com.pinsaude.onboarding.whatsapp;

import br.com.pinsaude.onboarding.whatsapp.WhatsappDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Administração do WhatsApp da Pin Saúde. Só perfil gestão: quem acessa estas rotas pode parear
 * o WhatsApp da empresa num celular qualquer.
 */
@RestController
@RequestMapping("/api/onboarding/whatsapp")
@PreAuthorize("hasRole('gestao')")
public class WhatsappAdminController {

    private final WhatsappAdminService service;

    public WhatsappAdminController(WhatsappAdminService service) {
        this.service = service;
    }

    @GetMapping("/status")
    public StatusResponse status() {
        return service.status();
    }

    @PostMapping("/conectar")
    public QrCodeResponse conectar() {
        return service.gerarQrCode();
    }

    @PostMapping("/desconectar")
    public ResponseEntity<Void> desconectar() {
        service.desconectar();
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/config")
    public ConfigResponse config() {
        return service.lerConfig();
    }

    @PutMapping("/config")
    public ConfigResponse salvarConfig(@Valid @RequestBody ConfigRequest req) {
        return service.salvarConfig(req);
    }

    @PostMapping("/config/email-teste")
    public Map<String, Integer> emailTeste() {
        return Map.of("enviados", service.enviarEmailTeste());
    }
}
