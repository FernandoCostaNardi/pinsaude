import { useCallback, useEffect, useState } from 'react'
import { CheckCircle2, XCircle, Send, Phone, ShieldCheck, AlertTriangle, MessageCircle } from 'lucide-react'
import { Button, Spinner, Alert } from '@pinsaude/ui'
import { MedicoWhatsapp, StatusEnvio, whatsappMedicoApi } from '../api/whatsappApi'
import { WhatsappPreview } from './WhatsappPreview'

const STATUS_ENVIO: Record<StatusEnvio, { label: string; cls: string }> = {
  ENVIADO:      { label: 'Enviada ao WhatsApp', cls: 'bg-green-50 text-green-700 border-green-200' },
  FALHA:        { label: 'Falhou',              cls: 'bg-red-50 text-red-700 border-red-200' },
  DESCONECTADO: { label: 'WhatsApp desconectado', cls: 'bg-amber-50 text-amber-700 border-amber-200' },
}

function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })
}

function origemSugerida(): string {
  return `Autorizou por telefone em ${new Date().toLocaleDateString('pt-BR')}`
}

/**
 * Aba WhatsApp do perfil do médico: aceite (opt-in), prévia da mensagem padrão, botão de envio
 * e histórico. Envio só com aceite registrado e celular válido no cadastro.
 */
