package br.com.pinsaude.onboarding.whatsapp;

import jakarta.persistence.*;

import java.time.OffsetDateTime;

/** Registro único (id = 1) com o número oficial e os e-mails de alerta. */
@Entity
@Table(name = "whatsapp_config", schema = "onboarding")
public class WhatsappConfig {

    public static final short ID = 1;

    @Id
    private Short id = ID;

    @Column(name = "numero_oficial", length = 20)
    private String numeroOficial;

    @Column(name = "emails_alerta", columnDefinition = "text")
    private String emailsAlerta;

    @Column(name = "ultimo_estado", length = 20)
    private String ultimoEstado;

    @Column(name = "ultimo_estado_em")
    private OffsetDateTime ultimoEstadoEm;

    @Column(name = "ultimo_alerta_em")
    private OffsetDateTime ultimoAlertaEm;

    @Column(name = "atualizado_por", length = 200)
    private String atualizadoPor;

    @Column(name = "atualizado_em", nullable = false)
    private OffsetDateTime atualizadoEm = OffsetDateTime.now();

    public Short getId() { return id; }
    public String getNumeroOficial() { return numeroOficial; }
    public void setNumeroOficial(String numeroOficial) { this.numeroOficial = numeroOficial; }
    public String getEmailsAlerta() { return emailsAlerta; }
    public void setEmailsAlerta(String emailsAlerta) { this.emailsAlerta = emailsAlerta; }
    public String getUltimoEstado() { return ultimoEstado; }
    public void setUltimoEstado(String ultimoEstado) { this.ultimoEstado = ultimoEstado; }
    public OffsetDateTime getUltimoEstadoEm() { return ultimoEstadoEm; }
    public void setUltimoEstadoEm(OffsetDateTime v) { this.ultimoEstadoEm = v; }
    public OffsetDateTime getUltimoAlertaEm() { return ultimoAlertaEm; }
    public void setUltimoAlertaEm(OffsetDateTime v) { this.ultimoAlertaEm = v; }
    public String getAtualizadoPor() { return atualizadoPor; }
    public void setAtualizadoPor(String atualizadoPor) { this.atualizadoPor = atualizadoPor; }
    public OffsetDateTime getAtualizadoEm() { return atualizadoEm; }
    public void setAtualizadoEm(OffsetDateTime atualizadoEm) { this.atualizadoEm = atualizadoEm; }
}
