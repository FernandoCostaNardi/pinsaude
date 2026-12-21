package br.com.pinsaude.onboarding.whatsapp;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WhatsappEnvioRepository extends JpaRepository<WhatsappEnvio, UUID> {

    List<WhatsappEnvio> findTop20ByMedicoIdOrderByCreatedAtDesc(UUID medicoId);

    Optional<WhatsappEnvio> findFirstByStatusOrderByCreatedAtDesc(WhatsappEnvio.Status status);
}
