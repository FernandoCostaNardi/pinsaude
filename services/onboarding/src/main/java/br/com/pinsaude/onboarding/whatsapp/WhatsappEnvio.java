package br.com.pinsaude.onboarding.whatsapp;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Uma linha por tentativa de envio (log para suporte e prova do que foi enviado). */
@Entity
@Table(name = "whatsapp_envios", schema = "onboarding")
public class WhatsappEnvio {

    public enum Status { ENVIADO, FALHA, DESCONECTADO }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "medico_id")
    private UUID medicoId;

    @Column(name = "telefone", nullable = false, length = 20)
    private String telefone;

    @Column(name = "modelo", nullable = false, length = 40)
    private String modelo;

    @Column(name = "texto", nullable = false, columnDefinition = "text")
    private String texto;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "erro", columnDefinition = "text")
    private String erro;

    @Column(name = "mensagem_id_externo", length = 120)
    private String mensagemIdExterno;

    @Column(name = "enviado_por", length = 200)
    private String enviadoPor;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private OffsetDateTime createdAt;

    public UUID getId() { return id; }
    public UUID getMedicoId() { return medicoId; }
    public void setMedicoId(UUID medicoId) { this.medicoId = medicoId; }
    public String getTelefone() { return telefone; }
    public void setTelefone(String telefone) { this.telefone = telefone; }
    public String getModelo() { return modelo; }
    public void setModelo(String modelo) { this.modelo = modelo; }
    public String getTexto() { return texto; }
    public void setTexto(String texto) { this.texto = texto; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getErro() { return erro; }
    public void setErro(String erro) { this.erro = erro; }
    public String getMensagemIdExterno() { return mensagemIdExterno; }
    public void setMensagemIdExterno(String v) { this.mensagemIdExterno = v; }
    public String getEnviadoPor() { return enviadoPor; }
    public void setEnviadoPor(String enviadoPor) { this.enviadoPor = enviadoPor; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
}
