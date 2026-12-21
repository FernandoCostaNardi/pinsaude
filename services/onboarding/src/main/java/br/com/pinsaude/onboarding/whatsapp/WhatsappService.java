package br.com.pinsaude.onboarding.whatsapp;

import br.com.pinsaude.onboarding.domain.HistoricoMedico;
import br.com.pinsaude.onboarding.domain.Medico;
import br.com.pinsaude.onboarding.repository.HistoricoMedicoRepository;
import br.com.pinsaude.onboarding.repository.MedicoRepository;
import br.com.pinsaude.onboarding.whatsapp.WhatsappDtos.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Envio de WhatsApp para o médico: opt-in obrigatório, telefone normalizado, checagem da conexão
 * antes de enviar, ritmo anti-banimento e log de cada tentativa.
 */
@Service
public class WhatsappService {

    private static final Logger log = LoggerFactory.getLogger(WhatsappService.class);

    private final WhatsappProperties props;
    private final EvolutionApiClient evolution;
    private final WhatsappRitmo ritmo;
    private final MedicoRepository medicoRepo;
    private final WhatsappOptinRepository optinRepo;
    private final WhatsappEnvioRepository envioRepo;
    private final HistoricoMedicoRepository historicoRepo;
    private final String baseUrl;

    public WhatsappService(WhatsappProperties props, EvolutionApiClient evolution, WhatsappRitmo ritmo,
                           MedicoRepository medicoRepo, WhatsappOptinRepository optinRepo,
                           WhatsappEnvioRepository envioRepo, HistoricoMedicoRepository historicoRepo,
                           @Value("${app.base-url:http://localhost:3000}") String baseUrl) {
        this.props = props;
        this.evolution = evolution;
        this.ritmo = ritmo;
        this.medicoRepo = medicoRepo;
        this.optinRepo = optinRepo;
        this.envioRepo = envioRepo;
        this.historicoRepo = historicoRepo;
        this.baseUrl = baseUrl;
    }

    @Transactional(readOnly = true)
    public MedicoWhatsappResponse painel(UUID medicoId) {
        Medico medico = medico(medicoId);
        String telefone = Telefone.normalizar(medico.getTelefone());
        Map<String, String> vars = variaveis(medico);
        List<ModeloResponse> modelos = Arrays.stream(WhatsappModelo.values())
            .map(m -> new ModeloResponse(m.name(), m.titulo(), m.montar(vars)))
            .toList();
        List<EnvioResponse> envios = envioRepo.findTop20ByMedicoIdOrderByCreatedAtDesc(medicoId).stream()
            .map(EnvioResponse::from).toList();
        return new MedicoWhatsappResponse(
            props.configurado(),
            telefone != null ? Telefone.formatar(telefone) : medico.getTelefone(),
            telefone != null,
            OptinResponse.from(optinRepo.findById(medicoId).orElse(null)),
            modelos,
            envios);
    }

    @Transactional
    public OptinResponse registrarOptin(UUID medicoId, OptinRequest req) {
        medico(medicoId);
        WhatsappOptin o = optinRepo.findById(medicoId).orElseGet(() -> new WhatsappOptin(medicoId));
        o.setAceito(req.aceito());
        o.setOrigem(req.origem().trim());
        o.setRegistradoPor(usuarioAtual());
        o.setRegistradoEm(OffsetDateTime.now());
        optinRepo.save(o);

        var h = new HistoricoMedico();
        h.setMedicoId(medicoId);
        h.setTipoAcao(req.aceito() ? "WHATSAPP_OPTIN" : "WHATSAPP_OPTOUT");
        h.setDescricao((req.aceito() ? "Aceitou receber avisos pelo WhatsApp: " : "Não quer receber avisos pelo WhatsApp: ")
            + o.getOrigem());
        h.setUsuario(o.getRegistradoPor());
        historicoRepo.save(h);
        return OptinResponse.from(o);
    }

