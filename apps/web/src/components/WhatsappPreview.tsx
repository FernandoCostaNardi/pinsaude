import { formatarWhatsapp } from '../api/whatsappApi'

/**
 * Prévia da mensagem como o médico vai ver no WhatsApp: a arte com o logo e o texto como legenda
 * (o backend sempre manda a mesma arte, ver EvolutionApiClient.enviarWhatsApp).
 */
export function WhatsappPreview({ texto }: { texto: string }) {
  return (
    <div className="rounded-xl p-4 bg-[#ECE5DD]">
      <div className="max-w-[340px] bg-white rounded-lg shadow-sm p-1 relative">
        <img
          src="/whatsapp-banner.png"
          alt="Arte com o logo da Pin Saúde"
          className="w-full rounded-md block"
        />
        <p className="px-2 pt-2 pb-1 text-[13px] leading-snug text-[#111B21] whitespace-pre-wrap break-words">
          {formatarWhatsapp(texto).map((p, i) =>
            p.b ? <strong key={i}>{p.t}</strong>
              : p.i ? <em key={i}>{p.t}</em>
              : <span key={i}>{p.t}</span>,
          )}
        </p>
        <p className="px-2 pb-1 text-right text-[10px] text-[#667781]">agora</p>
      </div>
    </div>
  )
}
