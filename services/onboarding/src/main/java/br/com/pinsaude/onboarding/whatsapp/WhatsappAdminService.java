package br.com.pinsaude.onboarding.whatsapp;

import br.com.pinsaude.onboarding.messaging.EmailEnvioMessage;
import br.com.pinsaude.onboarding.service.EmailTemplateService;
import br.com.pinsaude.onboarding.whatsapp.WhatsappDtos.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Tela de administração do WhatsApp (conexão por QR Code, número oficial, e-mails de alerta)
 * e o monitoramento: webhook CONNECTION_UPDATE da Evolution + verificação diária às 8h.
 * O aviso de queda vai sempre por e-mail, nunca pelo WhatsApp (o canal que caiu).
 */
@Service
public class WhatsappAdminService {

    private static final Logger log = LoggerFactory.getLogger(WhatsappAdminService.class);
    private static final ZoneId SP = ZoneId.of("America/Sao_Paulo");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    /** O QR Code do WhatsApp troca em ~40 s; a tela mostra o contador e oferece gerar outro. */
    static final int QR_EXPIRA_SEGUNDOS = 40;
    /** Pelo webhook, no máximo um alerta por hora (evita rajada se a conexão ficar oscilando). */
    private static final Duration INTERVALO_ALERTA_WEBHOOK = Duration.ofHours(1);

    private final WhatsappProperties props;
    private final EvolutionApiClient evolution;
    private final WhatsappConfigRepository configRepo;
    private final WhatsappEnvioRepository envioRepo;
    private final EmailTemplateService email;
    private final String baseUrl;
    /**
     * O número estava conectado e a queda ainda não foi tratada. Sobrevive ao "connecting" que vem antes do "close".
     * shortcut: fica em memória (null = ainda não sabemos, usa o último estado do banco); se o serviço reiniciar
     * no meio de uma reconexão, quem avisa é a verificação das 8h.
     */
    private volatile Boolean estavaAberto;

    public WhatsappAdminService(WhatsappProperties props, EvolutionApiClient evolution,
                                WhatsappConfigRepository configRepo, WhatsappEnvioRepository envioRepo,
                                EmailTemplateService email,
                                @Value("${app.base-url:http://localhost:3000}") String baseUrl) {
        this.props = props;
        this.evolution = evolution;
        this.configRepo = configRepo;
        this.envioRepo = envioRepo;
        this.email = email;
        this.baseUrl = baseUrl;
    }

    // ─── Conexão ──────────────────────────────────────────────────────────────

    @Transactional
    public StatusResponse status() {
        WhatsappConfig cfg = config();
        OffsetDateTime ultimoEnvio = envioRepo.findFirstByStatusOrderByCreatedAtDesc(WhatsappEnvio.Status.ENVIADO)
            .map(WhatsappEnvio::getCreatedAt).orElse(null);
        if (!props.configurado()) {
            return new StatusResponse(false, "desativado", false, null,
                Telefone.formatar(cfg.getNumeroOficial()), false, ultimoEnvio, props.getInstancia());
        }
        String estado;
        String conectado = null;
        try {
            estado = evolution.estado();
            if (EvolutionApiClient.ABERTO.equals(estado)) conectado = evolution.numeroConectado();
        } catch (ResponseStatusException e) {
            estado = "indisponivel";
        }
        registrarEstado(cfg, estado);
        boolean divergente = divergente(cfg.getNumeroOficial(), conectado);
        return new StatusResponse(true, estado, EvolutionApiClient.ABERTO.equals(estado),
            Telefone.formatar(conectado), Telefone.formatar(cfg.getNumeroOficial()), divergente,
            ultimoEnvio, props.getInstancia());
    }

    public QrCodeResponse gerarQrCode() {
        exigirConfigurado();
        String qr = evolution.gerarQrCode();
        return new QrCodeResponse(qr, QR_EXPIRA_SEGUNDOS, qr == null);
    }

    @Transactional
    public void desconectar() {
        exigirConfigurado();
        estavaAberto = false; // antes do logout: o webhook "close" pode chegar durante a chamada
        evolution.desconectar();
        WhatsappConfig cfg = config();
        registrarEstado(cfg, "close");
        // Desconexão pedida na tela não é queda: não manda alerta hoje.
        cfg.setUltimoAlertaEm(OffsetDateTime.now());
        configRepo.save(cfg);
        log.info("WhatsApp desconectado pela tela de administração por {}", WhatsappService.usuarioAtual());
    }

