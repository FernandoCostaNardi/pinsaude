package br.com.pinsaude.onboarding.whatsapp;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Contratos HTTP do módulo WhatsApp. */
public final class WhatsappDtos {

    private WhatsappDtos() {}

    // ─── Médico ───────────────────────────────────────────────────────────────

    public record OptinResponse(boolean aceito, String origem, String registradoPor, OffsetDateTime registradoEm) {
        static OptinResponse from(WhatsappOptin o) {
            return o == null ? null
                : new OptinResponse(o.isAceito(), o.getOrigem(), o.getRegistradoPor(), o.getRegistradoEm());
        }
    }

    public record OptinRequest(
        @NotNull Boolean aceito,
        @NotBlank @Size(max = 300) String origem) {}

    public record ModeloResponse(String id, String titulo, String previa) {}

    public record EnvioResponse(
        UUID id, String telefone, String modelo, String texto, String status,
        String erro, String enviadoPor, OffsetDateTime enviadoEm) {
        static EnvioResponse from(WhatsappEnvio e) {
            return new EnvioResponse(e.getId(), Telefone.formatar(e.getTelefone()), e.getModelo(), e.getTexto(),
                e.getStatus().name(), e.getErro(), e.getEnviadoPor(), e.getCreatedAt());
        }
    }

    /** Painel de WhatsApp no perfil do médico. */
    public record MedicoWhatsappResponse(
        boolean servicoConfigurado,
        String telefone,
        boolean telefoneValido,
        OptinResponse optin,
        List<ModeloResponse> modelos,
        List<EnvioResponse> envios) {}

    public record EnviarRequest(@NotBlank String modelo) {}

    // ─── Administração ────────────────────────────────────────────────────────

    public record StatusResponse(
        boolean servicoConfigurado,
        /** open | connecting | close | inexistente | indisponivel */
        String estado,
        boolean conectado,
        String numeroConectado,
        String numeroOficial,
        boolean numeroDivergente,
        OffsetDateTime ultimoEnvioEm,
        String instancia) {}

    public record QrCodeResponse(String qrcode, int expiraEmSegundos, boolean jaConectado) {}

    public record ConfigResponse(String numeroOficial, List<String> emailsAlerta,
                                 String atualizadoPor, OffsetDateTime atualizadoEm) {}

    public record ConfigRequest(
        @Size(max = 30) String numeroOficial,
        @Size(max = 2000) String emailsAlerta) {}
}
