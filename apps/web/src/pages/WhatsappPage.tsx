import { useCallback, useEffect, useRef, useState } from 'react'
import {
  MessageCircle, QrCode, Unplug, RefreshCw, Mail, Save, Smartphone, AlertTriangle, Info,
} from 'lucide-react'
import { Button, Spinner, Alert } from '@pinsaude/ui'
import { WhatsappStatus, WhatsappQrCode, whatsappAdminApi } from '../api/whatsappApi'

function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  return new Date(iso).toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' })
}

const TARJA: Record<string, { cls: string; titulo: string }> = {
  open:         { cls: 'bg-green-50 border-green-200 text-green-800', titulo: 'Conectado' },
  connecting:   { cls: 'bg-amber-50 border-amber-200 text-amber-800', titulo: 'Conectando…' },
  close:        { cls: 'bg-red-50 border-red-200 text-red-800',       titulo: 'Desconectado' },
  inexistente:  { cls: 'bg-red-50 border-red-200 text-red-800',       titulo: 'Nunca conectado' },
  indisponivel: { cls: 'bg-red-50 border-red-200 text-red-800',       titulo: 'Serviço de WhatsApp fora do ar' },
  desativado:   { cls: 'bg-gray-50 border-gray-200 text-gray-700',    titulo: 'WhatsApp não configurado neste servidor' },
}

/**
 * Administração do WhatsApp da Pin Saúde (só gestão): parear o chip por QR Code, conferir o
 * número conectado contra o número oficial e cadastrar quem recebe o alerta de desconexão.
 */
