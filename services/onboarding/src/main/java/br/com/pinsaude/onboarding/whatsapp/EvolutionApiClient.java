package br.com.pinsaude.onboarding.whatsapp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Toda conversa com a Evolution API (v2.3.x) mora aqui. A Evolution só escuta em 127.0.0.1;
 * a chave vai no header {@code apikey} e nunca sai do backend.
 *
 * <p>O envio é a função única {@link #enviarWhatsApp(String, String)}: no dia de trocar para a
 * Cloud API oficial (plano B, seção 7 do plano), muda-se o corpo dela e o resto do sistema não percebe.
 * As outras chamadas (estado, QR Code, logout) existem só porque a conexão não oficial precisa ser pareada.
 */
@Component
public class EvolutionApiClient {

    private static final Logger log = LoggerFactory.getLogger(EvolutionApiClient.class);

    /** Estado devolvido quando a instância ainda não foi criada na Evolution. */
    public static final String INEXISTENTE = "inexistente";
    public static final String ABERTO = "open";

    /** Arte com o logo (1200×630) que acompanha toda mensagem; base64 sem prefixo data:. */
    static final String BANNER_BASE64 = carregarBanner();

    private final WhatsappProperties props;
    private final RestClient rest;

    public EvolutionApiClient(WhatsappProperties props) {
        this.props = props;
        var factory = new SimpleClientHttpRequestFactory();
        Duration timeout = Duration.ofSeconds(Math.max(1, props.getTimeoutSegundos()));
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        this.rest = RestClient.builder()
            .baseUrl(props.getEvolutionUrl())
            .requestFactory(factory)
            .defaultHeader("apikey", props.getApiKey() == null ? "" : props.getApiKey())
            .build();
    }

    // ─── Envio ────────────────────────────────────────────────────────────────

    /**
     * Manda a mensagem para o número (55 + DDD + número): sempre a arte com o logo da Pin Saúde
     * e o texto como legenda. Devolve o id da mensagem no WhatsApp, ou lança
     * {@link EnvioFalhouException}. "Enviado" = aceito pelo WhatsApp, não entregue.
     */
    public String enviarWhatsApp(String telefone, String texto) {
        // delay = tempo de "digitando..." antes de enviar (1,2–2,5 s): ritmo menos robótico.
        int digitando = ThreadLocalRandom.current().nextInt(1200, 2500);
        var body = new LinkedHashMap<String, Object>();
        body.put("number", telefone);
        body.put("mediatype", "image");
        body.put("mimetype", "image/png");
        body.put("fileName", "pinsaude.png");
        body.put("media", BANNER_BASE64);
        body.put("caption", texto);
        body.put("delay", digitando);
        try {
            Map<?, ?> resp = rest.post()
                .uri("/message/sendMedia/{instancia}", props.getInstancia())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(Map.class);
            Object key = resp == null ? null : resp.get("key");
            return key instanceof Map<?, ?> k && k.get("id") != null ? k.get("id").toString() : null;
        } catch (HttpClientErrorException e) {
            throw new EnvioFalhouException(mensagemErro(e));
        } catch (RestClientException e) {
            throw new EnvioFalhouException("Evolution API indisponível: " + e.getMessage());
        }
    }

    // ─── Conexão ──────────────────────────────────────────────────────────────

    /** open | connecting | close | inexistente. Lança 503 se a Evolution não responder. */
    public String estado() {
        try {
            Map<?, ?> resp = rest.get()
                .uri("/instance/connectionState/{instancia}", props.getInstancia())
                .retrieve()
                .body(Map.class);
            Object inst = resp == null ? null : resp.get("instance");
            if (inst instanceof Map<?, ?> m && m.get("state") != null) return m.get("state").toString();
            return "close";
        } catch (HttpClientErrorException.NotFound e) {
            return INEXISTENTE;
        } catch (RestClientException e) {
            throw indisponivel(e);
        }
    }

    /** Número que está pareado (só dígitos), lido do ownerJid da instância. Null se não houver. */
    public String numeroConectado() {
        try {
            List<?> lista = rest.get()
                .uri(u -> u.path("/instance/fetchInstances").queryParam("instanceName", props.getInstancia()).build())
                .retrieve()
                .body(List.class);
            if (lista == null || lista.isEmpty() || !(lista.get(0) instanceof Map<?, ?> inst)) return null;
            Object jid = inst.get("ownerJid");
            if (jid == null) return null;
            String digitos = jid.toString().split("@")[0].split(":")[0].replaceAll("\\D", "");
            return digitos.isEmpty() ? null : digitos;
        } catch (HttpClientErrorException.NotFound e) {
            return null;
        } catch (RestClientException e) {
            throw indisponivel(e);
        }
    }

    /**
     * Cria a instância se ainda não existir, liga o webhook e devolve o QR Code (data URL PNG).
     * Se já estiver conectada, devolve null.
     */
    public String gerarQrCode() {
        try {
            if (INEXISTENTE.equals(estado())) criarInstancia();
            configurarWebhook();
            // Logo depois de criar/reconectar o QR pode demorar um pouco para existir.
            for (int tentativa = 0; tentativa < 6; tentativa++) {
                Map<?, ?> resp = rest.get()
                    .uri("/instance/connect/{instancia}", props.getInstancia())
                    .retrieve()
                    .body(Map.class);
                if (resp == null) continue;
                Object inst = resp.get("instance");
                if (inst instanceof Map<?, ?> m && ABERTO.equals(String.valueOf(m.get("state")))) return null;
                Object base64 = resp.get("base64");
                if (base64 == null && resp.get("qrcode") instanceof Map<?, ?> qr) base64 = qr.get("base64");
                if (base64 != null && !base64.toString().isBlank()) return base64.toString();
                dormir(800);
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "A Evolution API não devolveu o QR Code. Tente de novo em alguns segundos.");
        } catch (RestClientException e) {
            throw indisponivel(e);
        }
    }

    /** Desconecta o número pareado (para trocar de chip). */
    public void desconectar() {
        try {
            rest.delete()
                .uri("/instance/logout/{instancia}", props.getInstancia())
                .retrieve()
                .toBodilessEntity();
        } catch (HttpClientErrorException e) {
            // Já desconectada/inexistente: nada a fazer.
            log.info("Logout da instância WhatsApp ignorado: {}", e.getStatusCode());
        } catch (RestClientException e) {
            throw indisponivel(e);
        }
    }

    private void criarInstancia() {
        var body = new LinkedHashMap<String, Object>();
        body.put("instanceName", props.getInstancia());
        body.put("integration", "WHATSAPP-BAILEYS");
        // false: com true a Evolution espera ~5 s antes de responder e estoura o timeout; o QR vem do /instance/connect.
        body.put("qrcode", false);
        // Minimização de dados (LGPD): a instância não lê mensagens recebidas nem fica "online".
        body.put("readMessages", false);
        body.put("alwaysOnline", false);
        body.put("groupsIgnore", true);
        body.put("syncFullHistory", false);
        Map<String, Object> webhook = webhookBody();
        if (webhook != null) body.put("webhook", webhook);
        rest.post()
            .uri("/instance/create")
            .contentType(MediaType.APPLICATION_JSON)
            .body(body)
            .retrieve()
            .toBodilessEntity();
        log.info("Instância WhatsApp '{}' criada na Evolution API", props.getInstancia());
    }

    private void configurarWebhook() {
        Map<String, Object> webhook = webhookBody();
        if (webhook == null) return;
        try {
            rest.post()
                .uri("/webhook/set/{instancia}", props.getInstancia())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("webhook", webhook))
                .retrieve()
                .toBodilessEntity();
        } catch (RestClientException e) {
            // Sem webhook, a verificação diária continua cobrindo a queda.
            log.warn("Não foi possível configurar o webhook do WhatsApp: {}", e.getMessage());
        }
    }

    private Map<String, Object> webhookBody() {
        String url = props.getWebhookUrl();
        if (url == null || url.isBlank()) return null;
        var w = new LinkedHashMap<String, Object>();
        w.put("enabled", true);
        w.put("url", url);
        w.put("byEvents", false);
        w.put("base64", false);
        w.put("events", List.of("CONNECTION_UPDATE"));
        w.put("headers", Map.of(WhatsappWebhookController.HEADER_TOKEN,
            props.getWebhookToken() == null ? "" : props.getWebhookToken()));
        return w;
    }

    private static ResponseStatusException indisponivel(Exception e) {
        log.warn("Evolution API indisponível: {}", e.getMessage());
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
            "Serviço de WhatsApp indisponível. Avise o administrador.");
    }

    private static String mensagemErro(HttpClientErrorException e) {
        HttpStatusCode status = e.getStatusCode();
        String corpo = e.getResponseBodyAsString();
        if (corpo.length() > 300) corpo = corpo.substring(0, 300);
        return "WhatsApp recusou o envio (" + status.value() + "): " + corpo;
    }

    private static String carregarBanner() {
        try (var in = EvolutionApiClient.class.getResourceAsStream("/whatsapp/banner-pinsaude.png")) {
            if (in == null) throw new IllegalStateException("whatsapp/banner-pinsaude.png não está no classpath");
            return java.util.Base64.getEncoder().encodeToString(in.readAllBytes());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Falha ao ler a arte do WhatsApp", e);
        }
    }

    private static void dormir(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    /** Falha no envio de uma mensagem (número inexistente no WhatsApp, Evolution fora etc.). */
    public static class EnvioFalhouException extends RuntimeException {
        public EnvioFalhouException(String msg) { super(msg); }
    }
}
