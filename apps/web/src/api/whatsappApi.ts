// WhatsApp da Pin Saúde (Evolution API, serviço Onboarding).
// A chave da Evolution nunca chega aqui: o front só fala com o backend.

const STORAGE_KEY = 'pinsaude_tokens'

function getAccessToken(): string {
  const raw = sessionStorage.getItem(STORAGE_KEY)
  if (!raw) throw new Error('Não autenticado')
  return JSON.parse(raw).accessToken
}

function authHeaders(): HeadersInit {
  return {
    Authorization: `Bearer ${getAccessToken()}`,
    'Content-Type': 'application/json',
  }
}

async function handleResponse<T>(res: Response): Promise<T> {
  if (!res.ok) {
    let msg = `Erro ${res.status}`
    try {
      const body = await res.json()
      msg = body.mensagem ?? body.message ?? msg
    } catch { /* ignore */ }
    throw new Error(msg)
  }
  if (res.status === 204) return undefined as T
  return res.json()
}

// ─── Tipos ──────────────────────────────────────────────────────────────────

export type EstadoWhatsapp = 'open' | 'connecting' | 'close' | 'inexistente' | 'indisponivel' | 'desativado' | string

export interface WhatsappStatus {
  servicoConfigurado: boolean
  estado: EstadoWhatsapp
  conectado: boolean
  numeroConectado: string | null
  numeroOficial: string | null
  numeroDivergente: boolean
  ultimoEnvioEm: string | null
  instancia: string
}

export interface WhatsappQrCode {
  qrcode: string | null
  expiraEmSegundos: number
  jaConectado: boolean
}

export interface WhatsappConfig {
  numeroOficial: string | null
  emailsAlerta: string[]
  atualizadoPor: string | null
  atualizadoEm: string | null
}

export interface WhatsappOptin {
  aceito: boolean
  origem: string
  registradoPor: string | null
  registradoEm: string
}

export interface WhatsappModelo {
  id: string
  titulo: string
  previa: string
}

export type StatusEnvio = 'ENVIADO' | 'FALHA' | 'DESCONECTADO'

export interface WhatsappEnvio {
  id: string
  telefone: string
  modelo: string
  texto: string
  status: StatusEnvio
  erro: string | null
  enviadoPor: string | null
  enviadoEm: string
}

export interface MedicoWhatsapp {
  servicoConfigurado: boolean
  telefone: string | null
  telefoneValido: boolean
  optin: WhatsappOptin | null
  modelos: WhatsappModelo[]
  envios: WhatsappEnvio[]
}

// ─── Administração (só gestão) ──────────────────────────────────────────────

const ADMIN = '/api/onboarding/whatsapp'

export const whatsappAdminApi = {
  async status(): Promise<WhatsappStatus> {
    return handleResponse(await fetch(`${ADMIN}/status`, { headers: authHeaders() }))
  },
  async conectar(): Promise<WhatsappQrCode> {
    return handleResponse(await fetch(`${ADMIN}/conectar`, { method: 'POST', headers: authHeaders() }))
  },
  async desconectar(): Promise<void> {
    return handleResponse(await fetch(`${ADMIN}/desconectar`, { method: 'POST', headers: authHeaders() }))
  },
  async config(): Promise<WhatsappConfig> {
    return handleResponse(await fetch(`${ADMIN}/config`, { headers: authHeaders() }))
  },
  async salvarConfig(numeroOficial: string, emailsAlerta: string): Promise<WhatsappConfig> {
    return handleResponse(await fetch(`${ADMIN}/config`, {
      method: 'PUT', headers: authHeaders(), body: JSON.stringify({ numeroOficial, emailsAlerta }),
    }))
  },
  async emailTeste(): Promise<{ enviados: number }> {
    return handleResponse(await fetch(`${ADMIN}/config/email-teste`, { method: 'POST', headers: authHeaders() }))
  },
}

// ─── Perfil do médico ───────────────────────────────────────────────────────

export const whatsappMedicoApi = {
  async painel(medicoId: string): Promise<MedicoWhatsapp> {
    return handleResponse(await fetch(`/api/medicos/${medicoId}/whatsapp`, { headers: authHeaders() }))
  },
  async registrarOptin(medicoId: string, aceito: boolean, origem: string): Promise<WhatsappOptin> {
    return handleResponse(await fetch(`/api/medicos/${medicoId}/whatsapp/optin`, {
      method: 'PUT', headers: authHeaders(), body: JSON.stringify({ aceito, origem }),
    }))
  },
  async enviar(medicoId: string, modelo: string): Promise<WhatsappEnvio> {
    return handleResponse(await fetch(`/api/medicos/${medicoId}/whatsapp/enviar`, {
      method: 'POST', headers: authHeaders(), body: JSON.stringify({ modelo }),
    }))
  },
}

/** Converte a formatação do WhatsApp (*negrito*, _itálico_) em trechos para a prévia. */
export function formatarWhatsapp(texto: string): { t: string; b?: boolean; i?: boolean }[] {
  const partes: { t: string; b?: boolean; i?: boolean }[] = []
  const re = /\*([^*\n]+)\*|_([^_\n]+)_/g
  let ultimo = 0
  let m: RegExpExecArray | null
  while ((m = re.exec(texto)) !== null) {
    if (m.index > ultimo) partes.push({ t: texto.slice(ultimo, m.index) })
    if (m[1] !== undefined) partes.push({ t: m[1], b: true })
    else partes.push({ t: m[2], i: true })
    ultimo = re.lastIndex
  }
  if (ultimo < texto.length) partes.push({ t: texto.slice(ultimo) })
  return partes
}
