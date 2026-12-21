package br.com.pinsaude.onboarding.whatsapp;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuração do envio de WhatsApp pela Evolution API (docs/plano-whatsapp-pin-saude.md).
 * A chave da Evolution fica só aqui (variável de ambiente), nunca no front.
 */
@ConfigurationProperties(prefix = "whatsapp")
public class WhatsappProperties {

    /** Desligado = rotas de envio e de administração respondem 503. */
    private boolean enabled = false;
    /** URL da Evolution API, só em 127.0.0.1 (ex.: http://127.0.0.1:8095). */
    private String evolutionUrl = "http://127.0.0.1:8095";
    private String apiKey = "";
    /** Nome fixo da instância na Evolution. */
    private String instancia = "pinsaude";
    /** Segredo que a Evolution manda no header do webhook CONNECTION_UPDATE. */
    private String webhookToken = "";
    /** URL que a Evolution chama no CONNECTION_UPDATE (vazia = sem webhook, só a verificação diária). */
    private String webhookUrl = "";
    /** Intervalo aleatório entre dois envios seguidos, em segundos. */
    private int intervaloMinSegundos = 3;
    private int intervaloMaxSegundos = 8;
    /** Teto de mensagens em qualquer janela de 60 segundos. */
    private int maxPorMinuto = 6;
    private int timeoutSegundos = 5;
    /** Cron da verificação diária (fuso de São Paulo). */
    private String cronVerificacao = "0 0 8 * * *";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getEvolutionUrl() { return evolutionUrl; }
    public void setEvolutionUrl(String evolutionUrl) { this.evolutionUrl = evolutionUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getInstancia() { return instancia; }
    public void setInstancia(String instancia) { this.instancia = instancia; }
    public String getWebhookToken() { return webhookToken; }
    public void setWebhookToken(String webhookToken) { this.webhookToken = webhookToken; }
    public String getWebhookUrl() { return webhookUrl; }
    public void setWebhookUrl(String webhookUrl) { this.webhookUrl = webhookUrl; }
    public int getIntervaloMinSegundos() { return intervaloMinSegundos; }
    public void setIntervaloMinSegundos(int v) { this.intervaloMinSegundos = v; }
    public int getIntervaloMaxSegundos() { return intervaloMaxSegundos; }
    public void setIntervaloMaxSegundos(int v) { this.intervaloMaxSegundos = v; }
    public int getMaxPorMinuto() { return maxPorMinuto; }
    public void setMaxPorMinuto(int maxPorMinuto) { this.maxPorMinuto = maxPorMinuto; }
    public int getTimeoutSegundos() { return timeoutSegundos; }
    public void setTimeoutSegundos(int timeoutSegundos) { this.timeoutSegundos = timeoutSegundos; }
    public String getCronVerificacao() { return cronVerificacao; }
    public void setCronVerificacao(String cronVerificacao) { this.cronVerificacao = cronVerificacao; }

    /** Pronto para uso: ligado e com chave. */
    public boolean configurado() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }
}