    // ─── Configuração ─────────────────────────────────────────────────────────

    @Transactional
    public ConfigResponse lerConfig() {
        return toResponse(config());
    }

    @Transactional
    public ConfigResponse salvarConfig(ConfigRequest req) {
        WhatsappConfig cfg = config();
        String numero = req.numeroOficial() == null ? "" : req.numeroOficial().trim();
        if (numero.isEmpty()) {
            cfg.setNumeroOficial(null);
        } else {
            String normalizado = Telefone.normalizar(numero);
            if (normalizado == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Número oficial inválido. Use +55 DDD número, ex.: +55 47 99999-8888.");
            }
            cfg.setNumeroOficial(normalizado);
        }
        List<String> emails = parseEmails(req.emailsAlerta());
        cfg.setEmailsAlerta(emails.isEmpty() ? null : String.join(", ", emails));
        cfg.setAtualizadoPor(WhatsappService.usuarioAtual());
        cfg.setAtualizadoEm(OffsetDateTime.now());
        configRepo.save(cfg);
        return toResponse(cfg);
    }

    /** "Enviar e-mail de teste" para todos os endereços cadastrados. Devolve quantos saíram. */
    @Transactional(readOnly = true)
    public int enviarEmailTeste() {
        List<String> emails = parseEmails(config().getEmailsAlerta());
        if (emails.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Cadastre e salve ao menos um e-mail de alerta antes de testar.");
        }
        Map<String, Object> dados = new HashMap<>();
        dados.put("teste", true);
        dados.put("usuario", WhatsappService.usuarioAtual());
        boolean ok = email.enviarConfirmando(new EmailEnvioMessage("WHATSAPP_ALERTA", emails.get(0), null,
            "Teste do alerta de WhatsApp — Pin Saúde", dados, emails.subList(1, emails.size())));
        if (!ok) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "O servidor de e-mail recusou o envio. Confira os endereços e a configuração de SMTP.");
        }
        return emails.size();
    }

    // ─── Monitoramento ────────────────────────────────────────────────────────

    /** Evento CONNECTION_UPDATE da Evolution. Alerta só quando uma conexão aberta cai (QR expirado não é queda). */
    @Transactional
    public void tratarWebhook(Map<String, Object> payload) {
        Object evento = payload.get("event");
        if (evento == null || !evento.toString().toLowerCase(Locale.ROOT).replace('_', '.').equals("connection.update")) {
            return;
        }
        Object data = payload.get("data");
        if (!(data instanceof Map<?, ?> d) || d.get("state") == null) return;
        String estado = d.get("state").toString();

        WhatsappConfig cfg = config();
        String anterior = cfg.getUltimoEstado();
        registrarEstado(cfg, estado);
        log.info("WhatsApp CONNECTION_UPDATE: {} → {}", anterior, estado);

        if (EvolutionApiClient.ABERTO.equals(estado) || "connecting".equals(estado)) return;
        boolean caiu = estavaAberto;
        estavaAberto = false;
        OffsetDateTime ultimo = cfg.getUltimoAlertaEm();
        boolean alertouAgora = ultimo != null && Duration.between(ultimo, OffsetDateTime.now()).compareTo(INTERVALO_ALERTA_WEBHOOK) < 0;
        if (caiu && !alertouAgora) {
            alertar(cfg, estado, null, "⚠️ WhatsApp da Pin Saúde desconectou",
                "A conexão do WhatsApp da Pin Saúde acabou de cair. As mensagens aos médicos não estão saindo até alguém escanear o QR Code de novo.");
        }
    }

    /** Verificação diária (8h, São Paulo): um e-mail por dia se estiver fora ou com número divergente. */
    @Scheduled(cron = "${whatsapp.cron-verificacao:0 0 8 * * *}", zone = "America/Sao_Paulo")
    @Transactional
    public void verificacaoDiaria() {
        if (!props.configurado()) return;
        WhatsappConfig cfg = config();
        String estado;
        String conectado = null;
        try {
            estado = evolution.estado();
            if (EvolutionApiClient.ABERTO.equals(estado)) conectado = evolution.numeroConectado();
        } catch (ResponseStatusException e) {
            estado = "indisponivel";
        }
        registrarEstado(cfg, estado);

        OffsetDateTime ultimo = cfg.getUltimoAlertaEm();
        if (ultimo != null && ultimo.atZoneSameInstant(SP).toLocalDate().equals(OffsetDateTime.now(SP).toLocalDate())) {
            return; // já avisou hoje
        }
        if (!EvolutionApiClient.ABERTO.equals(estado)) {
            alertar(cfg, estado, null, "⚠️ WhatsApp da Pin Saúde desconectado",
                "Na verificação diária, o WhatsApp da Pin Saúde não estava conectado. As mensagens aos médicos não estão saindo.");
        } else if (divergente(cfg.getNumeroOficial(), conectado)) {
            alertar(cfg, estado, conectado, "⚠️ WhatsApp conectado no número errado",
                "O número conectado ao WhatsApp da Pin Saúde não é o número oficial cadastrado. Confira se o celular certo foi pareado.");
        }
    }

    private void alertar(WhatsappConfig cfg, String estado, String conectado, String titulo, String mensagem) {
        List<String> emails = parseEmails(cfg.getEmailsAlerta());
        if (emails.isEmpty()) {
            log.warn("WhatsApp fora ({}) e nenhum e-mail de alerta cadastrado", estado);
            return;
        }
        Map<String, Object> dados = new HashMap<>();
        dados.put("teste", false);
        dados.put("titulo", titulo);
        dados.put("mensagem", mensagem);
        dados.put("estado", estado);
        dados.put("numeroOficial", Optional.ofNullable(Telefone.formatar(cfg.getNumeroOficial())).orElse("não cadastrado"));
        dados.put("numeroConectado", Optional.ofNullable(Telefone.formatar(conectado)).orElse("nenhum"));
        dados.put("telaUrl", baseUrl + "/whatsapp");
        email.enviar(new EmailEnvioMessage("WHATSAPP_ALERTA", emails.get(0), null,
            titulo.replace("⚠️ ", ""), dados, emails.subList(1, emails.size())));
        cfg.setUltimoAlertaEm(OffsetDateTime.now());
        configRepo.save(cfg);
    }

    // ─── Apoio ────────────────────────────────────────────────────────────────

    private void registrarEstado(WhatsappConfig cfg, String estado) {
        if (EvolutionApiClient.ABERTO.equals(estado)) estavaAberto = true;
        else if (estavaAberto == null) estavaAberto = EvolutionApiClient.ABERTO.equals(cfg.getUltimoEstado());
        if (!Objects.equals(cfg.getUltimoEstado(), estado)) {
            cfg.setUltimoEstado(estado);
            cfg.setUltimoEstadoEm(OffsetDateTime.now());
            configRepo.save(cfg);
        }
    }

    private WhatsappConfig config() {
        return configRepo.findById(WhatsappConfig.ID).orElseGet(() -> configRepo.save(new WhatsappConfig()));
    }

    private void exigirConfigurado() {
        if (!props.configurado()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "O WhatsApp ainda não foi configurado neste servidor (whatsapp.enabled e a chave da Evolution API).");
        }
    }

    static boolean divergente(String oficial, String conectado) {
        return oficial != null && conectado != null && !Telefone.mesmoNumero(oficial, conectado);
    }

    static List<String> parseEmails(String texto) {
        if (texto == null || texto.isBlank()) return List.of();
        List<String> lista = new ArrayList<>();
        for (String parte : texto.split("[,;\\s]+")) {
            String e = parte.trim().toLowerCase(Locale.ROOT);
            if (e.isEmpty()) continue;
            if (!EMAIL.matcher(e).matches()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "E-mail inválido: " + parte.trim());
            }
            if (!lista.contains(e)) lista.add(e);
        }
        return lista;
    }

    private static ConfigResponse toResponse(WhatsappConfig cfg) {
        return new ConfigResponse(Telefone.formatar(cfg.getNumeroOficial()), parseEmailsSeguro(cfg.getEmailsAlerta()),
            cfg.getAtualizadoPor(), cfg.getAtualizadoEm());
    }

    private static List<String> parseEmailsSeguro(String texto) {
        try {
            return parseEmails(texto);
        } catch (ResponseStatusException e) {
            return List.of();
        }
    }
}
