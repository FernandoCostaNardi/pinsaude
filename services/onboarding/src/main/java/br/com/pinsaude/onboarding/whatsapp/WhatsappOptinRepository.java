package br.com.pinsaude.onboarding.whatsapp;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface WhatsappOptinRepository extends JpaRepository<WhatsappOptin, UUID> {}