export function WhatsappPage() {
  const [status, setStatus]   = useState<WhatsappStatus | null>(null)
  const [loading, setLoading] = useState(true)
  const [erro, setErro]       = useState<string | null>(null)
  const [aviso, setAviso]     = useState<string | null>(null)

  const [qr, setQr]                 = useState<WhatsappQrCode | null>(null)
  const [gerandoQr, setGerandoQr]   = useState(false)
  const [restante, setRestante]     = useState(0)
  const [confirmarDesconectar, setConfirmarDesconectar] = useState(false)
  const [desconectando, setDesconectando] = useState(false)
  const [sugerirOficial, setSugerirOficial] = useState<string | null>(null)

  const [numeroOficial, setNumeroOficial] = useState('')
  const [emails, setEmails]               = useState('')
  const [salvando, setSalvando]           = useState(false)
  const [testando, setTestando]           = useState(false)
  const [configInfo, setConfigInfo]       = useState<string | null>(null)

  const qrAtivo = useRef(false)

  const carregarStatus = useCallback(async () => {
    const s = await whatsappAdminApi.status()
    setStatus(s)
    return s
  }, [])

  useEffect(() => {
    (async () => {
      try {
        const [, cfg] = await Promise.all([carregarStatus(), whatsappAdminApi.config()])
        setNumeroOficial(cfg.numeroOficial ?? '')
        setEmails(cfg.emailsAlerta.join(', '))
        if (cfg.atualizadoPor) setConfigInfo(`Atualizado por ${cfg.atualizadoPor} em ${formatDateTime(cfg.atualizadoEm)}`)
      } catch (e) {
        setErro(e instanceof Error ? e.message : 'Erro ao carregar o WhatsApp')
      } finally {
        setLoading(false)
      }
    })()
  }, [carregarStatus])

  // Enquanto o QR está na tela: a cada 3 s consulta o status e busca o QR atual, porque o WhatsApp
  // troca o código a cada ~45 s e também logo depois da leitura. O contador só zera se a busca parar de responder.
  useEffect(() => {
    if (!qr?.qrcode) return
    qrAtivo.current = true
    setRestante(qr.expiraEmSegundos)
    const contador = setInterval(() => setRestante(r => Math.max(0, r - 1)), 1000)
    const poll = setInterval(async () => {
      try {
        const s = await carregarStatus()
        if (s.conectado && qrAtivo.current) {
          qrAtivo.current = false
          setQr(null)
          setAviso('WhatsApp conectado.')
          if (s.numeroConectado && s.numeroConectado !== s.numeroOficial) setSugerirOficial(s.numeroConectado)
        } else if (s.estado === 'connecting' && qrAtivo.current) {
          // Só em "connecting": em "close" o conectar abriria uma segunda conexão no meio do pareamento.
          const atual = await whatsappAdminApi.conectar()
          if (!atual.qrcode || !qrAtivo.current) return
          if (atual.qrcode === qr.qrcode) setRestante(atual.expiraEmSegundos)
          else setQr(atual)
        }
      } catch { /* mantém o QR na tela; a próxima consulta tenta de novo */ }
    }, 3000)
    return () => { clearInterval(contador); clearInterval(poll); qrAtivo.current = false }
  }, [qr, carregarStatus])

  async function gerarQr() {
    setGerandoQr(true)
    setErro(null)
    setAviso(null)
    try {
      const r = await whatsappAdminApi.conectar()
      if (r.jaConectado) {
        setQr(null)
        await carregarStatus()
        setAviso('O WhatsApp já está conectado.')
      } else {
        setQr(r)
      }
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Erro ao gerar o QR Code')
    } finally {
      setGerandoQr(false)
    }
  }

  async function desconectar() {
    setDesconectando(true)
    setErro(null)
    try {
      await whatsappAdminApi.desconectar()
      setConfirmarDesconectar(false)
      setAviso('WhatsApp desconectado. Para conectar outro número, gere um novo QR Code.')
      await carregarStatus()
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Erro ao desconectar')
    } finally {
      setDesconectando(false)
    }
  }

  async function salvarConfig(numero = numeroOficial) {
    setSalvando(true)
    setErro(null)
    try {
      const cfg = await whatsappAdminApi.salvarConfig(numero, emails)
      setNumeroOficial(cfg.numeroOficial ?? '')
      setEmails(cfg.emailsAlerta.join(', '))
      setConfigInfo(`Atualizado por ${cfg.atualizadoPor ?? '—'} em ${formatDateTime(cfg.atualizadoEm)}`)
      setAviso('Configuração salva.')
      setSugerirOficial(null)
      await carregarStatus()
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Erro ao salvar')
    } finally {
      setSalvando(false)
    }
  }

  async function emailTeste() {
    setTestando(true)
    setErro(null)
    try {
      const r = await whatsappAdminApi.emailTeste()
      setAviso(`E-mail de teste enviado para ${r.enviados} endereço${r.enviados === 1 ? '' : 's'}. Confira a caixa de entrada (e o spam).`)
    } catch (e) {
      setErro(e instanceof Error ? e.message : 'Erro ao enviar o e-mail de teste')
    } finally {
      setTestando(false)
    }
  }

  if (loading) return <div className="p-10 flex justify-center"><Spinner /></div>

  const estado = status?.estado ?? 'indisponivel'
  const tarja = TARJA[estado] ?? { cls: 'bg-gray-50 border-gray-200 text-gray-700', titulo: estado }
  const configurado = status?.servicoConfigurado ?? false

  return (
    <div className="flex flex-col gap-5 max-w-5xl">
      {erro && <Alert variant="error" onClose={() => setErro(null)}>{erro}</Alert>}
      {aviso && <Alert variant="success" onClose={() => setAviso(null)}>{aviso}</Alert>}

      {/* ── Bloco 1: conexão ── */}
      <div className="bg-white rounded-xl border border-ds-border shadow-sm overflow-hidden">
        <div className="px-5 py-4 border-b border-ds-border flex items-center gap-2">
          <MessageCircle size={18} className="text-primary" />
          <h2 className="text-base font-bold text-ds-text">Conexão</h2>
        </div>

        <div className="p-5 flex flex-col gap-4">
          <div className={`rounded-xl border px-4 py-3 ${tarja.cls}`}>
            <p className="font-bold">{tarja.titulo}</p>
            {status?.conectado && (
              <p className="text-sm mt-0.5">Número conectado: <strong>{status.numeroConectado ?? '—'}</strong></p>
            )}
            {estado === 'desativado' && (
              <p className="text-sm mt-0.5">
                Falta ligar o serviço no servidor (WHATSAPP_ENABLED e a chave da Evolution API). Veja o runbook.
              </p>
            )}
          </div>

          {status?.numeroDivergente && (
            <div className="rounded-xl border border-amber-200 bg-amber-50 px-4 py-3 text-amber-800 flex items-start gap-2">
              <AlertTriangle size={16} className="mt-0.5 shrink-0" />
              <p className="text-sm">
                <strong>O número conectado não é o número oficial cadastrado.</strong> Conectado:{' '}
                {status.numeroConectado}; oficial: {status.numeroOficial}. Confira se o celular certo foi pareado.
              </p>
            </div>
          )}

          {sugerirOficial && (
            <div className="rounded-xl border border-primary-100 bg-primary-50 px-4 py-3 flex flex-wrap items-center gap-3">
              <p className="text-sm text-ds-text flex-1">
                Atualizar o número oficial para <strong>{sugerirOficial}</strong>, que acabou de conectar?
              </p>
              <Button size="sm" loading={salvando} onClick={() => salvarConfig(sugerirOficial)}>Atualizar</Button>
              <Button size="sm" variant="ghost" onClick={() => setSugerirOficial(null)}>Agora não</Button>
            </div>
          )}

          <div className="grid grid-cols-1 sm:grid-cols-3 gap-4 text-sm">
            <div>
              <p className="text-xs font-semibold text-ds-light uppercase tracking-wide">Número oficial</p>
              <p className="font-semibold text-ds-text mt-1">{status?.numeroOficial ?? 'Não cadastrado'}</p>
            </div>
            <div>
              <p className="text-xs font-semibold text-ds-light uppercase tracking-wide">Número conectado</p>
              <p className="font-semibold text-ds-text mt-1">{status?.numeroConectado ?? '—'}</p>
            </div>
            <div>
              <p className="text-xs font-semibold text-ds-light uppercase tracking-wide">Último envio</p>
              <p className="font-semibold text-ds-text mt-1">{formatDateTime(status?.ultimoEnvioEm)}</p>
            </div>
          </div>

          {configurado && !status?.conectado && !qr && (
            <div className="flex flex-wrap gap-2">
              <Button loading={gerandoQr} onClick={gerarQr}>
                <span className="flex items-center gap-2"><QrCode size={15} /> Gerar QR Code</span>
              </Button>
              <Button variant="ghost" onClick={() => carregarStatus().catch(() => {})}>
                <span className="flex items-center gap-2"><RefreshCw size={14} /> Atualizar</span>
              </Button>
            </div>
          )}

          {qr?.qrcode && (
            <div className="flex flex-col sm:flex-row gap-5 items-start rounded-xl border border-ds-border p-4">
              <div className="relative">
                <img
                  src={qr.qrcode}
                  alt="QR Code para conectar o WhatsApp"
                  className={`w-56 h-56 rounded-lg border border-ds-border ${restante === 0 ? 'opacity-20' : ''}`}
                />
                {restante === 0 && (
                  <div className="absolute inset-0 flex items-center justify-center">
                    <Button size="sm" loading={gerandoQr} onClick={gerarQr}>Gerar novo QR Code</Button>
                  </div>
                )}
              </div>
              <div className="flex flex-col gap-3 text-sm text-ds-mid">
                <p className="font-semibold text-ds-text flex items-center gap-2"><Smartphone size={15} /> No celular do chip da Pin:</p>
                <ol className="list-decimal pl-5 flex flex-col gap-1">
                  <li>Abra o WhatsApp</li>
                  <li>Toque em <strong>Aparelhos conectados</strong></li>
                  <li>Toque em <strong>Conectar um aparelho</strong> e aponte para o código</li>
                </ol>
                <p className={restante === 0 ? 'text-red-600 font-semibold' : ''}>
                  {restante > 0
                    ? 'O código se atualiza sozinho. Se o celular recusar, espere ele mudar e leia de novo.'
                    : 'O código expirou. Gere um novo.'}
                </p>
                {restante > 0 && (
                  <Button size="sm" variant="ghost" loading={gerandoQr} onClick={gerarQr} className="self-start">
                    Gerar novo QR Code
                  </Button>
                )}
              </div>
            </div>
          )}

          {configurado && status?.conectado && !confirmarDesconectar && (
            <Button variant="ghost" className="self-start" onClick={() => setConfirmarDesconectar(true)}>
              <span className="flex items-center gap-2"><Unplug size={14} /> Desconectar</span>
            </Button>
          )}
          {confirmarDesconectar && (
            <div className="rounded-lg bg-red-50 border border-red-200 p-3 flex flex-col gap-2">
              <p className="text-sm text-red-800">
                Desconectar o número {status?.numeroConectado}? Nenhuma mensagem sai até alguém escanear um novo QR Code.
              </p>
              <div className="flex gap-2">
                <Button size="sm" variant="danger" loading={desconectando} onClick={desconectar}>Desconectar</Button>
                <Button size="sm" variant="ghost" onClick={() => setConfirmarDesconectar(false)}>Cancelar</Button>
              </div>
            </div>
          )}
        </div>
      </div>

      {/* ── Bloco 2: configuração ── */}
      <div className="bg-white rounded-xl border border-ds-border shadow-sm overflow-hidden">
        <div className="px-5 py-4 border-b border-ds-border flex items-center gap-2">
          <Mail size={18} className="text-primary" />
          <h2 className="text-base font-bold text-ds-text">Configuração</h2>
        </div>
        <div className="p-5 flex flex-col gap-4">
          <div>
            <label className="block text-sm font-semibold text-ds-mid">Número oficial de envio</label>
            <input
              value={numeroOficial}
              onChange={e => setNumeroOficial(e.target.value)}
              placeholder="+55 47 99999-8888"
              className="mt-1 w-full sm:w-72 rounded-lg border border-ds-border bg-ds-input px-3 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-primary-200"
            />
            <p className="text-xs text-ds-light mt-1">
              Serve para conferência: quem define o número que envia é o celular que escaneia o QR Code.
              Se forem diferentes, a tela e o e-mail diário avisam.
            </p>
          </div>
          <div>
            <label className="block text-sm font-semibold text-ds-mid">E-mails para alerta de desconexão</label>
            <textarea
              value={emails}
              onChange={e => setEmails(e.target.value)}
              rows={2}
              placeholder="fulano@pinsaude.com.br, ciclano@pinsaude.com.br"
              className="mt-1 w-full rounded-lg border border-ds-border bg-ds-input px-3 py-2 text-sm focus:outline-none focus:ring-2 focus:ring-primary-200"
            />
            <p className="text-xs text-ds-light mt-1">
              Separe por vírgula ou ponto e vírgula. O aviso vai por e-mail (nunca pelo WhatsApp, que é o canal que caiu):
              na hora da queda e, se continuar fora, uma vez por dia às 8h.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Button loading={salvando} onClick={() => salvarConfig()}>
              <span className="flex items-center gap-2"><Save size={14} /> Salvar</span>
            </Button>
            <Button variant="outline" loading={testando} onClick={emailTeste}>
              <span className="flex items-center gap-2"><Mail size={14} /> Enviar e-mail de teste</span>
            </Button>
            {configInfo && <span className="text-xs text-ds-light">{configInfo}</span>}
          </div>
        </div>
      </div>

      {/* ── Lembretes ── */}
      <div className="rounded-xl border border-primary-100 bg-primary-50 p-4 flex items-start gap-3 text-sm text-ds-mid">
        <Info size={16} className="text-primary mt-0.5 shrink-0" />
        <ul className="flex flex-col gap-1">
          <li>O celular do chip precisa ficar ligado e com internet: após cerca de 14 dias offline, o WhatsApp desconecta os aparelhos pareados.</li>
          <li>Use só para avisos individuais a médicos que autorizaram. Disparo em massa é o que faz o WhatsApp banir o número.</li>
          <li>"Enviada ao WhatsApp" quer dizer que o WhatsApp aceitou a mensagem, não que o médico leu.</li>
        </ul>
      </div>
    </div>
  )
}
