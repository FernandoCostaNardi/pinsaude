package br.com.pinsaude.onboarding.whatsapp;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Contrato com a Evolution API v2.3.x (rotas e formatos lidos do código-fonte da versão fixada). */
class EvolutionApiClientTest {

    WireMockServer wm;
    EvolutionApiClient client;

    @BeforeEach
    void setUp() {
        wm = new WireMockServer(options().dynamicPort());
        wm.start();
        var props = new WhatsappProperties();
        props.setEnabled(true);
        props.setApiKey("segredo");
        props.setEvolutionUrl("http://localhost:" + wm.port());
        props.setWebhookUrl("http://host.docker.internal:8185/api/onboarding/webhooks/whatsapp");
        props.setWebhookToken("tok");
        client = new EvolutionApiClient(props);
    }

    @AfterEach
    void tearDown() {
        wm.stop();
    }

    @Test
    void enviaImagemComLegendaEChave() {
        wm.stubFor(post("/message/sendMedia/pinsaude")
            .willReturn(okJson("{\"key\":{\"id\":\"ABC123\"},\"status\":\"PENDING\"}").withStatus(201)));

        String id = client.enviarWhatsApp("5547999998888", "Olá");

        assertThat(id).isEqualTo("ABC123");
        wm.verify(postRequestedFor(urlEqualTo("/message/sendMedia/pinsaude"))
            .withHeader("apikey", equalTo("segredo"))
            .withRequestBody(matchingJsonPath("$.number", equalTo("5547999998888")))
            .withRequestBody(matchingJsonPath("$.mediatype", equalTo("image")))
            .withRequestBody(matchingJsonPath("$.caption", equalTo("Olá")))
            .withRequestBody(matchingJsonPath("$.media")));
        assertThat(EvolutionApiClient.BANNER_BASE64).startsWith("iVBOR"); // PNG
    }

    @Test
    void numeroSemWhatsappViraFalha() {
        wm.stubFor(post("/message/sendMedia/pinsaude").willReturn(aResponse().withStatus(400)
            .withHeader("Content-Type", "application/json")
            .withBody("{\"response\":{\"message\":[{\"exists\":false}]}}")));
        assertThatThrownBy(() -> client.enviarWhatsApp("5547999998888", "Olá"))
            .isInstanceOf(EvolutionApiClient.EnvioFalhouException.class)
            .hasMessageContaining("exists");
    }

    @Test
    void estadoEInstanciaInexistente() {
        wm.stubFor(get("/instance/connectionState/pinsaude")
            .willReturn(okJson("{\"instance\":{\"instanceName\":\"pinsaude\",\"state\":\"open\"}}")));
        assertThat(client.estado()).isEqualTo("open");
        wm.stubFor(get("/instance/connectionState/pinsaude").willReturn(aResponse().withStatus(404)));
        assertThat(client.estado()).isEqualTo(EvolutionApiClient.INEXISTENTE);
    }

    @Test
    void numeroConectadoVemDoOwnerJid() {
        wm.stubFor(get(urlPathEqualTo("/instance/fetchInstances"))
            .willReturn(okJson("[{\"name\":\"pinsaude\",\"ownerJid\":\"5547999998888@s.whatsapp.net\"}]")));
        assertThat(client.numeroConectado()).isEqualTo("5547999998888");
    }

    @Test
    void gerarQrCriaInstanciaComWebhookQuandoNaoExiste() {
        wm.stubFor(get("/instance/connectionState/pinsaude").willReturn(aResponse().withStatus(404)));
        wm.stubFor(post("/instance/create").willReturn(okJson("{}").withStatus(201)));
        wm.stubFor(post("/webhook/set/pinsaude").willReturn(okJson("{}").withStatus(201)));
        wm.stubFor(get("/instance/connect/pinsaude")
            .willReturn(okJson("{\"pairingCode\":null,\"code\":\"2@x\",\"base64\":\"data:image/png;base64,QR\",\"count\":1}")));

        assertThat(client.gerarQrCode()).isEqualTo("data:image/png;base64,QR");
        wm.verify(postRequestedFor(urlEqualTo("/instance/create"))
            .withRequestBody(matchingJsonPath("$.instanceName", equalTo("pinsaude")))
            .withRequestBody(matchingJsonPath("$.integration", equalTo("WHATSAPP-BAILEYS")))
            .withRequestBody(matchingJsonPath("$.qrcode", equalTo("false")))
            .withRequestBody(matchingJsonPath("$.webhook.events[0]", equalTo("CONNECTION_UPDATE")))
            .withRequestBody(matchingJsonPath("$.webhook.headers.x-pinsaude-webhook-token", equalTo("tok"))));
    }

    @Test
    void gerarQrJaConectadoDevolveNull() {
        wm.stubFor(get("/instance/connectionState/pinsaude")
            .willReturn(okJson("{\"instance\":{\"state\":\"open\"}}")));
        wm.stubFor(post("/webhook/set/pinsaude").willReturn(okJson("{}").withStatus(201)));
        wm.stubFor(get("/instance/connect/pinsaude")
            .willReturn(okJson("{\"instance\":{\"instanceName\":\"pinsaude\",\"state\":\"open\"}}")));
        assertThat(client.gerarQrCode()).isNull();
    }

    @Test
    void evolutionForaDoArVira503() {
        wm.stop();
        assertThatThrownBy(() -> client.estado()).hasMessageContaining("indisponível");
    }
}
