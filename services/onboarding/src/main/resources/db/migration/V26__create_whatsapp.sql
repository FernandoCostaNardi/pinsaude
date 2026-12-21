-- WhatsApp pela Evolution API (plano docs/plano-whatsapp-pin-saude.md).
-- Três tabelas: configuração única (global), opt-in do médico e log de envios.

-- ─── Configuração (um registro só, global: um chip para toda a Pin) ─────────
CREATE TABLE IF NOT EXISTS onboarding.whatsapp_config (
    id                 SMALLINT     PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    -- Número cadastrado para conferência (só dígitos, com 55). Quem define o número
    -- que envia é o QR Code escaneado; este campo serve para avisar divergência.
    numero_oficial     VARCHAR(20),
    -- E-mails separados por vírgula que recebem o alerta de desconexão.
    emails_alerta      TEXT,
    -- Último estado visto (open | connecting | close | ...) e quando o último alerta saiu,
    -- para mandar no máximo um e-mail por dia pela verificação diária.
    ultimo_estado      VARCHAR(20),
    ultimo_estado_em   TIMESTAMPTZ,
    ultimo_alerta_em   TIMESTAMPTZ,
    atualizado_por     VARCHAR(200),
    atualizado_em      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

INSERT INTO onboarding.whatsapp_config (id) VALUES (1) ON CONFLICT (id) DO NOTHING;

GRANT SELECT, INSERT, UPDATE ON onboarding.whatsapp_config TO svc_onboarding;

-- ─── Opt-in do médico ──────────────────────────────────────────────────────
-- Uma linha por médico. aceito=false guarda a revogação (quem e quando), sem apagar o histórico
-- do aceite anterior, que fica no historico_medico.
CREATE TABLE IF NOT EXISTS onboarding.whatsapp_optin (
    medico_id       UUID         PRIMARY KEY REFERENCES onboarding.medicos(id) ON DELETE CASCADE,
    aceito          BOOLEAN      NOT NULL,
    -- Como o médico aceitou: ex. "Pediu por telefone em 20/12", "Termo assinado".
    origem          VARCHAR(300) NOT NULL,
    registrado_por  VARCHAR(200),
    registrado_em   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

ALTER TABLE onboarding.whatsapp_optin ENABLE ROW LEVEL SECURITY;
ALTER TABLE onboarding.whatsapp_optin FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON onboarding.whatsapp_optin
    USING (
        COALESCE(current_setting('app.current_tenant', TRUE), '') = ''
        OR medico_id IN (
            SELECT v.medico_id
            FROM onboarding.vinculos_medico_empresa v
            JOIN onboarding.empresas e ON e.id = v.empresa_id
            WHERE e.cnpj = current_setting('app.current_tenant', TRUE)
        )
    )
    WITH CHECK (true);

GRANT SELECT, INSERT, UPDATE, DELETE ON onboarding.whatsapp_optin TO svc_onboarding;

-- ─── Log de envios ─────────────────────────────────────────────────────────
-- Serve para suporte e para provar o que foi enviado. Nunca entra dado de paciente no texto.
CREATE TABLE IF NOT EXISTS onboarding.whatsapp_envios (
    id                   UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    medico_id            UUID         REFERENCES onboarding.medicos(id) ON DELETE SET NULL,
    telefone             VARCHAR(20)  NOT NULL,
    modelo               VARCHAR(40)  NOT NULL,
    texto                TEXT         NOT NULL,
    -- ENVIADO = aceito pela Evolution API (não garante entrega ao médico);
    -- FALHA = erro da Evolution/WhatsApp; DESCONECTADO = não enviado porque a conexão não estava aberta.
    status               VARCHAR(20)  NOT NULL CHECK (status IN ('ENVIADO', 'FALHA', 'DESCONECTADO')),
    erro                 TEXT,
    mensagem_id_externo  VARCHAR(120),
    enviado_por          VARCHAR(200),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_whatsapp_envios_medico
    ON onboarding.whatsapp_envios (medico_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_whatsapp_envios_created
    ON onboarding.whatsapp_envios (created_at DESC);

ALTER TABLE onboarding.whatsapp_envios ENABLE ROW LEVEL SECURITY;
ALTER TABLE onboarding.whatsapp_envios FORCE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON onboarding.whatsapp_envios
    USING (
        COALESCE(current_setting('app.current_tenant', TRUE), '') = ''
        OR medico_id IN (
            SELECT v.medico_id
            FROM onboarding.vinculos_medico_empresa v
            JOIN onboarding.empresas e ON e.id = v.empresa_id
            WHERE e.cnpj = current_setting('app.current_tenant', TRUE)
        )
    )
    WITH CHECK (true);

GRANT SELECT, INSERT ON onboarding.whatsapp_envios TO svc_onboarding;
