package br.com.pinsaude.onboarding.whatsapp;

import br.com.pinsaude.onboarding.messaging.EmailEnvioMessage;
import br.com.pinsaude.onboarding.service.EmailTemplateService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WhatsappAdminServiceTest {

    @Mock EvolutionApiClient evolution;
    @Mock WhatsappConfigRepository configRepo;
    @Mock WhatsappEnvioRepository envioRepo;
    @Mock EmailTemplateService email;

    WhatsappAdminService service;
    WhatsappConfig cfg;

    @BeforeEach
    void setUp() {
        var props = new WhatsappProperties();
        props.setEnabled(true);
        props.setApiKey("chave");
        service = new WhatsappAdminService(props, evolution, configRepo, envioRepo, email, "https://pingestao.com");
        cfg = new WhatsappConfig();
        cfg.setEmailsAlerta("a@pin.com, b@pin.com");
        lenient().when(configRepo.findById(WhatsappConfig.ID)).thenReturn(Optional.of(cfg));
        lenient().when(configRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private static Map<String, Object> evento(String estado) {
        return Map.of("event", "connection.update", "instance", "pinsaude", "data", Map.of("state", estado));
    }

    @Test
    void webhookDeQuedaMandaUmEmailParaTodos() {
        cfg.setUltimoEstado("open");
        service.tratarWebhook(evento("close"));
        var msg = ArgumentCaptor.forClass(EmailEnvioMessage.class);
        verify(email).enviar(msg.capture());
        assertThat(msg.getValue().destinatario()).isEqualTo("a@pin.com");
        assertThat(msg.getValue().copias()).containsExactly("b@pin.com");
        assertThat(msg.getValue().dados()).containsEntry("telaUrl", "https://pingestao.com/whatsapp");
        assertThat(cfg.getUltimoAlertaEm()).isNotNull();
    }

    @Test
    void webhookReconectandoNaoAlerta() {
        cfg.setUltimoEstado("open");
        service.tratarWebhook(evento("connecting"));
        service.tratarWebhook(evento("open"));
        verifyNoInteractions(email);
    }

    @Test
    void qrExpiradoSemPareamentoNaoAlerta() {
        cfg.setUltimoEstado("inexistente");
        for (String estado : new String[]{"connecting", "close", "connecting", "close"}) {
            service.tratarWebhook(evento(estado));
        }
        verifyNoInteractions(email);
    }

    @Test
    void quedaQuePassaPorConnectingAlertaUmaVez() {
        for (String estado : new String[]{"open", "connecting", "close", "connecting", "close"}) {
            service.tratarWebhook(evento(estado));
        }
        verify(email, times(1)).enviar(any());
    }

    @Test
    void quedaVistaAntesPelaTelaAindaAlertaNoWebhook() {
        cfg.setUltimoEstado("open");
        when(evolution.estado()).thenReturn("close");
        service.status();
        service.tratarWebhook(evento("close"));
        verify(email, times(1)).enviar(any());
    }

    @Test
    void webhookDuranteDesconexaoPelaTelaNaoAlerta() {
        cfg.setUltimoEstado("open");
        doAnswer(inv -> { service.tratarWebhook(evento("close")); return null; }).when(evolution).desconectar();
        service.desconectar();
        verifyNoInteractions(email);
    }

    @Test
    void verificacaoDiariaAlertaUmaVezPorDia() {
        when(evolution.estado()).thenReturn("close");
        service.verificacaoDiaria();
        service.verificacaoDiaria();
        verify(email, times(1)).enviar(any());
    }

    @Test
    void verificacaoDiariaAvisaNumeroDivergente() {
        cfg.setNumeroOficial("5547999998888");
        when(evolution.estado()).thenReturn("open");
        when(evolution.numeroConectado()).thenReturn("5511988887777");
        service.verificacaoDiaria();
        var msg = ArgumentCaptor.forClass(EmailEnvioMessage.class);
        verify(email).enviar(msg.capture());
        assertThat(msg.getValue().assunto()).contains("número errado");
    }

    @Test
    void verificacaoDiariaConectadoNoNumeroCertoNaoAlerta() {
        cfg.setNumeroOficial("5547999998888");
        when(evolution.estado()).thenReturn("open");
        when(evolution.numeroConectado()).thenReturn("554799998888"); // JID sem o 9
        service.verificacaoDiaria();
        verifyNoInteractions(email);
    }

    @Test
    void statusMostraDivergencia() {
        cfg.setNumeroOficial("5547999998888");
        when(evolution.estado()).thenReturn("open");
        when(evolution.numeroConectado()).thenReturn("5511988887777");
        var st = service.status();
        assertThat(st.conectado()).isTrue();
        assertThat(st.numeroDivergente()).isTrue();
        assertThat(st.numeroConectado()).isEqualTo("+55 11 98888-7777");
    }

    @Test
    void statusComEvolutionForaNaoQuebraATela() {
        when(evolution.estado()).thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(service.status().estado()).isEqualTo("indisponivel");
    }

    @Test
    void salvarConfigNormalizaNumeroEEmails() {
        var resp = service.salvarConfig(new WhatsappDtos.ConfigRequest("(47) 99999-8888", "A@pin.com; b@pin.com a@pin.com"));
        assertThat(cfg.getNumeroOficial()).isEqualTo("5547999998888");
        assertThat(resp.emailsAlerta()).containsExactly("a@pin.com", "b@pin.com");
    }

    @Test
    void salvarConfigRecusaEmailInvalido() {
        assertThatThrownBy(() -> service.salvarConfig(new WhatsappDtos.ConfigRequest(null, "a@pin.com, nao-e-email")))
            .hasMessageContaining("nao-e-email");
    }

    @Test
    void desconectarPelaTelaNaoGeraAlertaNoMesmoDia() {
        service.desconectar();
        verify(evolution).desconectar();
        when(evolution.estado()).thenReturn("close");
        service.verificacaoDiaria();
        verifyNoInteractions(email);
        assertThat(cfg.getUltimoAlertaEm()).isBeforeOrEqualTo(OffsetDateTime.now());
    }
}