    /** Envio disparado pelo botão (clique humano). */
    public EnvioResponse enviarPeloBotao(UUID medicoId, String modelo) {
        WhatsappModelo m;
        try {
            m = WhatsappModelo.valueOf(modelo);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Modelo de mensagem desconhecido: " + modelo);
        }
        return enviar(medicoId, m, Map.of(), usuarioAtual());
    }

    /**
     * Ponto único de envio para o médico. Futuros avisos (nota emitida, repasse) chamam este método
     * com as variáveis do modelo. Não é @Transactional: o log de cada tentativa fica gravado mesmo
     * quando o envio falha.
     */
    public EnvioResponse enviar(UUID medicoId, WhatsappModelo modelo, Map<String, String> extras, String usuario) {
        if (!props.configurado()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "O WhatsApp ainda não foi configurado neste servidor.");
        }
        Medico medico = medico(medicoId);
        WhatsappOptin optin = optinRepo.findById(medicoId).orElse(null);
        if (optin == null || !optin.isAceito()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Este médico não autorizou receber mensagens pelo WhatsApp. Registre o aceite antes de enviar.");
        }
        String telefone = Telefone.normalizar(medico.getTelefone());
        if (telefone == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "O telefone do médico não é um celular válido (DDD + número). Corrija o cadastro.");
        }
        Map<String, String> vars = new HashMap<>(variaveis(medico));
        if (extras != null) vars.putAll(extras);
        String texto = modelo.montar(vars);

        return ritmo.executar(() -> {
            var envio = new WhatsappEnvio();
            envio.setMedicoId(medicoId);
            envio.setTelefone(telefone);
            envio.setModelo(modelo.name());
            envio.setTexto(texto);
            envio.setEnviadoPor(usuario);

            String estado;
            try {
                estado = evolution.estado();
            } catch (ResponseStatusException e) {
                envio.setStatus(WhatsappEnvio.Status.FALHA);
                envio.setErro("Evolution API indisponível");
                envioRepo.save(envio);
                throw e;
            }
            if (!EvolutionApiClient.ABERTO.equals(estado)) {
                envio.setStatus(WhatsappEnvio.Status.DESCONECTADO);
                envio.setErro("Conexão do WhatsApp: " + estado);
                envioRepo.save(envio);
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "WhatsApp desconectado. Avise o administrador.");
            }
            try {
                envio.setMensagemIdExterno(evolution.enviarWhatsApp(telefone, texto));
                envio.setStatus(WhatsappEnvio.Status.ENVIADO);
                envioRepo.save(envio);
                log.info("WhatsApp enviado: modelo={} medico={}", modelo, medicoId);
                return EnvioResponse.from(envio);
            } catch (EvolutionApiClient.EnvioFalhouException e) {
                envio.setStatus(WhatsappEnvio.Status.FALHA);
                envio.setErro(e.getMessage());
                envioRepo.save(envio);
                log.warn("Falha no envio de WhatsApp: medico={} erro={}", medicoId, e.getMessage());
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "O WhatsApp recusou a mensagem. Confira se o número do médico tem WhatsApp.");
            }
        });
    }

    private Map<String, String> variaveis(Medico medico) {
        String nome = medico.getNome() == null ? "" : medico.getNome().trim();
        String primeiro = nome.isEmpty() ? "" : nome.split("\\s+")[0];
        // Nome todo em maiúsculas (planilha) → "Fulano".
        if (!primeiro.isEmpty() && primeiro.equals(primeiro.toUpperCase())) {
            primeiro = primeiro.charAt(0) + primeiro.substring(1).toLowerCase();
        }
        return Map.of("nome", primeiro, "link", baseUrl);
    }

    private Medico medico(UUID id) {
        return medicoRepo.findById(id).orElseThrow(() ->
            new ResponseStatusException(HttpStatus.NOT_FOUND, "Médico não encontrado: " + id));
    }

    static String usuarioAtual() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            String email = jwt.getToken().getClaimAsString("email");
            if (email != null) return email;
            String preferred = jwt.getToken().getClaimAsString("preferred_username");
            if (preferred != null) return preferred;
        }
        return auth != null ? auth.getName() : "sistema";
    }
}
