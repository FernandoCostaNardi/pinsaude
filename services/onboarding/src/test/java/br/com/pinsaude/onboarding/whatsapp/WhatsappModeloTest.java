package br.com.pinsaude.onboarding.whatsapp;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsappModeloTest {

    @Test
    void boasVindasCurtoComNomeELink() {
        String texto = WhatsappModelo.BEM_VINDO.montar(Map.of("nome", "Ana", "link", "https://pingestao.com"));
        assertThat(texto).startsWith("*Bem-vindo(a) à Pin Saúde, Ana!*");
        assertThat(texto).contains("https://pingestao.com");
        assertThat(texto).doesNotContain("{");
        assertThat(texto.length()).isLessThan(400);
    }

    @Test
    void variavelAusenteViraVazio() {
        assertThat(WhatsappModelo.BEM_VINDO.montar(Map.of())).doesNotContain("{nome}").doesNotContain("{link}");
    }
}
