package br.com.pinsaude.onboarding.whatsapp;

import br.com.pinsaude.onboarding.domain.Medico;
import br.com.pinsaude.onboarding.repository.HistoricoMedicoRepository;
import br.com.pinsaude.onboarding.repository.MedicoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WhatsappServiceTest {

    @Mock EvolutionApiClient evolution;
    @Mock MedicoRepository medicoRepo;
    @Mock WhatsappOptinRepository optinRepo;
    @Mock WhatsappEnvioRepository envioRepo;
    @Mock HistoricoMedicoRepository historicoRepo;

    WhatsappProperties props;
    WhatsappService service;
    UUID medicoId = UUID.randomUUID();
    Medico medico;

    @BeforeEach
    void setUp() {
        props = new WhatsappProperties();
        props.setEnabled(true);
        props.setApiKey("chave");
        props.setIntervaloMinSegundos(0);
        props.setIntervaloMaxSegundos(0);
        service = new WhatsappService(props, evolution, new WhatsappRitmo(props), medicoRepo, optinRepo,
            envioRepo, historicoRepo, "https://pingestao.com");
        medico = new Medico();
        medico.setNome("MARIA DA SILVA");
        medico.setTelefone("(47) 99999-8888");
        lenient().when(medicoRepo.findById(medicoId)).thenReturn(Optional.of(medico));
        lenient().when(envioRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private void comOptin(boolean aceito) {
        var o = new WhatsappOptin(medicoId);
        o.setAceito(aceito);
        o.setOrigem("Pediu por telefone");
        when(optinRepo.findById(medicoId)).thenReturn(Optional.of(o));
    }

    @Test
    void enviaBoasVindasComTelefoneNormalizadoELoga() {
        comOptin(true);
        when(evolution.estado()).thenReturn("open");
        when(evolution.enviarWhatsApp(eq("5547999998888"), anyString())).thenReturn("MSG1");

        var resp = service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op@pin");

        assertThat(resp.status()).isEqualTo("ENVIADO");
        var texto = ArgumentCaptor.forClass(String.class);
        verify(evolution).enviarWhatsApp(eq("5547999998888"), texto.capture());
        assertThat(texto.getValue()).contains("Maria!").contains("https://pingestao.com");
        var log = ArgumentCaptor.forClass(WhatsappEnvio.class);
        verify(envioRepo).save(log.capture());
        assertThat(log.getValue().getMensagemIdExterno()).isEqualTo("MSG1");
        assertThat(log.getValue().getEnviadoPor()).isEqualTo("op@pin");
    }

    @Test
    void semOptinNaoEnvia() {
        when(optinRepo.findById(medicoId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op"))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        verifyNoInteractions(evolution);
    }

    @Test
    void optinRevogadoNaoEnvia() {
        comOptin(false);
        assertThatThrownBy(() -> service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op"))
            .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(evolution);
    }

    @Test
    void telefoneInvalidoNaoEnvia() {
        comOptin(true);
        medico.setTelefone("9999-8888");
        assertThatThrownBy(() -> service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op"))
            .hasMessageContaining("telefone");
        verifyNoInteractions(evolution);
    }

    @Test
    void desconectadoRegistraEAvisaAdministrador() {
        comOptin(true);
        when(evolution.estado()).thenReturn("close");
        assertThatThrownBy(() -> service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op"))
            .hasMessageContaining("WhatsApp desconectado");
        verify(evolution, never()).enviarWhatsApp(anyString(), anyString());
        var log = ArgumentCaptor.forClass(WhatsappEnvio.class);
        verify(envioRepo).save(log.capture());
        assertThat(log.getValue().getStatus()).isEqualTo(WhatsappEnvio.Status.DESCONECTADO);
    }

    @Test
    void falhaDoWhatsappFicaNoLog() {
        comOptin(true);
        when(evolution.estado()).thenReturn("open");
        when(evolution.enviarWhatsApp(anyString(), anyString()))
            .thenThrow(new EvolutionApiClient.EnvioFalhouException("exists:false"));
        assertThatThrownBy(() -> service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op"))
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.BAD_GATEWAY);
        var log = ArgumentCaptor.forClass(WhatsappEnvio.class);
        verify(envioRepo).save(log.capture());
        assertThat(log.getValue().getStatus()).isEqualTo(WhatsappEnvio.Status.FALHA);
        assertThat(log.getValue().getErro()).contains("exists:false");
    }

    @Test
    void servicoNaoConfiguradoResponde503() {
        props.setApiKey("");
        assertThatThrownBy(() -> service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op"))
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void tetoPorMinutoRecusaCom429() {
        props.setMaxPorMinuto(1);
        comOptin(true);
        when(evolution.estado()).thenReturn("open");
        when(evolution.enviarWhatsApp(anyString(), anyString())).thenReturn("A");
        service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op");
        assertThatThrownBy(() -> service.enviar(medicoId, WhatsappModelo.BEM_VINDO, null, "op"))
            .extracting(e -> ((ResponseStatusException) e).getStatusCode())
            .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void painelTrazPreviaEOptin() {
        comOptin(true);
        when(envioRepo.findTop20ByMedicoIdOrderByCreatedAtDesc(medicoId)).thenReturn(List.of());
        var painel = service.painel(medicoId);
        assertThat(painel.telefone()).isEqualTo("+55 47 99999-8888");
        assertThat(painel.telefoneValido()).isTrue();
        assertThat(painel.optin().aceito()).isTrue();
        assertThat(painel.modelos()).singleElement().satisfies(m -> assertThat(m.previa()).contains("Maria"));
    }
}
