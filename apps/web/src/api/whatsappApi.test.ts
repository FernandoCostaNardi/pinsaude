import { describe, it, expect } from 'vitest'
import { formatarWhatsapp } from './whatsappApi'

describe('formatarWhatsapp', () => {
  it('separa negrito e itálico do WhatsApp', () => {
    expect(formatarWhatsapp('*Olá, Ana!* tudo bem? _responda_')).toEqual([
      { t: 'Olá, Ana!', b: true },
      { t: ' tudo bem? ' },
      { t: 'responda', i: true },
    ])
  })
  it('texto sem marcação fica inteiro', () => {
    expect(formatarWhatsapp('https://pin_saude.com')).toEqual([{ t: 'https://pin_saude.com' }])
  })
})
