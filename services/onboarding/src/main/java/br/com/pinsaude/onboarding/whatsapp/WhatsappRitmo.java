package br.com.pinsaude.onboarding.whatsapp;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Proteção contra banimento (plano, fase 4): os envios saem um de cada vez, com intervalo
 * aleatório entre dois envios seguidos (intervalo fixo é assinatura de robô) e teto por minuto.
 * Em memória: há uma instância do Onboarding por servidor.
 */
@Component
public class WhatsappRitmo {

    private final WhatsappProperties props;
    private final Deque<Long> ultimosEnvios = new ArrayDeque<>();
    private long proximoPermitido = 0L;

    public WhatsappRitmo(WhatsappProperties props) {
        this.props = props;
    }

    /**
     * Executa o envio respeitando o ritmo. Espera o intervalo que faltar (no máximo o intervalo
     * máximo configurado) e recusa com 429 se o teto do minuto já foi atingido.
     */
    public synchronized <T> T executar(Supplier<T> envio) {
        long agora = System.currentTimeMillis();
        while (!ultimosEnvios.isEmpty() && agora - ultimosEnvios.peekFirst() > 60_000) ultimosEnvios.pollFirst();
        if (ultimosEnvios.size() >= Math.max(1, props.getMaxPorMinuto())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Limite de mensagens por minuto atingido. Aguarde um minuto e tente de novo.");
        }
        long espera = proximoPermitido - agora;
        if (espera > 0) dormir(espera);
        try {
            return envio.get();
        } finally {
            long fim = System.currentTimeMillis();
            ultimosEnvios.addLast(fim);
            int min = Math.max(0, props.getIntervaloMinSegundos()) * 1000;
            int max = Math.max(min + 1, props.getIntervaloMaxSegundos() * 1000);
            proximoPermitido = fim + ThreadLocalRandom.current().nextInt(min, max);
        }
    }

    private static void dormir(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
