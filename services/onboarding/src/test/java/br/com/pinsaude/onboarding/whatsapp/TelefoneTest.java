package br.com.pinsaude.onboarding.whatsapp;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TelefoneTest {

    @Test
    void normalizaFormatosComuns() {
        assertThat(Telefone.normalizar("(47) 99999-8888")).isEqualTo("5547999998888");
        assertThat(Telefone.normalizar("+55 47 99999-8888")).isEqualTo("5547999998888");
        assertThat(Telefone.normalizar("047 99999 8888")).isEqualTo("5547999998888");
        assertThat(Telefone.normalizar("4733334444")).isEqualTo("554733334444");
    }

    @Test
    void recusaInvalidos() {
        assertThat(Telefone.normalizar(null)).isNull();
        assertThat(Telefone.normalizar("")).isNull();
        assertThat(Telefone.normalizar("99999-8888")).isNull();            // sem DDD
        assertThat(Telefone.normalizar("(47) 89999-8888")).isNull();       // 11 dígitos sem o 9
        assertThat(Telefone.normalizar("+1 415 555 1234")).isNull();       // estrangeiro
    }

    @Test
    void formataEComparaIgnorandoNonoDigito() {
        assertThat(Telefone.formatar("5547999998888")).isEqualTo("+55 47 99999-8888");
        assertThat(Telefone.mesmoNumero("5547999998888", "554799998888")).isTrue();
        assertThat(Telefone.mesmoNumero("5547999998888", "5547999997777")).isFalse();
    }
}
