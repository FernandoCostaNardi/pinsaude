-- CBS-50 — Alíquota de referência da CBS 2027 fixada pela Resolução do Senado Federal nº 61,
-- de 10/12/2026 (DOU 11/12/2026, Seção 1, p. 4): 10,5% para o exercício de 2027.
-- Regra da LC 214/2025 já usada na V15: em 2027–2028 a CBS cobrada é a referência menos
-- 0,1 p.p. (IBS de 0,1% = 0,05% UF + 0,05% município) → CBS 2027 = 10,4%.
--
-- Só altera linhas ainda no valor provisório da V15 (11,2%, não definitivo): se alguém já
-- editou o ano pela tela (PUT /api/fiscal/cronograma-reforma/{ano}), a edição é mantida.
-- Convenção do fiscal service: frações decimais (0.1040 = 10,4%).

UPDATE fiscal.cronograma_reforma
   SET aliq_cbs              = 0.1040,
       aliquotas_definitivas = TRUE,
       fonte                 = 'Resolução do Senado Federal nº 61/2026 (DOU 11/12/2026): CBS de referência 10,5% para 2027; cobrada 10,4% (referência − 0,1 p.p., LC 214/2025). IBS 0,1% = 0,05% UF + 0,05% município. PIS/COFINS extintos.',
       atualizado_por        = 'migration V20 (CBS-50)',
       atualizado_em         = NOW()
 WHERE ano = 2027
   AND aliq_cbs = 0.1120
   AND NOT aliquotas_definitivas;

-- 2028: a resolução fixa só o exercício de 2027. Pela mesma regra de transição, a CBS de 2028
-- também fica em 10,4%, mas segue provisória até confirmação em norma.
UPDATE fiscal.cronograma_reforma
   SET aliq_cbs       = 0.1040,
       fonte          = 'PROVISÓRIO — mesma regra de 2027 (Resolução do Senado nº 61/2026 fixou só 2027): CBS 10,4%, IBS 0,05% UF + 0,05% município. Confirmar quando houver norma para 2028.',
       atualizado_por = 'migration V20 (CBS-50)',
       atualizado_em  = NOW()
 WHERE ano = 2028
   AND aliq_cbs = 0.1120
   AND NOT aliquotas_definitivas;
