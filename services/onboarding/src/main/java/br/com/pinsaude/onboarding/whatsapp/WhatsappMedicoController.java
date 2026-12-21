package br.com.pinsaude.onboarding.whatsapp;

import br.com.pinsaude.onboarding.whatsapp.WhatsappDtos.*;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** WhatsApp no perfil do médico: opt-in, modelos, histórico e o botão de envio. */
@RestController
@RequestMapping("/api/medicos/{medicoId}/whatsapp")
@PreAuthorize("hasAnyRole('gestao','operacao') or hasRole('perm_medicos')")
public class WhatsappMedicoController {

    private final WhatsappService service;

    public WhatsappMedicoController(WhatsappService service) {
        this.service = service;
    }

    @GetMapping
    public MedicoWhatsappResponse painel(@PathVariable UUID medicoId) {
        return service.painel(medicoId);
    }

    @PutMapping("/optin")
    public OptinResponse optin(@PathVariable UUID medicoId, @Valid @RequestBody OptinRequest req) {
        return service.registrarOptin(medicoId, req);
    }

    @PostMapping("/enviar")
    public EnvioResponse enviar(@PathVariable UUID medicoId, @Valid @RequestBody EnviarRequest req) {
        return service.enviarPeloBotao(medicoId, req.modelo());
    }
}