export function WhatsappMedicoSection({ medicoId, canEdit }: { medicoId: string; canEdit: boolean }) {
  const [painel, setPainel]       = useState<MedicoWhatsapp | null>(null)
  const [loading, setLoading]     = useState(true)
  const [erro, setErro]           = useState<string | null>(null)
  const [sucesso, setSucesso]     = useState<string | null>(null)
  const [editandoOptin, setEditandoOptin] = useState<null | boolean>(null)
  const [origem, setOrigem]       = useState('')
  const [salvandoOptin, setSalvandoOptin] = useState(false)
  const [modelo, setModelo]       = useState<string>('')
  const [confirmando, setConfirmando] = useState(false)
  const [enviando, setEnviando]   = useState(false)

  const carregar = useCallback(async () => {
    try {
      const p = await whatsappMedicoApi.painel(medicoId)
      setPainel(p)
      setModelo(m => m || p.modelos[0]?.id || '')
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Erro ao carregar o WhatsApp do médico')
    } finally {
      setLoading(false)
    }
  }, [medicoId])

  useEffect(() => { carregar() }, [carregar])

  async function salvarOptin() {
    if (editandoOptin === null) return
    setSalvandoOptin(true)
    setErro(null)
    try {
      await whatsappMedicoApi.registrarOptin(medicoId, editandoOptin, origem.trim())
      setEditandoOptin(null)
      await carregar()
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Erro ao registrar o aceite')
    } finally {
      setSalvandoOptin(false)
    }
  }

  async function enviar() {
    setEnviando(true)
    setErro(null)
    setSucesso(null)
    try {
      await whatsappMedicoApi.enviar(medicoId, modelo)
      setSucesso('Mensagem enviada ao WhatsApp.')
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Erro ao enviar')
    } finally {
      setEnviando(false)
      setConfirmando(false)
      carregar()
    }
  }

  if (loading) return <div className="p-10 flex justify-center"><Spinner /></div>
  if (!painel) return <div className="p-6">{erro && <Alert variant="error">{erro}</Alert>}</div>

  const modeloAtual = painel.modelos.find(m => m.id === modelo) ?? painel.modelos[0]
  const aceito = painel.optin?.aceito === true
  const podeEnviar = canEdit && painel.servicoConfigurado && aceito && painel.telefoneValido && !!modeloAtual
  const motivoBloqueio = !painel.servicoConfigurado ? 'O WhatsApp ainda não foi configurado neste servidor.'
    : !painel.telefoneValido ? 'O telefone do cadastro não é um celular válido (DDD + número).'
    : !aceito ? 'Registre o aceite do médico antes de enviar.'
    : null

  return (
    <div className="p-6 flex flex-col gap-6">
      {erro && <Alert variant="error" onClose={() => setErro(null)}>{erro}</Alert>}
      {sucesso && <Alert variant="success" onClose={() => setSucesso(null)}>{sucesso}</Alert>}

      {!painel.servicoConfigurado && (
        <Alert variant="warning">
          O WhatsApp ainda não está ligado neste servidor. O aceite pode ser registrado; o envio fica
          disponível quando o administrador conectar o número.
        </Alert>
      )}

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        {/* ── Coluna esquerda: telefone + aceite ── */}
        <div className="flex flex-col gap-4">
          <div className="rounded-xl border border-ds-border p-4">
            <p className="text-xs font-semibold text-ds-light uppercase tracking-wide mb-2">Celular do cadastro</p>
            <div className="flex items-center gap-2">
              <Phone size={15} className="text-ds-light" />
              <span className="text-sm font-semibold text-ds-text">{painel.telefone || 'Sem telefone'}</span>
              {painel.telefoneValido
                ? <span className="text-[11px] font-semibold text-green-700 bg-green-50 border border-green-200 rounded px-1.5 py-0.5">válido</span>
                : <span className="text-[11px] font-semibold text-red-700 bg-red-50 border border-red-200 rounded px-1.5 py-0.5">inválido</span>}
            </div>
            {!painel.telefoneValido && (
              <p className="text-xs text-ds-light mt-2">Corrija o telefone na aba Dados Pessoais (Editar).</p>
            )}
          </div>

          <div className="rounded-xl border border-ds-border p-4">
            <p className="text-xs font-semibold text-ds-light uppercase tracking-wide mb-2">Aceite para receber WhatsApp</p>
            {painel.optin ? (
              <div className="flex items-start gap-2">
                {aceito
                  ? <CheckCircle2 size={18} className="text-green-600 shrink-0 mt-0.5" />
                  : <XCircle size={18} className="text-red-500 shrink-0 mt-0.5" />}
                <div className="min-w-0">
                  <p className="text-sm font-semibold text-ds-text">
                    {aceito ? 'Autorizou receber mensagens' : 'Não quer receber mensagens'}
                  </p>
                  <p className="text-xs text-ds-mid mt-0.5">{painel.optin.origem}</p>
                  <p className="text-[11px] text-ds-light mt-0.5">
                    {painel.optin.registradoPor ?? '—'} · {formatDateTime(painel.optin.registradoEm)}
                  </p>
                </div>
              </div>
            ) : (
              <div className="flex items-start gap-2">
                <ShieldCheck size={18} className="text-ds-light shrink-0 mt-0.5" />
                <p className="text-sm text-ds-mid">Nenhum aceite registrado. Sem aceite, nada é enviado.</p>
              </div>
            )}

            {canEdit && editandoOptin === null && (
              <div className="flex gap-2 mt-3">
                {!aceito && (
                  <Button size="sm" onClick={() => { setOrigem(origemSugerida()); setEditandoOptin(true) }}>
                    Registrar aceite
                  </Button>
                )}
                {painel.optin && aceito && (
                  <Button size="sm" variant="ghost" onClick={() => { setOrigem(`Pediu para não receber em ${new Date().toLocaleDateString('pt-BR')}`); setEditandoOptin(false) }}>
                    Revogar aceite
                  </Button>
                )}
              </div>
            )}

            {editandoOptin !== null && (
              <div className="mt-3 flex flex-col gap-2">
                <label className="text-xs font-semibold text-ds-mid">
                  {editandoOptin ? 'Como o médico autorizou?' : 'Motivo da revogação'}
                </label>
                <input
                  value={origem}
                  onChange={e => setOrigem(e.target.value)}
                  maxLength={300}
                  className="w-full rounded-lg border border-ds-border bg-ds-input px-3 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-primary-200"
                />
                <div className="flex gap-2">
                  <Button size="sm" loading={salvandoOptin} disabled={!origem.trim()} onClick={salvarOptin}>
                    Salvar
                  </Button>
                  <Button size="sm" variant="ghost" onClick={() => setEditandoOptin(null)}>Cancelar</Button>
                </div>
              </div>
            )}
          </div>
        </div>

        {/* ── Coluna direita: prévia + envio ── */}
        <div className="rounded-xl border border-ds-border p-4 flex flex-col gap-3">
          <div className="flex items-center justify-between gap-3">
            <p className="text-xs font-semibold text-ds-light uppercase tracking-wide">Mensagem</p>
            {painel.modelos.length > 1 && (
              <select
                value={modelo}
                onChange={e => setModelo(e.target.value)}
                className="rounded-lg border border-ds-border bg-ds-input px-2 py-1 text-sm"
              >
                {painel.modelos.map(m => <option key={m.id} value={m.id}>{m.titulo}</option>)}
              </select>
            )}
            {painel.modelos.length === 1 && (
              <span className="text-sm font-semibold text-ds-text">{modeloAtual?.titulo}</span>
            )}
          </div>

          {modeloAtual && <WhatsappPreview texto={modeloAtual.previa} />}

          {motivoBloqueio && canEdit && (
            <p className="text-xs text-amber-700 flex items-center gap-1.5">
              <AlertTriangle size={13} /> {motivoBloqueio}
            </p>
          )}

          {canEdit && !confirmando && (
            <Button disabled={!podeEnviar} onClick={() => setConfirmando(true)} className="self-start">
              <span className="flex items-center gap-2"><Send size={14} /> Enviar pelo WhatsApp</span>
            </Button>
          )}
          {confirmando && (
            <div className="rounded-lg bg-primary-50 border border-primary-100 p-3 flex flex-col gap-2">
              <p className="text-sm text-ds-text">
                Enviar <strong>{modeloAtual?.titulo}</strong> para <strong>{painel.telefone}</strong>?
              </p>
              <div className="flex gap-2">
                <Button size="sm" loading={enviando} onClick={enviar}>Enviar</Button>
                <Button size="sm" variant="ghost" disabled={enviando} onClick={() => setConfirmando(false)}>Cancelar</Button>
              </div>
              {enviando && <p className="text-[11px] text-ds-light">Pode levar alguns segundos: as mensagens saem com intervalo entre si.</p>}
            </div>
          )}
        </div>
      </div>

      {/* ── Histórico ── */}
      <div>
        <p className="text-xs font-semibold text-ds-light uppercase tracking-wide mb-3">Mensagens enviadas</p>
        {painel.envios.length === 0 ? (
          <div className="flex flex-col items-center justify-center py-8 text-center">
            <MessageCircle size={26} className="text-ds-light mb-2" />
            <p className="text-sm text-ds-mid">Nenhuma mensagem enviada para este médico</p>
          </div>
        ) : (
          <div className="flex flex-col gap-2">
            {painel.envios.map(e => (
              <div key={e.id} className="flex items-start gap-3 p-3 rounded-xl border border-ds-border">
                <span className={`shrink-0 text-[11px] font-semibold border rounded px-1.5 py-0.5 ${STATUS_ENVIO[e.status].cls}`}>
                  {STATUS_ENVIO[e.status].label}
                </span>
                <div className="min-w-0 flex-1">
                  <p className="text-sm text-ds-text">
                    {painel.modelos.find(m => m.id === e.modelo)?.titulo ?? e.modelo} · {e.telefone}
                  </p>
                  {e.erro && <p className="text-xs text-red-600 mt-0.5 break-words">{e.erro}</p>}
                  <p className="text-[11px] text-ds-light mt-0.5">{e.enviadoPor ?? '—'} · {formatDateTime(e.enviadoEm)}</p>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  )
}
