package br.com.pinsaude.onboarding.whatsapp;

import java.util.Map;

/**
 * Textos parametrizados das mensagens. Formatação do WhatsApp: *negrito*, _itálico_.
 * Regra (LGPD): nenhum dado de paciente entra no texto.
 *
 * <p>Hoje só o boas-vindas está ligado a um botão (perfil do médico). Os próximos (nota fiscal
 * emitida, repasse efetuado) entram aqui como novas constantes e chamam
 * {@link WhatsappService#enviar(java.util.UUID, WhatsappModelo, Map, String)}.
 */
public enum WhatsappModelo {

    BEM_VINDO("Boas-vindas à Pin Saúde",
        """
        *Bem-vindo(a) à Pin Saúde, {nome}!* 💙

        Que bom ter você com a gente. Por este número vamos te avisar quando sua nota fiscal \
        for emitida e quando o repasse cair na sua conta.

        Acompanhe tudo no portal: {link}

        _Salve este contato e responda com um "oi" para confirmar que recebeu._""");

    private final String titulo;
    private final String texto;

    WhatsappModelo(String titulo, String texto) {
        this.titulo = titulo;
        this.texto = texto;
    }

    public String titulo() { return titulo; }

    /** Substitui {chave} pelos valores; chave sem valor vira vazio. */
    public String montar(Map<String, String> variaveis) {
        String r = texto;
        for (var e : variaveis.entrySet()) {
            r = r.replace("{" + e.getKey() + "}", e.getValue() == null ? "" : e.getValue());
        }
        return r.replaceAll("\\{[a-zA-Z]+}", "");
    }
}
