package br.com.pinsaude.onboarding.whatsapp;

/**
 * Normaliza telefone brasileiro para o formato que o WhatsApp usa: 55 + DDD + número, só dígitos.
 */
public final class Telefone {

    private Telefone() {}

    /**
     * Devolve "55DDNNNNNNNNN" (12 ou 13 dígitos) ou null se não der para interpretar como
     * celular/fixo brasileiro. Aceita máscara, +55, 0 de operadora ("0 47 ...") e sem o 55.
     */
    public static String normalizar(String bruto) {
        if (bruto == null) return null;
        String d = bruto.replaceAll("\\D", "");
        if (d.isEmpty()) return null;
        while (d.startsWith("0")) d = d.substring(1);        // 0 de longa distância
        if (d.length() == 10 || d.length() == 11) d = "55" + d; // DDD + número
        if (!d.startsWith("55")) return null;
        if (d.length() != 12 && d.length() != 13) return null;
        String ddd = d.substring(2, 4);
        if (ddd.charAt(0) == '0' || ddd.charAt(1) == '0') return null;
        if (d.length() == 13 && d.charAt(4) != '9') return null; // celular com 9 dígitos começa com 9
        return d;
    }

    /** "5547999998888" → "+55 47 99999-8888" (para exibir). */
    public static String formatar(String digitos) {
        if (digitos == null) return null;
        String d = digitos.replaceAll("\\D", "");
        if (d.length() == 13) return "+" + d.substring(0, 2) + " " + d.substring(2, 4) + " " + d.substring(4, 9) + "-" + d.substring(9);
        if (d.length() == 12) return "+" + d.substring(0, 2) + " " + d.substring(2, 4) + " " + d.substring(4, 8) + "-" + d.substring(8);
        return digitos;
    }

    /**
     * Compara dois números ignorando o 9º dígito (o WhatsApp guarda alguns celulares antigos
     * sem o 9 no JID). Ambos já normalizados.
     */
    public static boolean mesmoNumero(String a, String b) {
        if (a == null || b == null) return false;
        return semNono(a).equals(semNono(b));
    }

    private static String semNono(String d) {
        return d.length() == 13 ? d.substring(0, 4) + d.substring(5) : d;
    }
}
