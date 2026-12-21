package br.com.pinsaude.onboarding.whatsapp;

import jakarta.persistence.*;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Aceite (ou revogação) do médico para receber avisos pelo WhatsApp. */
@Entity
@Table(name = "whatsapp_optin", schema = "onboarding")
public class WhatsappOptin {

    @Id
    @Column(name = "medico_id")
    private UUID medicoId;

    @Column(name = "aceito", nullable = false)
    private boolean aceito;

    @Column(name = "origem", nullable = false, length = 300)
    private String origem;

    @Column(name = "registrado_por", length = 200)
    private String registradoPor;

    @Column(name = "registrado_em", nullable = false)
    private OffsetDateTime registradoEm = OffsetDateTime.now();

    protected WhatsappOptin() {}

    public WhatsappOptin(UUID medicoId) { this.medicoId = medicoId; }

    public UUID getMedicoId() { return medicoId; }
    public boolean isAceito() { return aceito; }
    public void setAceito(boolean aceito) { this.aceito = aceito; }
    public String getOrigem() { return origem; }
    public void setOrigem(String origem) { this.origem = origem; }
    public String getRegistradoPor() { return registradoPor; }
    public void setRegistradoPor(String registradoPor) { this.registradoPor = registradoPor; }
    public OffsetDateTime getRegistradoEm() { return registradoEm; }
    public void setRegistradoEm(OffsetDateTime registradoEm) { this.registradoEm = registradoEm; }
}
